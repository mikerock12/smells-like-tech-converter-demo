package br.com.smellsliketech.converter.player

/** Protocolo JSON executado pelo mesmo núcleo Rust das demais plataformas. */
internal class ProtocoloDoPlayer : AutoCloseable {
    private var handle = PlayerNative.protocolCreate()

    fun executar(pedido: String): String {
        require(handle != 0L) { "A sessão do Player está fechada." }
        require(pedido.toByteArray().size <= 64 * 1024) { "O comando excede 64 KiB." }
        return requireNotNull(PlayerNative.protocolExecute(handle, pedido))
    }

    override fun close() {
        val atual = handle
        handle = 0
        if (atual != 0L) PlayerNative.protocolDestroy(atual)
    }

    companion object {
        const val ESQUEMA = "slt.player.v1"
        fun capacidades(plataforma: Int, backend: Int): String =
            requireNotNull(PlayerNative.protocolCapabilities(plataforma, backend))
    }
}
