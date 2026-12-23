package br.fixa.dunkbot

import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Comportamento tipo player real (pesquisa de partidas/guias do jogo):
 * jogador de verdade NAO empurra o joystick so pra frente. Ele sonda
 * lateralmente lendo o defensor, hesita, finta, muda de direcao, ataca em
 * diagonal, recua pra resetar a posse, sem bola espaça e corta, e na defesa
 * desliza acompanhando com micro-recuos. Esta maquina de fases reproduz esse
 * repertorio com duracoes e angulos variados - nunca um padrao mecanico.
 *
 * Honesto: e coreografia de movimento baseada nos sinais que a leitura
 * entrega (ataque/defesa, bola, anel perto), nao visao perfeita dos 6.
 */
object Comportamento {

    enum class Fase {
        SONDAR_LATERAL,   // com bola: vai-e-volta lateral lendo o defensor
        HESITAR,          // alivia, quase para (mas nao para), ameaca arremesso
        FINTA,            // desvio curto pra um lado e volta
        ATACAR_DIAGONAL,  // infiltra em diagonal, nao reto
        RECUAR_RESET,     // recua pra recomecar a posse (reset)
        ESPACAR,          // sem bola: abre pro perimetro
        CORTAR,           // sem bola: corte em direcao a cesta
        DEFESA_DESLIZE,   // deslize lateral acompanhando
        DEFESA_RECUO,     // micro-recuo mantendo entre homem e cesta
        PUMP_FAKE,        // ameaca arremesso, defensor pula
        STEP_BACK,        // recua criando espaco de arremesso
        SCREEN,           // sem bola: sobe pra screen e rola
        REBOTE,           // vai pra cesta disputar rebote
        CLOSEOUT          // defesa: corre pra contestar arremessador
    }

    private var fase: Fase = Fase.SONDAR_LATERAL
    private var fimFaseMs = 0L
    private var lado = 1f                 // lado dominante da fase (-1/+1)
    private var anguloBase = 0.0          // direcao base da fase (rad)
    private var contextoAnterior: Boolean? = null

    fun reiniciar() {
        fase = Fase.SONDAR_LATERAL; fimFaseMs = 0L; contextoAnterior = null
    }

    /** Nome da fase atual pro overlay (diagnostico honesto). */
    fun nomeFase(): String = fase.name

    private fun duracao(f: Fase): Long = when (f) {
        Fase.SONDAR_LATERAL -> Random.nextLong(700L, 1401L)
        Fase.HESITAR -> Random.nextLong(350L, 701L)
        Fase.FINTA -> Random.nextLong(280L, 501L)
        Fase.ATACAR_DIAGONAL -> Random.nextLong(600L, 1101L)
        Fase.RECUAR_RESET -> Random.nextLong(500L, 901L)
        Fase.ESPACAR -> Random.nextLong(900L, 1601L)
        Fase.CORTAR -> Random.nextLong(500L, 901L)
        Fase.DEFESA_DESLIZE -> Random.nextLong(600L, 1101L)
        Fase.DEFESA_RECUO -> Random.nextLong(400L, 801L)
        Fase.PUMP_FAKE -> Random.nextLong(300L, 551L)
        Fase.STEP_BACK -> Random.nextLong(350L, 601L)
        Fase.SCREEN -> Random.nextLong(700L, 1201L)
        Fase.REBOTE -> Random.nextLong(600L, 1001L)
        Fase.CLOSEOUT -> Random.nextLong(400L, 701L)
    }

