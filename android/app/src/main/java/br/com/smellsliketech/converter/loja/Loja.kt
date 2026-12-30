package br.com.smellsliketech.converter.loja

import android.app.Activity

/**
 * Como este app vende a licença. Cada variante tem a sua, criada por `novaLoja` em
 * src/site (abre a página de preços do site) e src/play (faturamento da Google Play).
 */
interface Loja {
    /** O preço como a loja mostra, ou nulo quando ela não sabe. */
    suspend fun preco(): String?

    /** O preço do plano anual na Play, ou nulo quando a loja não sabe. */
    suspend fun precoAnual(): String? = null
    fun comprarAnual(atividade: Activity) = comprar(atividade)
    suspend fun precoMensal(): String? = null

    /** Abre a compra (vitalícia, ou o acesso de 31 dias). O que acontecer chega pelo [Ouvinte]. */
    fun comprar(atividade: Activity, mensal: Boolean = false)

    /**
     * Confere as compras que a loja conhece: reinstalação, outro celular com a mesma conta,
     * compra paga depois (boleto, Pix) ou estorno. Sem resposta da loja, não mexe em nada.
     */
    suspend fun sincronizar()

    fun encerrar()

    interface Ouvinte {
        /** Compra paga. Devolve se o recibo conferiu; só então a loja confirma a entrega. */
        fun comprou(json: String, assinatura: String): Boolean

        /** A compra existe, mas o pagamento ainda não caiu. */
        fun pendente()

        /** A loja respondeu e esta conta não tem a compra vitalícia. */
        fun semCompra()

        /** A loja respondeu e esta conta não tem assinatura mensal ativa. */
        fun semAssinatura() = Unit

        fun falhou(mensagem: String)
    }
}
