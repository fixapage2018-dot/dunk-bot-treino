package br.fixa.dunkbot

import kotlin.math.hypot
import kotlin.random.Random

/**
 * Movimento AUTOMATICO somente em direcao a alvo PERCEBIDO neste quadro
 * (regra dura do relatorio de 2026-12-23 20:41: o automatico disparou 259
 * gestos de joystick com AGUARDAR_LEITURA em 259/302 quadros, anel visto em
 * 14,2% - correndo aleatorio e pra tras por fases sorteadas sem percepcao).
 *
 * Acabou a maquina de fases aleatorias (SONDAR/FINTA/RECUAR/STEP_BACK...):
 *  - DEFESA: alvo = circulo de marcacao do oponente percebido; corre pra ele
 *    e PARA a distancia de contest (nao cola, nao recua, nao desliza no escuro).
 *  - ATAQUE: exige meu anel E o icone-bola percebidos neste quadro; alvo =
 *    cesta (referencia fixa do mapa de HUD, 488x170 em 1000x1000) e so anda
 *    se a cesta estiver ACIMA de mim - nunca corre pra tras da quadra.
 *  - Sem alvo percebido = null = joystick SOLTO, personagem parado.
 *    Parado por falta de percepcao e o comportamento certo; correr cego nao.
 *
 * Honesto: a cesta nao e detectada por visao (estrutura fina, muda de zoom);
 * por isso o ataque so anda com anel + icone-bola vistos e para perto dela.
 */
object Comportamento {

    // Cesta no mapa de HUD dos videos do Fixa (analise/MAPA-HUD-VIDEO-TREINO).
    private const val CESTA_X = 0.488f
    private const val CESTA_Y = 0.170f

    // Distancias em coordenadas normalizadas da tela (0..1), mesmas dos aneis.
    private const val DIST_CONTEST = 0.085f  // defesa: parou aqui, contestando
    private const val DIST_CESTA_COM_BOLA = 0.10f
    private const val DIST_CESTA_SEM_BOLA = 0.16f // nao lotar o garrafao

    @Volatile private var ultimoAlvo = "PARADO_SEM_ALVO"

    fun reiniciar() { ultimoAlvo = "PARADO_SEM_ALVO" }

    /** Alvo atual do movimento pro overlay/relatorio (diagnostico honesto). */
    fun nomeFase(): String = ultimoAlvo

    /**
     * Direcao do joystick neste quadro, ou null = PARADO (soltar joystick).
     * Alvo percebido = visto agora OU rastreado com previsao (tracking:
     * 1 quadro falho nao para o boneco; rastro velho morre sozinho no
     * RastreadorAlvo). Sem rastro nenhum: parado, nunca fase aleatoria.
     */
    fun direcao(e: EstadoJogo): Botoes.Movimento? {
        // Sem contexto de partida ou sem meu anel (nem rastreado): parado.
        if (e.atacando == null || e.euX < 0f) {
            ultimoAlvo = "PARADO_SEM_ALVO"; return null
        }
        return if (e.atacando == false) direcaoDefesa(e) else direcaoAtaque(e)
    }

    private fun direcaoDefesa(e: EstadoJogo): Botoes.Movimento? {
        // Alvo: circulo de marcacao percebido OU oponente do modelo
        // fresco e acionavel. Sem nenhum dos dois: parado, nunca cego.
        val usaModelo = e.oponenteX < 0f && e.modeloFresco && e.modeloOppAcionavel
        if (e.oponenteX < 0f && !usaModelo) { ultimoAlvo = "PARADO_SEM_ALVO"; return null }
        // Mira na posicao PREVISTA do alvo (latencia compensada): num
        // jogo rapido, correr pra onde ele estava e chegar atrasado.
        val alvoX = when {
            usaModelo -> e.modeloOppX
            e.oponentePrevX >= 0f -> e.oponentePrevX
            else -> e.oponenteX
        }
        val alvoY = when {
            usaModelo -> e.modeloOppY
            e.oponentePrevY >= 0f -> e.oponentePrevY
            else -> e.oponenteY
        }
        val euX = if (e.euPrevX >= 0f) e.euPrevX else e.euX
        val euY = if (e.euPrevY >= 0f) e.euPrevY else e.euY
        val vx = alvoX - euX
        val vy = alvoY - euY
        val dist = hypot(vx, vy)
        if (dist <= DIST_CONTEST) {
            // Chegou: fica parado contestando. Sem micro-recuo, sem colar.
            ultimoAlvo = if (usaModelo) "ALVO_MODELO_PERTO_PARADO" else "ALVO_MARCACAO_PERTO_PARADO"
            return null
        }
        ultimoAlvo = if (usaModelo) "ALVO_MODELO_OPP" else "ALVO_MARCACAO"
        val intensidade = when {
            dist > 0.22f -> 1.0f   // longe: corre pro alvo
            dist > 0.12f -> 0.7f   // aproxima sob controle
            else -> 0.45f          // chegando: nao passa do alvo
        }
        return Botoes.Movimento(vx / dist * intensidade, vy / dist * intensidade)
    }