    /**
     * Proxima fase conforme contexto, com pesos de jogador real:
     * com bola, sondar/hesitar/fintar antes de atacar; sem bola, espacar
     * mais que cortar; defesa, deslizar mais que recuar.
     */
    private fun proximaFase(e: EstadoJogo): Fase {
        val sorteio = Random.nextInt(100)
        return when {
            e.atacando == false -> when {
                e.anelPerto && sorteio < 30 -> Fase.DEFESA_RECUO
                sorteio < 75 -> Fase.DEFESA_DESLIZE
                else -> Fase.DEFESA_RECUO
            }
            e.comBola == false -> when {
                sorteio < 40 -> Fase.ESPACAR
                sorteio < 62 -> Fase.CORTAR
                sorteio < 80 -> Fase.SCREEN
                sorteio < 92 -> Fase.REBOTE
                else -> Fase.SONDAR_LATERAL
            }
            else -> when (fase) {
                // Depois de atacar/recuar, volta a sondar (nova leitura).
                Fase.ATACAR_DIAGONAL, Fase.RECUAR_RESET -> when {
                    sorteio < 55 -> Fase.SONDAR_LATERAL
                    sorteio < 80 -> Fase.HESITAR
                    else -> Fase.FINTA
                }
                // Sondando/hesitando/fintando: decide atacar, resetar ou seguir lendo.
                else -> when {
                    e.anelPerto && sorteio < 35 -> Fase.FINTA
                    sorteio < 55 -> Fase.ATACAR_DIAGONAL
                    sorteio < 65 -> Fase.SONDAR_LATERAL
                    sorteio < 78 -> Fase.HESITAR
                    sorteio < 86 -> Fase.FINTA
                    sorteio < 92 -> Fase.PUMP_FAKE
                    sorteio < 97 -> Fase.STEP_BACK
                    else -> Fase.RECUAR_RESET
                }
            }
        }
    }

