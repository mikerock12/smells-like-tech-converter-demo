package br.com.smellsliketech.converter.figurinhas

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

internal fun tomDeTeste(pasta: File): File {
    val amostras = 80_000
    val wav = ByteBuffer.allocate(44 + amostras * 2).order(ByteOrder.LITTLE_ENDIAN)
    wav.put("RIFF".toByteArray()).putInt(wav.capacity() - 8).put("WAVEfmt ".toByteArray())
    wav.putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
    wav.put("data".toByteArray()).putInt(amostras * 2)
    repeat(amostras) { wav.putShort((16000 * sin(2 * PI * 440 * it / 8000)).toInt().toShort()) }
    return File.createTempFile("som-teste", ".wav", pasta).apply { writeBytes(wav.array()) }
}