    private fun direcaoAtaque(e: EstadoJogo): Botoes.Movimento? {
        // Sem icone-bola percebido nao sei onde a posse esta: parado.
        if (e.iconeBolaX < 0f) { ultimoAlvo = "PARADO_SEM_ALVO"; return null }
        // Cesta tem que estar acima de mim; na altura dela ou acima, parar -
        // nunca correr pra tras da quadra atras de referencia fixa.
        // Posicao prevista (latencia compensada) pra nao passar do ponto.
        val euX = if (e.euPrevX >= 0f) e.euPrevX else e.euX
        val euY = if (e.euPrevY >= 0f) e.euPrevY else e.euY
        if (euY <= CESTA_Y + 0.06f) {
            ultimoAlvo = "CESTA_NA_ALTURA_PARADO"; return null
        }
        val vx = CESTA_X - euX
        val vy = CESTA_Y - euY
        val dist = hypot(vx, vy)
        val distParar = if (e.euComBola) DIST_CESTA_COM_BOLA else DIST_CESTA_SEM_BOLA
        if (dist <= distParar) {
            ultimoAlvo = "CESTA_PERTO_PARADO"; return null
        }
        ultimoAlvo = if (e.euComBola) "CESTA_COM_BOLA" else "CESTA_SEM_BOLA"
        val intensidade = when {
            dist > 0.30f -> 1.0f
            dist > 0.18f -> 0.75f
            else -> 0.5f
        }
        var dx = vx / dist; var dy = vy / dist
        // Defensor do modelo colado na frente: desvia pro lado oposto
        // dele (percebido, nao sorteado) mantendo rumo a cesta.
        if (e.euComBola && e.modeloFresco && e.modeloOppAcionavel &&
            e.modeloOppDist in 0f..0.09f) {
            val ox = e.modeloOppX - euX; val oy = e.modeloOppY - euY
            val od = hypot(ox, oy)
            if (od > 0.001f) {
                dx += -oy / od * 0.8f; dy += ox / od * 0.8f
                val nd = hypot(dx, dy); dx /= nd; dy /= nd
                ultimoAlvo = "CESTA_DESVIO_MODELO"
            }
        }
        return Botoes.Movimento(dx * intensidade, dy * intensidade)
    }
}

/**
 * Repertorio de combos: jogador nao tem 1 combo so. Escolhe por contexto
 * (defensor colado, Moral pronta, sem bola) variando e evitando repetir o
 * ultimo - combos que terminam em cesta e combos de criacao de espaco.
 */
object Repertorio {
    private var ultimo: Acao? = null
    private var cacheAcao: Acao? = null
    private var cacheAteMs = 0L
    private var cacheChave = ""
    private val historico = ArrayDeque<Acao>()

    fun reiniciar() { ultimo = null; historico.clear(); cacheAcao = null; cacheAteMs = 0L }

    private fun escolher(opcoes: List<Pair<Acao, Int>>): Acao {
        val filtradas = opcoes.filter { it.first != ultimo }
            .ifEmpty { opcoes }
        val total = filtradas.sumOf { it.second }
        var sorteio = Random.nextInt(total)
        for ((acao, peso) in filtradas) {
            sorteio -= peso
            if (sorteio < 0) {
                ultimo = acao
                historico.addLast(acao)
                if (historico.size > 4) historico.removeFirst()
                return acao
            }
        }
        return filtradas.last().first.also { ultimo = it }
    }

