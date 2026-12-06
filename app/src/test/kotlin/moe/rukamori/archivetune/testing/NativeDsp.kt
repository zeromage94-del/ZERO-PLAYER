package moe.rukamori.archivetune.testing

import org.junit.Assume

/**
 * O filtro DJ roda em código nativo (libyuma_analysis.so, compilada só para Android).
 * Na JVM dos testes unitários a biblioteca não existe, então esses testes são pulados
 * (com o motivo no relatório) em vez de falhar; eles valem num aparelho/emulador.
 */
object NativeDsp {
    val available: Boolean by lazy { runCatching { System.loadLibrary("yuma_analysis") }.isSuccess }

    fun assumeAvailable() =
        Assume.assumeTrue("libyuma_analysis indisponível na JVM: teste de DSP nativo pulado", available)
}
