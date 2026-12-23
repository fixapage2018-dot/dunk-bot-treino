package br.fixa.dunkbot

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/**
 * Leitura leve por amostragem de pixels nas regioes fixas do HUD.
 * Base medida nos videos do Fixa: habilidade/personagem 98%, ataque x defesa ~93%.
 * Aqui vai a versao inicial por cor; templates dos rotulos entram na calibracao ao vivo.
 */
object LeitorTela {
    private fun pixel(b: Bitmap, x1000: Int, y1000: Int): Int {
        val x = (x1000 * b.width / 1000).coerceIn(0, b.width - 1)
        val y = (y1000 * b.height / 1000).coerceIn(0, b.height - 1)
        return b.getPixel(x, y)
    }
    private fun mediaRegiao(b: Bitmap, x1000: Int, y1000: Int, raio: Int = 6): Triple<Int, Int, Int> {
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        for (dx in -raio..raio step 3) for (dy in -raio..raio step 3) {
            val c = pixel(b, x1000 + dx, y1000 + dy)
            r += Color.red(c); g += Color.green(c); bl += Color.blue(c); n++
        }
        return Triple((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    fun ler(b: Bitmap): EstadoJogo {
        // Arco verde da habilidade principal cheia (visivel nos quadros de treino).
        val (r, g, bl) = mediaRegiao(b, 830, 330)
        val habilidadePronta = g > 150 && g > r + 40 && g > bl + 40
        // Contexto: botao inferior direito muda de rotulo; heuristica inicial por brilho
        // da regiao do rotulo. Substituir por template "Arremessar" x "Negacao Absoluta".
        val (r2, g2, b2) = mediaRegiao(b, 872, 855)
        val brilho = (r2 + g2 + b2) / 3
        return EstadoJogo(
            atacando = if (abs(brilho - 128) < 10) null else brilho > 128,
            habilidadePrincipal = if (habilidadePronta) "Passada do Rei (pronta)" else null,
            moralPassada = if (habilidadePronta) 1300 else null
        )
    }
}
