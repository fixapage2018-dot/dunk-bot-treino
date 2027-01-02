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
    val companheiroComBola: Boolean = false, // icone visto longe de mim
    // Sinais de HUD pro portao (replay sessao 31/12, 65 quadros):
    // placarBranco = fracao de branco no canto sup. esquerdo (placar);
    // em partida fica em faixa estreita (digitos), fora e ~0 ou tela
    // branca/cartas (>=0,42). direitaBranco = fracao de branco na faixa
    // dos botoes a direita; menu/cartas e claro, partida nao.
    val placarBranco: Float = 0f,
    val direitaBranco: Float = 0f,
    // Percepcao do MODELO (par int8 + decode C, integrado 2027-01-01):
    // oponente mais perto de mim e aliado mais perto (excluindo eu),
    // so preenchidos com deteccao FRESCA (idade <=800ms) e portao
    // forte neste quadro; senao modeloFresco=false e coordenadas -1.
    // conf = heat da classe; acionavel ja exige conf>=0,5 + margem.
    val modeloFresco: Boolean = false,
    val modeloIdadeMs: Long = -1,
    val modeloQuandoMs: Long = 0, // captura da inferencia (dedupe confirmacao)
    val modeloOppX: Float = -1f, val modeloOppY: Float = -1f,
    val modeloOppConf: Float = 0f, val modeloOppAcionavel: Boolean = false,
    val modeloAliX: Float = -1f, val modeloAliY: Float = -1f,
    val modeloAliConf: Float = 0f, val modeloAliAcionavel: Boolean = false,
    val modeloOppDist: Float = -1f, // distancia eu->opp modelo (-1 sem medida)
    val modeloAliDist: Float = -1f
) {
    /** O que o bot enxerga, pro overlay: eu/oponente/bola ou nao viu. */
    fun resumoEntidades(): String {
        fun pos(x: Float, y: Float) =
            if (x < 0f) "nao vi" else "(%.2f,%.2f)".format(x, y)
        return "vejo eu ${pos(euX, euY)}${if (euX >= 0f && !euNesteQuadro) "~rastreado" else ""}" +
            " oponente ${pos(oponenteX, oponenteY)}${if (oponenteX >= 0f && !oponenteNesteQuadro) "~rastreado" else ""}" +
            (if (oponentePerto) " PERTO" else "") +
            " icone-bola ${pos(iconeBolaX, iconeBolaY)}" +
            (if (euComBola) " EU COM BOLA" else if (companheiroComBola) " companheiro com bola" else "") +
            if (modeloFresco) " modelo opp ${pos(modeloOppX, modeloOppY)}" +
                " conf %.2f dist %.2f".format(modeloOppConf, modeloOppDist) +
                " ali ${pos(modeloAliX, modeloAliY)} conf %.2f".format(modeloAliConf)
            else " modelo sem leitura fresca"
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

/**
 * Confirmacao do oponente pelo MODELO: 2 inferencias SEGUIDAS (quadros
 * de captura distintos) com oponente acionavel perto de mim
 * (dist<=0,15) e sem salto de posicao. Uma inferencia so, conf fraca
 * ou quadro velho = incerteza = nao age (toco/roubada proibidos).
 * O circulo de marcacao continua valendo em paralelo (ConfirmacaoOponente).
 */
object ConfirmacaoModelo {
    const val INFERENCIAS = 2
    const val DIST_MAX = 0.15f
    private const val SALTO_MAX = 0.12f
    private var seguidas = 0
    private var ultimoQuandoMs = 0L
    private var ultimoX = -1f
    private var ultimoY = -1f
    private var confirmado = false

    fun atualizar(e: EstadoJogo): Boolean {
        if (!e.modeloFresco) { confirmado = false; return false }
        if (e.modeloQuandoMs == ultimoQuandoMs) return confirmado // mesma inferencia
        ultimoQuandoMs = e.modeloQuandoMs
        val perto = e.modeloOppAcionavel && e.modeloOppDist in 0f..DIST_MAX
        if (!perto) {
            seguidas = 0; ultimoX = -1f; ultimoY = -1f; confirmado = false
            return false
        }
        val saltou = ultimoX >= 0f &&
            kotlin.math.hypot(e.modeloOppX - ultimoX, e.modeloOppY - ultimoY) > SALTO_MAX
        seguidas = if (saltou) 1 else seguidas + 1
        ultimoX = e.modeloOppX; ultimoY = e.modeloOppY
        confirmado = seguidas >= INFERENCIAS
        return confirmado
    }
    fun reiniciar() {
        seguidas = 0; ultimoQuandoMs = 0L; ultimoX = -1f; ultimoY = -1f
        confirmado = false
    }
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
            val opCirculo = ConfirmacaoOponente.atualizar(e)
            val opModelo = ConfirmacaoModelo.atualizar(e)
            val opConfirmado = opCirculo || opModelo
            val fonte = if (opCirculo) "circulo" else "modelo"
            val distAlvo = if (opCirculo) ConfirmacaoOponente.distancia(e) else e.modeloOppDist
            return when {
                // Toco SO com oponente perto confirmado (circulo OU
                // modelo 2 inferencias) + bola subindo. Sem isso: nunca.
                opConfirmado && (e.atacanteAnimandoArremesso || e.bolaSubindo) ->
                    Decisao(Acao.CHASEDOWN_BLOCK, "alvo $fonte perto confirmado (dist %.2f) + bola subindo: toco".format(distAlvo))
                opConfirmado -> Repertorio.defesa(e)
                // Rebote: bola subindo (arremesso no ar) sem oponente colado
                // = disputar o rebote embaixo do garrafao (relato Fixa: parado
                // embaixo do aro sem pegar). Botao Rebote = slot principal.
                e.bolaSubindo -> Decisao(Acao.REBOTE, "bola no ar: disputar rebote")
                else -> Decisao(Acao.DEFENDER_POSICAO, "ficar entre o homem e a cesta, nao pular cedo")
            }
        }
        if (e.comBola == false) {
            if (!e.modeloFresco && !e.bolaSubindo)
                return Decisao(Acao.AGUARDAR_LEITURA, "sem bola e sem modelo fresco: incerteza, nao ajo")
            val bonus = if (e.placarDiferenca <= -3) " (perdendo 3+: Concentrado 3 mais rapido)" else ""
            val semBola = Repertorio.semBola()
            return Decisao(semBola, "sem bola: ${semBola.name.lowercase().replace('_',' ')}$bonus")
        }
        if (e.doisMarcando || (e.companheiroLivre == true && (e.defensorDistanciaM ?: 9f) < 2f))
            return Decisao(Acao.PASSAR_LIVRE, "defensor colado/dois em cima: bola no companheiro livre")
        // Modelo: defensor colado (acionavel, dist<=0,10) e aliado
        // percebido longe dele = passe; defensor longe = arremesso.
        if (e.modeloFresco && e.modeloOppAcionavel && e.modeloOppDist in 0f..0.10f &&
            e.modeloAliAcionavel && e.modeloAliDist > 0.18f)
            return Decisao(Acao.PASSAR_LIVRE,
                "modelo: defensor colado dist %.2f, aliado livre: passe".format(e.modeloOppDist))
        if (e.defensorRecuou || (e.modeloFresco && e.modeloOppAcionavel &&
                e.modeloOppDist > 0.20f)) {
            // James '16 pos-buff: meia distancia Ball-Dominant forte;
            // defensor recuou = Dominant Jumper / step-back do Forward Post.
            return Decisao(Acao.DOMINANT_JUMPER, "defensor recuou: Dominant Jumper (buff meia distancia)")
        }
        // Incerteza = nao age: combo so com modelo fresco, anel perto
        // percebido ou eu com bola percebido. Sem nada: aguarda.
        if (!e.modeloFresco && !e.anelPerto && !e.euComBola)
            return Decisao(Acao.AGUARDAR_LEITURA, "ataque sem percepcao fresca: nao disparo combo")
        // Repertorio variado por contexto, sem repetir sempre o mesmo combo.
        val combo = Repertorio.comboAtaque(e)
        val ctxModelo = if (e.modeloFresco)
            " (modelo opp dist %.2f conf %.2f)".format(e.modeloOppDist, e.modeloOppConf) else ""
        return Decisao(combo, "repertorio: ${combo.name.lowercase().replace('_', ' ')}$ctxModelo")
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
            val opCirculo = ConfirmacaoOponente.atualizar(e)
            val opModelo = ConfirmacaoModelo.atualizar(e)
            val opConfirmado = opCirculo || opModelo
            val fonte = if (opCirculo) "circulo" else "modelo"
            val distAlvo = if (opCirculo) ConfirmacaoOponente.distancia(e) else e.modeloOppDist
            return when {
                opConfirmado && (e.bolaSubindo || e.atacanteAnimandoArremesso) ->
                    Decisao(Acao.CHASEDOWN_BLOCK, "assistido: alvo $fonte perto confirmado (dist %.2f) + bola subindo, toco (toque unico)".format(distAlvo))
                opConfirmado -> Repertorio.defesa(e)
                e.bolaSubindo -> Decisao(Acao.REBOTE, "assistido: bola no ar, rebote (toque unico)")
                else -> Decisao(Acao.AGUARDAR_LEITURA, "assistido: defendendo com voce, esperando janela")
            }
        }
        // Ataque assistido: SO toque unico (combo com direcao de
        // joystick nao cabe sem brigar com o movimento do Fixa) e so
        // com percepcao: modelo fresco ou eu com bola/anel perto.
        // Incerteza = nao toca em nada.
        if (!e.modeloFresco && !e.euComBola && !e.anelPerto)
            return Decisao(Acao.AGUARDAR_LEITURA, "assistido: sem percepcao fresca, nao toco")
        if (e.modeloFresco && e.modeloOppAcionavel && e.modeloOppDist in 0f..0.10f &&
            e.modeloAliAcionavel && e.modeloAliDist > 0.18f)
            return Decisao(Acao.PASSAR_LIVRE,
                "assistido: modelo defensor colado dist %.2f, aliado livre: passe (toque unico)"
                    .format(e.modeloOppDist))
        val combo = Repertorio.comboAssistido(e)
        return Decisao(combo,
            "assistido: janela de ataque, ${combo.name.lowercase().replace('_', ' ')} (toque unico)")
    }
}