    /**
     * Direcao do joystick neste ciclo (dx, dy em -1..1; dy<0 = pra cima da
     * tela, direcao geral da cesta nos quadros de treino). A direcao gira
     * suavemente dentro da fase e troca de fase em tempos variados.
     */
    fun direcao(e: EstadoJogo, agoraMs: Long): Botoes.Movimento {
        if (e.atacando != contextoAnterior) {
            // Troca ataque<->defesa: fase nova na hora, sem carregar a antiga.
            contextoAnterior = e.atacando
            fimFaseMs = 0L
        }
        if (agoraMs >= fimFaseMs) {
            fase = proximaFase(e)
            fimFaseMs = agoraMs + duracao(fase)
            if (Random.nextInt(100) < 30) lado = -lado
            anguloBase = Random.nextDouble(-0.35, 0.35)
        }
        // Progresso 0..1 dentro da fase pra curvar a direcao (arco humano).
        val restante = (fimFaseMs - agoraMs).coerceAtLeast(0L)
        val progresso = 1f - (restante / 1200f).coerceIn(0f, 1f)
        val curva = sin(progresso * Math.PI).toFloat() // 0 -> 1 -> 0

        val (dx, dy) = when (fase) {
            // Sondar: lateral forte, leve avanco, arco pro lado dominante.
            Fase.SONDAR_LATERAL -> Pair(lado * (0.75f + 0.2f * curva), -0.25f - 0.2f * curva)
            // Hesitar: intensidade baixa, micro vai-e-volta. Nunca zero.
            Fase.HESITAR -> Pair(lado * 0.35f * (if (curva > 0.5f) 1f else -0.6f), -0.15f)
            // Finta: desvio lateral rapido com leve recuo, depois volta.
            Fase.FINTA -> Pair(lado * 0.95f, 0.25f - 0.55f * curva)
            // Atacar: diagonal pra cesta, lado varia - nao e so pra frente.
            Fase.ATACAR_DIAGONAL -> Pair(lado * (0.45f + 0.3f * curva), -0.9f)
            // Reset: recua em diagonal abrindo espaco pra nova leitura.
            Fase.RECUAR_RESET -> Pair(-lado * 0.5f, 0.8f)
            // Espacar: afasta pro perimetro em arco.
            Fase.ESPACAR -> Pair(lado * 0.7f, 0.55f + 0.25f * curva)
            // Cortar: diagonal forte pra cesta sem bola.
            Fase.CORTAR -> Pair(-lado * 0.55f, -0.85f)
            // Defesa: deslize lateral acompanhando, leve ajuste de profundidade.
            Fase.DEFESA_DESLIZE -> Pair(lado * 0.8f, 0.1f - 0.25f * curva)
            // Defesa recuo: mantem entre homem e cesta sem colar.
            Fase.DEFESA_RECUO -> Pair(lado * 0.35f, 0.65f)
            Fase.PUMP_FAKE -> Pair(lado * 0.25f, -0.3f)
            Fase.STEP_BACK -> Pair(lado * 0.45f, 0.85f)
            Fase.SCREEN -> Pair(lado * 0.6f, -0.7f)
            Fase.REBOTE -> Pair(-lado * 0.3f, -0.9f)
            Fase.CLOSEOUT -> Pair(lado * 0.85f, -0.5f)
        }
        // DEFESA COM ALVO MARCADO: movimento em direcao ao circulo de
        // marcacao, parando a distancia de contest (nem colado, nem longe),
        // entre o alvo e a cesta (cesta ~topo). Sem alvo visto, fases acima.
        if (e.atacando == false && e.euX >= 0f && e.oponenteX >= 0f) {
            val vx = e.oponenteX - e.euX; val vy = e.oponenteY - e.euY
            val dist = kotlin.math.hypot(vx, vy)
            if (dist > 0.001f) {
                val intensidade = when {
                    dist > 0.22f -> 1.0f        // longe: corre pro alvo
                    dist > 0.12f -> 0.65f       // aproxima sob controle
                    dist > 0.07f -> 0.30f       // distancia de contest: desliza
                    else -> -0.35f              // colado demais: micro-recuo
                }
                // vies leve pra ficar entre alvo e cesta (pra cima da tela)
                var mx = vx / dist * intensidade
                var my = vy / dist * intensidade - 0.12f
                val n = kotlin.math.hypot(mx, my)
                if (n > 1f) { mx /= n; my /= n }
                return Botoes.Movimento(mx, my)
            }
        }
        // Rotacao leve do angulo base: cada fase sai num angulo diferente.
        val c = cos(anguloBase).toFloat(); val s = sin(anguloBase).toFloat()
        var rx = dx * c - dy * s
        var ry = dx * s + dy * c
        val norma = kotlin.math.sqrt(rx * rx + ry * ry)
        if (norma > 1f) { rx /= norma; ry /= norma }
        if (norma < 0.25f) { rx *= 1.6f; ry *= 1.6f } // nunca quase parado
        return Botoes.Movimento(rx, ry)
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
            e.anelPerto -> escolher(listOf(
                Acao.GIRO_TANQUE to 30,
                Acao.FADEAWAY to 25,
                Acao.GIRAR_SALTAR_TRAS to 20,
                Acao.CARGA_GIRO_ENTERRADA to 25
            ) + if (moralPronta) listOf(Acao.PASSADA_DO_REI to 25) else emptyList())
            // Angulo livre: combos que terminam em cesta, variando a entrada.
            else -> escolher(listOf(
                Acao.INFILTRAR_CARGA_ENTERRADA to 26,
                Acao.CARGA_GIRO_ENTERRADA to 22,
                Acao.ENTERRADA_TANQUE to 16,
                Acao.COM_UMA_MAO to 14,
                Acao.PULL_UP to 10,
                Acao.PUMP_FAKE to 7,
                Acao.STEP_BACK to 7,
                Acao.CONCENTRADO_3 to 5
            ) + if (moralPronta) listOf(Acao.PASSADA_DO_REI to 20) else emptyList())
        }
    }

    /** ASSISTIDO = semi-manual: Fixa SO movimenta; bot decide e executa
     *  tudo o resto (atacar, combos, arremessar, passar). Mesmo repertorio
     *  do automatico + passe quando marcado, sem esperar janela perfeita. */
    fun comboAssistido(e: EstadoJogo): Acao {
        if (e.anelPerto && kotlin.random.Random.nextInt(100) < 18) {
            ultimo = Acao.PASSAR_LIVRE; return Acao.PASSAR_LIVRE
        }
        return comboAtaque(e)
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
