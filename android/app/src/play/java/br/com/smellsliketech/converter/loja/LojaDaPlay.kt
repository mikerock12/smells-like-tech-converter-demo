package br.com.smellsliketech.converter.loja

import android.app.Activity
import android.content.Context
import br.com.smellsliketech.converter.licenca.ReciboDaPlay
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

fun novaLoja(contexto: Context, ouvinte: Loja.Ouvinte): Loja = LojaDaPlay(contexto.applicationContext, ouvinte)

/**
 * O faturamento da Google Play usa a Play Store. O servidor confirma o token quando está
 * disponível, e o recibo assinado continua sendo validado no aparelho. A compra só é
 * confirmada ao Google após essa validação.
 */
private class LojaDaPlay(contexto: Context, private val ouvinte: Loja.Ouvinte) : Loja, PurchasesUpdatedListener {
    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cliente = BillingClient.newBuilder(contexto)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()
    private val produtos = mutableMapOf<String, ProductDetails>()

    private suspend fun conectar(): Boolean {
        if (cliente.isReady) return true
        return suspendCancellableCoroutine { continuacao ->
            cliente.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(resultado: BillingResult) {
                    if (continuacao.isActive) continuacao.resume(resultado.responseCode == BillingResponseCode.OK)
                }

                override fun onBillingServiceDisconnected() {
                    if (continuacao.isActive) continuacao.resume(false)
                }
            })
        }
    }

    private suspend fun detalhes(id: String): ProductDetails? {
        if (!conectar()) return null
        val pedido = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(id)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build(),
                ),
            )
            .build()
        return cliente.queryProductDetails(pedido).productDetailsList?.firstOrNull()?.also { produtos[id] = it }
    }

    private suspend fun valor(id: String) = detalhes(id)?.oneTimePurchaseOfferDetailsList?.firstOrNull()?.formattedPrice
    override suspend fun preco() = valor(PlanosPlay.VITALICIO)
    override suspend fun precoMensal() = valor(PlanosPlay.MENSAL)
    override suspend fun precoAnual() = valor(PlanosPlay.ANUAL)
    override fun comprarAnual(atividade: Activity) = abrir(atividade, PlanosPlay.ANUAL)
    override fun comprar(atividade: Activity, mensal: Boolean) =
        abrir(atividade, if (mensal) PlanosPlay.MENSAL else PlanosPlay.VITALICIO)

    private fun abrir(atividade: Activity, id: String) {
        escopo.launch {
            val uid = ContaUnificada.uid() ?: return@launch ouvinte.falhou("Entre com seu e-mail.")
            val detalhes = detalhes(id) ?: return@launch ouvinte.falhou("Produto indisponível na Google Play.")
            val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(detalhes)
            detalhes.oneTimePurchaseOfferDetailsList?.firstOrNull()?.offerToken?.let(item::setOfferToken)
            val resultado = cliente.launchBillingFlow(
                atividade,
                BillingFlowParams.newBuilder().setObfuscatedAccountId(uid).setProductDetailsParamsList(listOf(item.build())).build(),
            )
            when (resultado.responseCode) {
                BillingResponseCode.OK, BillingResponseCode.USER_CANCELED -> Unit
                BillingResponseCode.ITEM_ALREADY_OWNED -> sincronizar()
                else -> ouvinte.falhou("A Google Play não abriu a compra (código ${resultado.responseCode}). Tente de novo.")
            }
        }
    }

    override fun onPurchasesUpdated(resultado: BillingResult, compras: List<Purchase>?) {
        escopo.launch {
            when (resultado.responseCode) {
                BillingResponseCode.OK -> compras.orEmpty().forEach { tratar(it) }
                BillingResponseCode.USER_CANCELED -> Unit
                BillingResponseCode.ITEM_ALREADY_OWNED -> sincronizar()
                else -> ouvinte.falhou("A compra não foi concluída (código ${resultado.responseCode}). Nada foi cobrado por este app.")
            }
        }
    }

    private suspend fun tratar(compra: Purchase) {
        val novo = compra.products.singleOrNull()?.takeIf(PlanosPlay::reconhece)
        if (novo != null) {
            if (compra.purchaseState == Purchase.PurchaseState.PENDING) return ouvinte.pendente()
            if (compra.purchaseState != Purchase.PurchaseState.PURCHASED || ContaUnificada.uid() == null) return
            val ok = runCatching {
                if (!ContaUnificada.validar(novo, compra.purchaseToken)) return@runCatching false
                val codigo = if (PlanosPlay.ehConsumivel(novo)) {
                    suspendCancellableCoroutine<Int> { espera ->
                        cliente.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(compra.purchaseToken).build()) { res, _ ->
                            if (espera.isActive) espera.resume(res.responseCode)
                        }
                    }
                } else if (!compra.isAcknowledged) {
                    cliente.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(compra.purchaseToken).build()).responseCode
                } else BillingResponseCode.OK
                codigo == BillingResponseCode.OK || codigo == BillingResponseCode.ITEM_NOT_OWNED
            }.getOrDefault(false)
            if (!ok) ouvinte.falhou("Verificação pendente. Restaure a compra com o e-mail usado no pagamento.")
            return
        }
        val produto = compra.products.firstOrNull { it == ReciboDaPlay.PRODUTO || it == ReciboDaPlay.PRODUTO_MENSAL } ?: return
        when (compra.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> {
                if (verificarNaPlay(produto, compra.purchaseToken) == SituacaoNoServidor.INVALIDA) {
                    if (produto == ReciboDaPlay.PRODUTO_MENSAL) ouvinte.semAssinatura() else ouvinte.semCompra()
                    return
                }
                if (!ouvinte.comprou(compra.originalJson, compra.signature)) return
                if (!compra.isAcknowledged) {
                    cliente.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(compra.purchaseToken).build())
                }
            }
            Purchase.PurchaseState.PENDING -> ouvinte.pendente()
        }
    }

    /**
     * Pergunta as duas compras. A Play só devolve assinatura enquanto ela está ativa (inclusive
     * no período de carência): é assim que o app sabe que a mensal continua valendo.
     */
    override suspend fun sincronizar() {
        if (!conectar()) return
        val vitalicia = cliente.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
        )
        if (vitalicia.billingResult.responseCode == BillingResponseCode.OK) {
            vitalicia.purchasesList.filter { it.products.any(PlanosPlay::reconhece) }.forEach { tratar(it) }
            val nossas = vitalicia.purchasesList.filter { ReciboDaPlay.PRODUTO in it.products }
            if (nossas.isEmpty()) ouvinte.semCompra() else nossas.forEach { tratar(it) }
        }
        val mensal = cliente.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build(),
        )
        if (mensal.billingResult.responseCode == BillingResponseCode.OK) {
            val ativas = mensal.purchasesList.filter { ReciboDaPlay.PRODUTO_MENSAL in it.products }
            if (ativas.isEmpty()) ouvinte.semAssinatura() else ativas.forEach { tratar(it) }
        }
    }

    override fun encerrar() {
        escopo.cancel()
        cliente.endConnection()
    }
}
