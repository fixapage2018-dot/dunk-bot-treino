package br.fixa.dunkbot

/**
 * Dimensoes da captura: SEMPRE paisagem, metade da resolucao real.
 *
 * O jogo roda em paisagem (2400x1080 no Redmi do Fixa) e os templates de
 * HUD sao de quadro paisagem 1200x540. Captura nascendo em retrato
 * (1080x2400, bot iniciado com o celular em pe) nunca entregou quadro
 * utilizavel no jogo - overlay "sem quadro ha 15s | captura 1080x2400".
 * Metade da resolucao = exatamente a resolucao dos templates, quadro
 * 4x mais leve pro espelho entregar sem travar.
 */
object CapturaDimensoes {
    /** Retorna (largura, altura) da captura: paisagem, metade do real. */
    fun calcular(larguraTela: Int, alturaTela: Int): Pair<Int, Int> {
        val maior = maxOf(larguraTela, alturaTela)
        val menor = minOf(larguraTela, alturaTela)
        if (maior <= 0 || menor <= 0) return Pair(1200, 540)
        // Metade, mas nunca abaixo de 640 no lado maior (legibilidade HUD).
        val escala = if (maior / 2 >= 640) 2 else 1
        return Pair(maior / escala, menor / escala)
    }
}
