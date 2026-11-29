package br.com.smellsliketech.converter.imagem

import org.json.JSONObject

internal data class EspacoDaFoto(val x: Int, val y: Int, val largura: Int, val altura: Int)

internal enum class TemaDaColagem(
    val titulo: String,
    val descricao: String,
    val altura: Int,
    val fundo: String,
    val moldura: String,
    val espacos: List<EspacoDaFoto>,
) {
    DUETO("Dueto", "2 fotos lado a lado · quadrado", 1080, "#efe5d5", "#fffcf7", listOf(
        EspacoDaFoto(48, 132, 476, 816), EspacoDaFoto(556, 132, 476, 816),
    )),
    EDITORIAL("Editorial", "1 foto grande e 2 menores · retrato", 1350, "#19232f", "#d3dbe5", listOf(
        EspacoDaFoto(48, 48, 984, 738), EspacoDaFoto(48, 818, 476, 484), EspacoDaFoto(556, 818, 476, 484),
    )),
    GRADE("Grade", "4 fotos com o mesmo espaço · quadrado", 1080, "#e6ebdf", "#fbfcf5", listOf(
        EspacoDaFoto(48, 48, 476, 476), EspacoDaFoto(556, 48, 476, 476),
        EspacoDaFoto(48, 556, 476, 476), EspacoDaFoto(556, 556, 476, 476),
    )),
    MEMORIAS("Memórias", "3 fotos empilhadas · formato de stories", 1920, "#4d313b", "#f5e4da", listOf(
        EspacoDaFoto(76, 68, 928, 572), EspacoDaFoto(76, 674, 928, 572), EspacoDaFoto(76, 1280, 928, 572),
    ));

    val largura = 1080

    fun documento(fotos: List<Pair<String, FonteImagem>>): JSONObject {
        require(fotos.size == espacos.size) { "Selecione ${espacos.size} fotos para o tema $titulo." }
        val doc = DocumentoDeImagem.novo("Colagem $titulo", largura, altura)
        doc.getJSONObject("canvas").put("fundo", fundo)
        val camadas = doc.getJSONArray("layers")
        // Cada moldura fica sob as fotos. As fotos inteiras permanecem editáveis e podem ser movidas.
        for (espaco in espacos) {
            val quadro = DocumentoDeImagem.camadaNova("forma", "Moldura ${camadas.length() + 1}")
                .put("bloqueada", true).put("x", espaco.x).put("y", espaco.y)
            quadro.getJSONObject("forma").put("largura", espaco.largura).put("altura", espaco.altura)
                .put("preenchimento", moldura)
            camadas.put(quadro)
        }
        fotos.zip(espacos).forEach { (foto, espaco) ->
            val (nome, fonte) = foto
            val (w, h) = fonte.bitmap.width to fonte.bitmap.height
            val escala = minOf((espaco.largura - 20.0) / w, (espaco.altura - 20.0) / h, 16.0)
            camadas.put(DocumentoDeImagem.camadaNova("foto", nome).put("asset", fonte.id).put("escala", escala)
                .put("x", espaco.x + (espaco.largura - w * escala) / 2)
                .put("y", espaco.y + (espaco.altura - h * escala) / 2))
        }
        DocumentoDeImagem.conferir(doc)
        return doc
    }
}
