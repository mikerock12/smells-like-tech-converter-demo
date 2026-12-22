package br.com.smellsliketech.converter.player

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.widget.FrameLayout
import androidx.annotation.RequiresApi

/** A superfície de vídeo permanece com o compositor. O filtro roda sobre a camada do visor. */
@RequiresApi(33)
internal class FiltrosDeVideo {
    private val shader = RuntimeShader(
        """
        uniform shader picture;
        uniform float2 pitch;
        uniform float4 look;

        half4 main(float2 p) {
            half4 original = picture.eval(p);
            if (original.a == 0.0) return original;
            half3 rgb = original.rgb;
            if (look.y != 0.0 || look.z != 0.0 || look.w != 0.0) {
                half3 a = picture.eval(p - float2(0.0, pitch.y)).rgb;
                half3 b = picture.eval(p + float2(0.0, pitch.y)).rgb;
                if (look.w != 0.0 && mod(floor(p.y / pitch.y), 2.0) > 0.5)
                    rgb = (a + b) * 0.5;
                if (look.y != 0.0 || look.z != 0.0) {
                    half3 average = (a + b + picture.eval(p - float2(pitch.x, 0.0)).rgb
                        + picture.eval(p + float2(pitch.x, 0.0)).rgb) * 0.25;
                    rgb = mix(rgb, average, half(look.z)) + (rgb - average) * half(look.y);
                }
            }
            rgb = clamp(rgb, 0.0, original.a);
            return half4(pow(rgb / original.a, half3(1.0 / look.x)) * original.a, original.a);
        }
        """.trimIndent(),
    )
    private var ativo = false
    private var ultimos = Filtro(1f, 0f, 0f, false, 1f)
    private data class Filtro(val gama: Float, val nitidez: Float, val ruido: Float, val desentrelacar: Boolean, val passo: Float)

    fun atualizar(visor: FrameLayout, valor: GeometriaDoVideo, altura: Int) {
        val mostrar = valor.gama != 1f || valor.nitidez != 0f || valor.ruido != 0f || valor.desentrelacar
        if (mostrar) {
            val passo = if (altura > 0 && visor.height > 0) visor.height.toFloat() / altura else 1f
            val novo = Filtro(valor.gama, valor.nitidez, valor.ruido, valor.desentrelacar, passo)
            if (ativo && novo == ultimos) return
            ultimos = novo
            shader.setFloatUniform("pitch", passo, passo)
            shader.setFloatUniform("look", valor.gama, valor.nitidez, valor.ruido, if (valor.desentrelacar) 1f else 0f)
            visor.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "picture"))
        } else if (ativo) visor.setRenderEffect(null)
        ativo = mostrar
    }
}
