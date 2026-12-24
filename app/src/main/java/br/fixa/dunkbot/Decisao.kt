package br.fixa.dunkbot

/** Estado lido da tela a cada ciclo. Campos nulos = ainda nao lido com confianca. */
data class EstadoJogo(
    val atacando: Boolean? = null,          // true=ataque, false=defesa
    val comBola: Boolean? = null,           // LeBron do Fixa com a bola
    val habilidadePrincipal: String? = null, // ex.: "Passada do Rei"
    val moralPassada: Int? = null,          // 0..2600, custo 1300/carga
    val defensorDistanciaM: Float? = null,  // estimativa pelos aneis de distancia
    val companheiroLivre: Boolean? = null,
    val doisMarcando: Boolean = false,
    val defensorRecuou: Boolean = false,
    val atacanteAnimandoArremesso: Boolean = false,
    val placarDiferenca: Int = 0,           // negativo = perdendo
    // Diagnostico honesto pro overlay (print do Fixa mostra onde travou):
    val quadroLargura: Int = 0,
    val quadroAltura: Int = 0,
    val scoreHabilidade: Float = 0f,        // melhor Dice do rotulo (limiar 0.32)
    val scoreContexto: Float = 0f           // melhor Dice ataque/defesa (limiar 0.35)
    ,
    // Sinais de janela (aproximacao honesta, nao deteccao perfeita):
    val habilidadePronta: Boolean = false,  // arco verde da habilidade principal
    val bolaSubindo: Boolean = false,       // bola laranja subindo rapido = arremesso/enterrada animando
    val anelPerto: Boolean = false,         // aneis dos jogadores proximos no centro da quadra
    // Cerebro minimo de entidades (centroides normalizados 0..1, -1 = nao viu).
    // Meu anel: azul atacando, vermelho defendendo (cor vira com o lado).
    // Honesto: centroide de cor, nao separa os 6 jogadores.
    val euX: Float = -1f, val euY: Float = -1f,
    // Meu anel foi VISTO neste quadro (false = posicao segurada por
    // continuidade da leitura). Movimento e toco/roubada so com true:
    // agir sobre posicao velha era correr/pular atras de fantasma.
    val euNesteQuadro: Boolean = false,
    val oponenteX: Float = -1f, val oponenteY: Float = -1f,
    // Circulo de marcacao VISTO neste quadro (false = posicao prevista
    // pelo tracking). Toco/roubada so com true + perto confirmado;
    // movimento pode usar a previsao (nao some por 1 quadro falho).
    val oponenteNesteQuadro: Boolean = false,
    // Posicoes PREVISTAS compensando a latencia do laco (atual +
    // velocidade * latencia/dt, ver LeitorTela/RastreadorAlvo).
    // Movimento usa a prevista; toco/roubada NAO (so visto+perto+
    // confirmado nas posicoes atuais). -1 = sem rastro/sem contexto.
    val euPrevX: Float = -1f, val euPrevY: Float = -1f,
    val oponentePrevX: Float = -1f, val oponentePrevY: Float = -1f,
    val bolaX: Float = -1f, val bolaY: Float = -1f,
    val oponentePerto: Boolean = false,     // centroide do anel oposto perto do meu
    val bolaPertoDeMim: Boolean = false,
    // Icone de bola azul c/ aro branco acima da cabeca (prova offline:
    // sequencia de ataque 14/14 quadros; nao marca oponente). -1 = nao vi.
    val iconeBolaX: Float = -1f, val iconeBolaY: Float = -1f,
    val euComBola: Boolean = false,        // icone colado acima do meu anel
    val companheiroComBola: Boolean = false // icone visto longe de mim
) {
    /** O que o bot enxerga, pro overlay: eu/oponente/bola ou nao viu. */
    fun resumoEntidades(): String {
        fun pos(x: Float, y: Float) =
            if (x < 0f) "nao vi" else "(%.2f,%.2f)".format(x, y)
        return "vejo eu ${pos(euX, euY)}${if (euX >= 0f && !euNesteQuadro) "~rastreado" else ""}" +
            " oponente ${pos(oponenteX, oponenteY)}${if (oponenteX >= 0f && !oponenteNesteQuadro) "~rastreado" else ""}" +
            (if (oponentePerto) " PERTO" else "") +
            " icone-bola ${pos(iconeBolaX, iconeBolaY)}" +
            (if (euComBola) " EU COM BOLA" else if (companheiroComBola) " companheiro com bola" else "")
    }
}