/**
 * PORTAO DE ESTADO (cerebro minimo de tela): o bot SO clica/arrasta/
 * infere com certeza de estar EM PARTIDA. Sessao v30 (31/12): o portao
 * antigo abria no menu (contexto >=0,35 valia 2 e sozinho abria; o
 * template de contexto dispara em tela clara de menu/cartas - mediana
 * 0,42 FORA de partida no replay) e gerou 7 acoes/9 toques pre-partida
 * + 14 inferencias em menu. Replay offline nos 65 quadros salvos
 * (analise/sessao-20261231-1224/replay-portao-v31.py): evidencia
 * antiga >=2 em 22/23 quadros fora; evidencia FORTE nova 0/23 fora e
 * 41/42 em partida; simulacao na sequencia: antigo podia agir 22/23
 * fora, novo 0/23 fora e 39/42 dentro (perde a confirmacao inicial e
 * 1 quadro so-medio).
 *
 * Pontos de evidencia de HUD de partida (independentes, somados):
 * placar na faixa (+3; tela branca/cartas -3), direita clara de
 * menu/cartas (-3), habilidade, contexto (fraco: so +1), meu anel
 * VISTO neste quadro, circulo de marcacao visto, icone-bola.
 * FORTE >= 5, MEDIA >= 3 (intro na quadra sem HUD deu 4: media, nao
 * forte - nao clica nem infere).
 *
 * Abrir: [QUADROS_PARA_ABRIR] quadros seguidos FORTE (sustentado,
 * ~0,4s a 24fps). Fechar: [QUADROS_PARA_FECHAR] seguidos sem MEDIA.
 * Clique e modelo: portao aberto E forte NESTE quadro. Joystick:
 * aberto E media neste quadro. Fora disso: zero clique, zero
 * joystick, zero inferencia - menu/loading/cartas/intro nao agem
 * nem contaminam a estatistica do modelo.
 */