    /** Combo de ataque com bola, conforme o que a leitura enxerga.
     *  Escolha em cache por ~2,5s: decidir() roda ~8x/s e trocar de combo
     *  a cada ciclo furava o cooldown e virava spam/bugado. */
    fun comboAtaque(e: EstadoJogo): Acao {
        val chave = "${e.anelPerto}|${(e.moralPassada ?: 0) >= 1300 || e.habilidadePronta}"
        val agora = System.currentTimeMillis()
        val emCache = cacheAcao
        if (emCache != null && chave == cacheChave && agora < cacheAteMs) return emCache
        val escolhido = escolherComboAtaque(e)
        cacheAcao = escolhido; cacheChave = chave; cacheAteMs = agora + 2500L
        return escolhido
    }

    private fun escolherComboAtaque(e: EstadoJogo): Acao {
        val moralPronta = (e.moralPassada ?: 0) >= 1300 || e.habilidadePronta
        return when {
            // Defensor colado: giro, fadeaway, girar-e-saltar, passada.
            // James '16 colado: Side Dribble->Forward Post->Turn&Fade
            // (buff: sem exigir Super Physique/2s), Shoulder Drop->
            // Explosive Start, Forward Post->Step-back.
            e.anelPerto -> escolher(listOf(
                Acao.SIDE_DRIBBLE_POST_FADE to 35,
                Acao.SHOULDER_DROP_EXPLOSIVE to 30,
                Acao.POST_STEPBACK to 20,
                Acao.DOMINANT_JUMPER to 15
            ))
            // Angulo livre: combos que terminam em cesta, variando a entrada.
            // Angulo livre '16: Shoulder Drop/Explosive -> Tomahawk,
            // Dominant Jumper de meia distancia (buff), pull-up.
            else -> escolher(listOf(
                Acao.TOMAHAWK_SLAM to 30,
                Acao.SHOULDER_DROP_EXPLOSIVE to 25,
                Acao.DOMINANT_JUMPER to 20,
                Acao.SIDE_DRIBBLE_POST_FADE to 10,
                Acao.PULL_UP to 8,
                Acao.PUMP_FAKE to 7
            ))
        }
    }

    /** ASSISTIDO = semi-manual: Fixa SO movimenta; bot decide e executa
     *  SO TOQUE UNICO (combo com direcao de joystick nao cabe sem
     *  brigar com o movimento dele; sequencia completa e do automatico).
     *  Acoes aqui tem 1o toque fora do slot Defesa (SLOT_3). */
    fun comboAssistido(e: EstadoJogo): Acao {
        val colado = e.anelPerto || (e.modeloFresco && e.modeloOppAcionavel &&
            e.modeloOppDist in 0f..0.12f)
        if (colado && kotlin.random.Random.nextInt(100) < 18) {
            ultimo = Acao.PASSAR_LIVRE; return Acao.PASSAR_LIVRE
        }
        val escolhido = if (colado) escolher(listOf(
            Acao.TOMAHAWK_SLAM to 40, Acao.DOMINANT_JUMPER to 35,
            Acao.PULL_UP to 25
        )) else escolher(listOf(
            Acao.DOMINANT_JUMPER to 40, Acao.TOMAHAWK_SLAM to 35,
            Acao.PULL_UP to 15, Acao.PUMP_FAKE to 10
        ))
        ultimo = escolhido
        return escolhido
    }

    /** Defesa perto: roubada so em janela; contest e dash alternam pra
     *  nao virar spam de steal (pesquisa: spam = vendido). */
    fun defesa(e: EstadoJogo): Decisao {
        val acao = escolher(listOf(
            Acao.ROUBADA to 40, Acao.CONTEST_DEFESA to 40,
            Acao.DASH_RECUPERACAO to 20))
        return Decisao(acao, "defesa perto: ${acao.name.lowercase().replace('_',' ')}")
    }

    fun semBola(): Acao = escolher(listOf(
        Acao.ESPACAR_SEM_BOLA to 40, Acao.CORTAR_SEM_BOLA to 25,
        Acao.SCREEN_SEM_BOLA to 20, Acao.REBOTE to 15))
}