/** ASSISTIDO: Fixa move o boneco, bot so dispara habilidade/combo/toco/roubada.
 *  AUTOMATICO: bot move quase constante tipo player real + decisoes/combos. */
enum class ModoBot { ASSISTIDO, AUTOMATICO }

/** Limiares ajustaveis do timing (calibrar no treino contra bot). */
object Limiares {
    const val COOLDOWN_ROUBADA_MS = 5000L   // errar roubada deixa estatico: nunca spam
    const val COOLDOWN_TOCO_MS = 3500L
    const val COOLDOWN_COMBO_MS = 6000L
    const val COOLDOWN_PASSADA_MS = 5000L
    const val COOLDOWN_GLOBAL_MS = 1800L // anti-spam: 1 acao por janela
    const val COOLDOWN_REBOTE_MS = 4000L
}

enum class Acao {
    INFILTRAR_CARGA_ENTERRADA, PASSAR_LIVRE, PASSADA_DO_REI, FADEAWAY,
    CONCENTRADO_3, ESPACAR_SEM_BOLA, DEFENDER_POSICAO, NEGACAO_ABSOLUTA,
    ROUBADA, GIRO_TANQUE, AGUARDAR_LEITURA,
    // Repertorio de combos (pesquisa de partidas/guias): nao e 1 combo so.
    CARGA_GIRO_ENTERRADA, GIRAR_SALTAR_TRAS, COM_UMA_MAO, ENTERRADA_TANQUE,
    CORTAR_SEM_BOLA, PUMP_FAKE, STEP_BACK, PULL_UP, SCREEN_SEM_BOLA,
    REBOTE, CONTEST_DEFESA, DASH_RECUPERACAO,
    // James '16 (kit novo do Fixa, buff 23/12/2026):
    SIDE_DRIBBLE_POST_FADE, SHOULDER_DROP_EXPLOSIVE, TOMAHAWK_SLAM,
    DOMINANT_JUMPER, POST_STEPBACK, CHASEDOWN_BLOCK
}

data class Decisao(val acao: Acao, val motivo: String)

/**
 * Toco/roubada SO com alvo perto CONFIRMADO (regra dura, relatorio
 * 2026-12-23 20:41: toco no vento sem ninguem perto). Exige, ao mesmo tempo:
 *  - meu anel visto NESTE quadro e circulo de marcacao percebido;
 *  - distancia REAL pequena entre meu anel e o alvo (<= [DIST_MAX],
 *    bem menor que o "perto" generico de 0,20 da leitura);
 *  - isso em [QUADROS] quadros seguidos, com o alvo sem saltar de lugar
 *    (salto grande = outro falso positivo, recomeca a contagem).
 * Sem ninguem perto confirmado: nunca toco, nunca roubada.
 */
object ConfirmacaoOponente {
    const val QUADROS = 3
    const val DIST_MAX = 0.15f
    private const val SALTO_MAX = 0.12f

    private var seguidos = 0
    private var ultimoX = -1f
    private var ultimoY = -1f

    /** Distancia real meu anel -> alvo neste quadro (-1 = nao da pra medir). */
    fun distancia(e: EstadoJogo): Float =
        if (e.euX < 0f || e.oponenteX < 0f) -1f
        else kotlin.math.hypot(e.oponenteX - e.euX, e.oponenteY - e.euY)

    fun atualizar(e: EstadoJogo): Boolean {
        val dist = distancia(e)
        val pertoDeVerdade = e.euNesteQuadro && e.oponenteNesteQuadro && dist in 0f..DIST_MAX
        if (!pertoDeVerdade) {
            seguidos = 0; ultimoX = -1f; ultimoY = -1f
            return false
        }
        val saltou = ultimoX >= 0f &&
            kotlin.math.hypot(e.oponenteX - ultimoX, e.oponenteY - ultimoY) > SALTO_MAX
        seguidos = if (saltou) 1 else seguidos + 1
        ultimoX = e.oponenteX; ultimoY = e.oponenteY
        return seguidos >= QUADROS
    }
    fun reiniciar() { seguidos = 0; ultimoX = -1f; ultimoY = -1f }
}