object PortaoPartida {
    const val QUADROS_PARA_ABRIR = 10
    const val QUADROS_PARA_FECHAR = 12
    const val PONTOS_FORTE = 5
    const val PONTOS_MEDIA = 3

    var aberto = false
        private set
    private var fortesSeguidos = 0
    private var fracosSeguidos = 0

    fun reiniciar() { aberto = false; fortesSeguidos = 0; fracosSeguidos = 0 }

    /** Pontos de evidencia de partida neste quadro (ver replay 31/12). */
    fun pontos(e: EstadoJogo): Int {
        var p = 0
        // Placar: digitos brancos em faixa estreita. Fora de partida o
        // canto e escuro/colorido (~0) ou tela branca/cartas (>=0,42).
        if (e.placarBranco in 0.09f..0.38f) p += 3
        if (e.placarBranco > 0.45f) p -= 3
        // Faixa dos botoes clara = menu/cartas (em partida <=0,15).
        if (e.direitaBranco > 0.30f) p -= 3
        p += when {
            e.scoreHabilidade >= 0.32f -> 3
            e.scoreHabilidade >= 0.25f -> 2
            else -> 0
        }
        // Contexto sozinho NAO prova nada (dispara em menu): vale 1.
        if (e.scoreContexto >= 0.35f) p += 1
        // Anel/marcacao VISTOS neste quadro (rastreado nao conta: no
        // menu o anel falso do personagem segurava o portao aberto).
        if (e.euNesteQuadro) p += 1
        if (e.oponenteNesteQuadro) p += 2
        if (e.iconeBolaX >= 0f) p += 1
        return p
    }
    fun forte(e: EstadoJogo): Boolean = pontos(e) >= PONTOS_FORTE
    fun media(e: EstadoJogo): Boolean = pontos(e) >= PONTOS_MEDIA

