package br.fixa.dunkbot

import kotlin.math.hypot

/**
 * Tracking com continuidade (prova modelo-leve 2026-12-23: o gargalo e
 * contexto/continuidade, nao enxergar o anel num quadro isolado).
 *
 * Filtro alfa-beta simples por alvo (meu anel, circulo de marcacao):
 * guarda posicao + velocidade entre quadros e PREVE onde o alvo deve
 * estar. Um quadro falho nao apaga o alvo: a posicao prevista segura
 * por ate [MAX_FALHAS] quadros, com velocidade amortecida. Candidato
 * longe da previsao e rejeitado (outro jogador/falso positivo), nunca
 * teleporta o alvo. Depois de [MAX_FALHAS] sem ver, o rastro morre:
 * sem inventar alvo fantasma.
 */
class RastreadorAlvo {
    var x = -1f; private set
    var y = -1f; private set
    private var vx = 0f
    private var vy = 0f
    var falhas = 99; private set
    val ativo get() = x >= 0f && falhas <= MAX_FALHAS

    fun reiniciar() { x = -1f; y = -1f; vx = 0f; vy = 0f; falhas = 99 }

    /** Posicao prevista pro proximo quadro (-1,-1 sem rastro). */
    fun previsao(): Pair<Float, Float> =
        if (!ativo) -1f to -1f
        else (x + vx).coerceIn(0f, 1f) to (y + vy).coerceIn(0f, 1f)

    /**
     * Posicao prevista daqui a [quadros] quadros (fracao vale), pra
     * compensar a latencia do laco captura->deteccao->gesto: o movimento
     * mira onde o alvo VAI estar, nao onde ele estava no quadro lido.
     * Deslocamento limitado a 0,07 da tela: drible muda de direcao num
     * instante e extrapolar longe vira correr atras de fantasma.
     * SO pro movimento: toco/roubada seguem exigindo alvo visto neste
     * quadro, perto e confirmado.
     */
    fun previsaoApos(quadros: Float): Pair<Float, Float> {
        if (!ativo) return -1f to -1f
        var dx = vx * quadros; var dy = vy * quadros
        val d = hypot(dx, dy)
        if (d > 0.07f) { dx *= 0.07f / d; dy *= 0.07f / d }
        return (x + dx).coerceIn(0f, 1f) to (y + dy).coerceIn(0f, 1f)
    }

    /**
     * Atualiza com o candidato deste quadro (null = nao viu).
     * Retorna (x, y, vistoNesteQuadro); x=-1 = sem alvo.
     */
    fun atualizar(candX: Float?, candY: Float?): Triple<Float, Float, Boolean> {
        if (candX != null && candY != null) {
            if (!ativo) {
                x = candX; y = candY; vx = 0f; vy = 0f; falhas = 0
                return Triple(x, y, true)
            }
            val (px, py) = previsao()
            val dist = hypot(candX - px, candY - py)
            // Portao de associacao: cresce um pouco a cada falha (o alvo
            // andou enquanto nao vi), mas tem teto - longe nao e ele.
            val portao = minOf(0.16f + falhas * 0.03f, 0.28f)
            if (dist <= portao) {
                // Velocidade: mistura do deslocamento medido com a anterior.
                vx = 0.6f * vx + 0.4f * (candX - x)
                vy = 0.6f * vy + 0.4f * (candY - y)
                // Posicao: candidato manda, previsao suaviza o tremor.
                x = 0.75f * candX + 0.25f * px
                y = 0.75f * candY + 0.25f * py
                falhas = 0
                return Triple(x, y, true)
            }
            // Candidato longe da previsao: nao e este alvo. Conta falha.
        }
        if (!ativo) { reiniciar(); return Triple(-1f, -1f, false) }
        falhas++
        if (falhas > MAX_FALHAS) { reiniciar(); return Triple(-1f, -1f, false) }
        // Quadro falho: anda com a previsao, velocidade amortecendo.
        // Clamp na tela: sem isso o rastro saia pra x=1,20 no log.
        x = (x + vx).coerceIn(0f, 1f); y = (y + vy).coerceIn(0f, 1f)
        vx *= 0.85f; vy *= 0.85f
        return Triple(x, y, false)
    }

    companion object { const val MAX_FALHAS = 8 }
}