/** Regras do playbook do LeBron base (build fisica). Somente treino contra bot. */
object MotorDecisao {
    fun decidir(e: EstadoJogo): Decisao {
        // SEM CONTEXTO = NAO AGE. Agir em leitura parcial fazia o bot
        // clicar loucamente no MENU do jogo (relato do Fixa). Quem decide
        // se esta em partida e o PortaoPartida; aqui e defesa em profundidade.
        if (e.atacando == null) {
            return Decisao(Acao.AGUARDAR_LEITURA, "sem HUD de partida: nao clico em nada")
        }
        // NADA DE ACAO SEM PERCEPCAO: sem ver meu anel, nao ajo.
        if (e.euX < 0f) return Decisao(Acao.AGUARDAR_LEITURA, "nao vi meu anel: zero acao")
        if (!e.atacando) {
            val opConfirmado = ConfirmacaoOponente.atualizar(e)
            return when {
                // Toco SO com oponente perto de verdade + bola subindo.
                // (Antes: toco no ar sem inimigo - autoclicker, relato Fixa.)
                opConfirmado && (e.atacanteAnimandoArremesso || e.bolaSubindo) ->
                    Decisao(Acao.CHASEDOWN_BLOCK, "alvo perto confirmado (dist %.2f) + bola subindo: toco".format(ConfirmacaoOponente.distancia(e)))
                opConfirmado -> Repertorio.defesa(e)
                // Rebote: bola subindo (arremesso no ar) sem oponente colado
                // = disputar o rebote embaixo do garrafao (relato Fixa: parado
                // embaixo do aro sem pegar). Botao Rebote = slot principal.
                e.bolaSubindo -> Decisao(Acao.REBOTE, "bola no ar: disputar rebote")
                else -> Decisao(Acao.DEFENDER_POSICAO, "ficar entre o homem e a cesta, nao pular cedo")
            }
        }
        if (e.comBola == false) {
            val bonus = if (e.placarDiferenca <= -3) " (perdendo 3+: Concentrado 3 mais rapido)" else ""
            val semBola = Repertorio.semBola()
            return Decisao(semBola, "sem bola: ${semBola.name.lowercase().replace('_',' ')}$bonus")
        }
        if (e.doisMarcando || (e.companheiroLivre == true && (e.defensorDistanciaM ?: 9f) < 2f))
            return Decisao(Acao.PASSAR_LIVRE, "defensor colado/dois em cima: bola no companheiro livre")
        if (e.defensorRecuou) {
            // James '16 pos-buff: meia distancia Ball-Dominant forte;
            // defensor recuou = Dominant Jumper / step-back do Forward Post.
            return Decisao(Acao.DOMINANT_JUMPER, "defensor recuou: Dominant Jumper (buff meia distancia)")
        }
        // Repertorio variado por contexto, sem repetir sempre o mesmo combo.
        val combo = Repertorio.comboAtaque(e)
        return Decisao(combo, "repertorio: ${combo.name.lowercase().replace('_', ' ')}")
    }
}

/**
 * Modo ASSISTIDO: quem move e o Fixa. O bot so dispara na janela que a
 * leitura enxerga: contexto ataque/defesa + habilidade pronta + sinais de
 * bola/anel. Fora da janela, AGUARDAR_LEITURA = nao toca em nada.
 */
object MotorAssistido {
    fun decidir(e: EstadoJogo): Decisao {
        // Sem contexto de partida, assistido tambem nao toca em nada
        // (menu nao e janela de combo).
        if (e.atacando == null) {
            return Decisao(Acao.AGUARDAR_LEITURA, "assistido: aguardando partida, nao toco em nada")
        }
        if (e.euX < 0f) return Decisao(Acao.AGUARDAR_LEITURA, "assistido: nao vi meu anel, zero acao")
        if (!e.atacando) {
            val opConfirmado = ConfirmacaoOponente.atualizar(e)
            return when {
                opConfirmado && (e.bolaSubindo || e.atacanteAnimandoArremesso) ->
                    Decisao(Acao.CHASEDOWN_BLOCK, "assistido: alvo perto confirmado (dist %.2f) + bola subindo, toco".format(ConfirmacaoOponente.distancia(e)))
                opConfirmado -> Repertorio.defesa(e)
                e.bolaSubindo -> Decisao(Acao.REBOTE, "assistido: bola no ar, rebote")
                else -> Decisao(Acao.AGUARDAR_LEITURA, "assistido: defendendo com voce, esperando janela")
            }
        }
        // Ataque: so com o LeBron ativo (rotulo Passada do Rei) pra nao
        // disparar combo no personagem errado.
        // Rotulo pode nao casar ao vivo; nao travar o assistido por isso.
        // Cooldown de combo no servico limita a frequencia.
        val combo = Repertorio.comboAssistido(e)
        return Decisao(combo,
            "assistido: janela de ataque, ${combo.name.lowercase().replace('_', ' ')}")
    }
}