    /**
     * Atualiza o portao com o quadro e diz se pode CLICAR (e inferir/
     * salvar quadro): aberto E evidencia forte neste quadro.
     */
    fun atualizar(e: EstadoJogo): Boolean {
        val p = pontos(e)
        if (p >= PONTOS_FORTE) fortesSeguidos++ else fortesSeguidos = 0
        if (p >= PONTOS_MEDIA) fracosSeguidos = 0 else fracosSeguidos++
        if (!aberto && fortesSeguidos >= QUADROS_PARA_ABRIR) aberto = true
        if (aberto && fracosSeguidos >= QUADROS_PARA_FECHAR) aberto = false
        return aberto && p >= PONTOS_FORTE
    }

    /** Pode manter o joystick? Aberto E evidencia media neste quadro. */
    fun podeMover(e: EstadoJogo): Boolean = aberto && media(e)

    fun descricao(e: EstadoJogo): String {
        val p = pontos(e)
        return when {
            aberto && p >= PONTOS_FORTE -> "EM PARTIDA (HUD forte, $p pts)"
            aberto && p >= PONTOS_MEDIA ->
                "partida? HUD medio ($p pts) - so joystick, sem clique/modelo"
            aberto -> "partida? HUD sumiu $fracosSeguidos/$QUADROS_PARA_FECHAR ($p pts) - sem cliques"
            fortesSeguidos > 0 ->
                "confirmando partida $fortesSeguidos/$QUADROS_PARA_ABRIR ($p pts) - sem cliques ainda"
            else -> "aguardando partida (menu/sem HUD forte, $p pts) - zero cliques"
        }
    }
}