/**
 * PORTAO DE ESTADO (cerebro minimo de tela): o bot SO clica/arrasta com
 * certeza de estar EM PARTIDA. Relato do Fixa: no menu/tela inicial ele
 * clicava loucamente em tudo, impedindo selecionar qualquer coisa - porque
 * leitura parcial agia mesmo assim. Isso acabou.
 *
 * Abrir: [QUADROS_PARA_ABRIR] quadros consecutivos com HUD confiante
 * (rotulo de habilidade E contexto ataque/defesa acima dos limiares do
 * teste offline: 0.32/0.35, com uma folga cruzada pra um rotulo forte
 * compensar o outro um pouco abaixo - menu nao tem nenhum dos dois).
 * Fechar: [QUADROS_PARA_FECHAR] quadros consecutivos sem HUD confiante
 * (saiu da partida, carregamento, menu). Nos quadros fracos de tolerancia
 * (roda de habilidades aberta) o movimento continua mas NENHUM clique novo
 * sai; ao fechar, zero clique e zero joystick.
 */
object PortaoPartida {
    const val QUADROS_PARA_ABRIR = 3
    const val QUADROS_PARA_FECHAR = 6

    var aberto = false
        private set
    private var bonsSeguidos = 0
    private var ruinsSeguidos = 0

    fun reiniciar() { aberto = false; bonsSeguidos = 0; ruinsSeguidos = 0 }

    /**
     * Prova de partida SEM depender do template de habilidade
     * (relatorio 23/12: hab 0,10-0,19 na partida real, portao abriu so
     * 16,7% e o automatico ficou parado). Evidencias independentes:
     * contexto ataque/defesa (2), meu anel (1), icone-bola (1),
     * habilidade (1). Menu nao tem nenhuma; partida tem >=2.
     */
    fun evidencias(e: EstadoJogo): Int {
        var n = 0
        if (e.scoreContexto >= 0.35f) n += 2 else if (e.scoreContexto >= 0.28f) n += 1
        if (e.euX >= 0f) n += 1
        if (e.iconeBolaX >= 0f) n += 1
        if (e.scoreHabilidade >= 0.32f) n += 1
        return n
    }
    fun hudConfiante(e: EstadoJogo): Boolean = evidencias(e) >= 2

    /**
     * Atualiza o portao com o quadro e diz se pode AGIR (clicar/arrastar).
     * Retorna tambem o estado pro overlay via [descricao].
     */
    fun atualizar(e: EstadoJogo): Boolean {
        if (hudConfiante(e)) {
            bonsSeguidos++; ruinsSeguidos = 0
            if (!aberto && bonsSeguidos >= QUADROS_PARA_ABRIR) aberto = true
        } else {
            ruinsSeguidos++; bonsSeguidos = 0
            if (aberto && ruinsSeguidos >= QUADROS_PARA_FECHAR) aberto = false
        }
        // Clique so com portao aberto E HUD confiante NESTE quadro.
        // Movimento: portao aberto tolera ate 2 quadros fracos (roda aberta).
        return aberto && evidencias(e) >= 1
    }

    /** Pode manter o joystick? So com portao aberto (partida confirmada). */
    fun podeMover(): Boolean = aberto

    fun descricao(e: EstadoJogo): String = when {
        aberto && hudConfiante(e) -> "EM PARTIDA (HUD confirmado)"
        aberto -> "partida? HUD sumiu $ruinsSeguidos/$QUADROS_PARA_FECHAR - sem cliques"
        bonsSeguidos > 0 -> "confirmando partida $bonsSeguidos/$QUADROS_PARA_ABRIR - sem cliques ainda"
        else -> "aguardando partida (menu detectado/sem HUD) - zero cliques"
    }
}
