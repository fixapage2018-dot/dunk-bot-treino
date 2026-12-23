package br.fixa.dunkbot

/**
 * Coordenadas normalizadas (0..1000) dos slots do HUD, calibradas nos videos do Fixa
 * (2400x1080, Redmi Note 13 Pro 4G). Os rotulos mudam por contexto/personagem;
 * os slots numerados 1..5 ficam no arco direito.
 * Confirmados no mapa: Passada do Rei (876,372), Arremessar (872,855), joystick (216,733).
 * Demais slots estimados dos quadros de treino - conferir no primeiro teste ao vivo.
 */
object Botoes {
    data class Ponto(val x1000: Int, val y1000: Int) {
        fun px(largura: Int, altura: Int) = Pair(x1000 * largura / 1000f, y1000 * altura / 1000f)
    }
    val JOYSTICK = Ponto(215, 885) // centro medido nos prints 13-02/16-18 (antes 733: dedo acima da base)
    val HABILIDADE_PRINCIPAL = Ponto(876, 372) // Passada do Rei / 3 Pontos Nobre / Rebote Motivado
    val SLOT_4 = Ponto(885, 545)
    val SLOT_3 = Ponto(788, 670) // Defesa/Corta-luz medido
    val SLOT_1 = Ponto(876, 605) // Arrancada medida (antes 760: tocava no vazio)               // Arrancada fica acima deste slot
    val SLOT_2 = Ponto(765, 835)
    val PRINCIPAL_INFERIOR = Ponto(873, 852) // Arremessar/Negacao/Rebote medido (antes 900: abaixo do botao)   // Arremessar (ataque) / Negacao Absoluta (defesa)
    val SECUNDARIO_INFERIOR = Ponto(757, 888) // Pedir Passe/Roubada medido  // Pedir Passe/Passe (ataque) / Roubada (defesa)
    // Icon Pass (Fixa ja usa): botoes fixos calibrados no quadro dele
    // 4055-029 (1200x540): Pass 1 roxo (638,844), Pass 2 amarelo (743,845).
    val PASSE_1 = Ponto(638, 844)
    val PASSE_2 = Ponto(743, 845)

    /**
     * Movimento de joystick por acao (v3): direcao normalizada (dx, dy em -1..1,
     * dy negativo = empurrar pra cima da tela), mantida com o dedo segurado
     * sem soltar (continueStroke) e variacao humana no ToqueService.
     * Direcao simples e honesta: nos quadros de treino a cesta fica no topo da tela
     * (488,170) e o jogador abaixo dela, entao infiltrar = empurrar pra cima.
     * Nao e leitura perfeita de posicao: e o empurrao certo pro playbook, a calibrar
     * ao vivo (lado de ataque pode inverter a direcao em alguns modos).
     */
    data class Movimento(val dx: Float, val dy: Float)

    fun movimento(acao: Acao, defesaParaDireita: Boolean): Movimento? = when (acao) {
        // Carga do Tanque precisa de embalo: empurrao forte na direcao da cesta.
        Acao.INFILTRAR_CARGA_ENTERRADA -> Movimento(0f, -1f)
        // Passada do Rei e side-step: passo lateral enquanto toca a habilidade.
        Acao.PASSADA_DO_REI -> Movimento(0.9f, -0.2f)
        // Fadeaway: recuar criando espaco antes do arremesso.
        Acao.FADEAWAY -> Movimento(0f, 0.8f)
        // Passe: um passo curto pra frente pra nao passar parado/marcado.
        Acao.PASSAR_LIVRE -> Movimento(0f, -0.5f)
        // Sem bola: afastar pro perimetro, abrindo a linha de 3.
        Acao.ESPACAR_SEM_BOLA -> Movimento(-0.6f, 0.8f)
        // Defesa: deslize lateral curto, alternando o lado pra nao derivar pra fora.
        Acao.DEFENDER_POSICAO ->
            Movimento(if (defesaParaDireita) 0.7f else -0.7f, 0.1f)
        // Toco: passo curto em direcao a cesta antes de pular.
        Acao.NEGACAO_ABSOLUTA -> Movimento(0f, -0.6f)
        Acao.ROUBADA -> Movimento(0f, -0.4f)
        Acao.GIRO_TANQUE -> Movimento(0.6f, -0.6f)
        Acao.CARGA_GIRO_ENTERRADA -> Movimento(-0.55f, -0.85f)
        Acao.GIRAR_SALTAR_TRAS -> Movimento(0.5f, 0.75f)
        Acao.COM_UMA_MAO -> Movimento(0.35f, -0.95f)
        Acao.ENTERRADA_TANQUE -> Movimento(-0.3f, -0.95f)
        Acao.CORTAR_SEM_BOLA -> Movimento(-0.55f, -0.85f)
        Acao.PUMP_FAKE -> Movimento(0.25f, -0.3f)
        Acao.STEP_BACK -> Movimento(0.45f, 0.85f)
        Acao.PULL_UP -> Movimento(0.2f, -0.6f)
        Acao.SCREEN_SEM_BOLA -> Movimento(0.6f, -0.7f)
        Acao.REBOTE -> Movimento(-0.3f, -0.9f)
        Acao.CONTEST_DEFESA -> Movimento(0f, -0.7f)
        Acao.DASH_RECUPERACAO -> Movimento(0.85f, -0.5f)
        // Concentrado 3: micro-ajuste pra ficar aberto, nunca estatua.
        Acao.CONCENTRADO_3 -> Movimento(if (defesaParaDireita) 0.5f else -0.5f, 0.3f)
        // Esperando leitura: vai-e-volta curto. NUNCA parado - o jogo pune
        // inatividade/queda, atacando ou defendendo.
        Acao.AGUARDAR_LEITURA ->
            Movimento(if (defesaParaDireita) 0.6f else -0.6f, 0f)
    }

    /** Sequencia de toques (slot, esperaMsDepois) para executar cada acao. */
    fun sequencia(acao: Acao): List<Pair<Ponto, Long>> = when (acao) {
        // Combo principal do video oficial: Carga do Tanque -> entrar -> enterrar.
        // Slots exatos de Carga/Enterrada variam por contexto: ajustar apos calibracao ao vivo.
        // Pesquisa lote C: Carga de Tanque -> Com uma Mao (stun -> enterra).
        Acao.INFILTRAR_CARGA_ENTERRADA -> listOf(SLOT_3 to 450L, SLOT_1 to 300L, PRINCIPAL_INFERIOR to 600L)
        Acao.PASSAR_LIVRE -> listOf(PASSE_1 to 400L) // Icon Pass fixo, sem adivinhar quem e quem
        Acao.PASSADA_DO_REI -> listOf(HABILIDADE_PRINCIPAL to 700L)
        Acao.FADEAWAY -> listOf(SLOT_4 to 700L)
        Acao.CONCENTRADO_3 -> listOf(SLOT_2 to 700L)
        Acao.NEGACAO_ABSOLUTA -> listOf(PRINCIPAL_INFERIOR to 500L)
        Acao.ROUBADA -> listOf(SECUNDARIO_INFERIOR to 450L)
        // Carga de Giro / Giro de Tanque: slot estimado, calibrar ao vivo.
        Acao.GIRO_TANQUE -> listOf(SLOT_4 to 500L, PRINCIPAL_INFERIOR to 600L)
        // Combos do repertorio (slots estimados do arco direito, calibrar ao vivo):
        Acao.CARGA_GIRO_ENTERRADA ->
            listOf(SLOT_3 to 380L, SLOT_4 to 420L, PRINCIPAL_INFERIOR to 600L)
        Acao.GIRAR_SALTAR_TRAS -> listOf(SLOT_4 to 650L)
        Acao.COM_UMA_MAO -> listOf(SLOT_3 to 400L, SLOT_1 to 300L, PRINCIPAL_INFERIOR to 600L)
        // Giro de Tanque -> Enterrada de Tanque (faixa 3-5m do aro).
        Acao.ENTERRADA_TANQUE -> listOf(SLOT_4 to 450L, PRINCIPAL_INFERIOR to 650L)
        Acao.PUMP_FAKE -> listOf(PRINCIPAL_INFERIOR to 280L, SLOT_1 to 300L, PRINCIPAL_INFERIOR to 600L)
        Acao.STEP_BACK -> listOf(SLOT_4 to 350L, PRINCIPAL_INFERIOR to 650L)
        Acao.PULL_UP -> listOf(SLOT_1 to 250L, PRINCIPAL_INFERIOR to 650L)
        Acao.CONTEST_DEFESA -> listOf(PRINCIPAL_INFERIOR to 500L)
        Acao.DASH_RECUPERACAO -> listOf(SLOT_1 to 350L)
        Acao.REBOTE -> listOf(PRINCIPAL_INFERIOR to 500L)
        Acao.ESPACAR_SEM_BOLA, Acao.CORTAR_SEM_BOLA, Acao.SCREEN_SEM_BOLA,
        Acao.DEFENDER_POSICAO, Acao.AGUARDAR_LEITURA -> emptyList()
    }

    /** Variantes de combo tipo player real (tempos base; servico varia +-25%). */
    fun sequenciaCombo(acao: Acao, variante: Int): List<Pair<Ponto, Long>> = when (acao) {
        Acao.PASSAR_LIVRE -> sequenciaPasse(variante)
        Acao.INFILTRAR_CARGA_ENTERRADA -> when (variante % 3) {
            0 -> listOf(SLOT_3 to 450L, SLOT_1 to 300L, PRINCIPAL_INFERIOR to 600L) // Carga -> Com uma Mao
            1 -> listOf(SLOT_3 to 380L, SLOT_4 to 420L, PRINCIPAL_INFERIOR to 600L) // Carga de Giro -> Enterrada
            else -> listOf(SLOT_1 to 300L, SLOT_3 to 450L, PRINCIPAL_INFERIOR to 600L) // Arrancada -> Carga -> Enterrada
        }
        Acao.PASSADA_DO_REI -> if (variante % 2 == 0)
            listOf(HABILIDADE_PRINCIPAL to 700L)                            // Passada normal
        else listOf(SLOT_1 to 250L, HABILIDADE_PRINCIPAL to 650L)           // Passada rapida apos arrancada
        Acao.GIRO_TANQUE -> if (variante % 2 == 0)
            listOf(SLOT_4 to 500L, PRINCIPAL_INFERIOR to 600L)
        else listOf(SLOT_4 to 450L, SLOT_2 to 550L)
        Acao.FADEAWAY -> if (variante % 2 == 0)
            listOf(SLOT_4 to 700L)
        else listOf(SLOT_1 to 250L, SLOT_4 to 650L)
        else -> sequencia(acao)
    }

    /** Passe Icon Pass alternando companheiro fixo 1/2 por variante. */
    fun sequenciaPasse(variante: Int): List<Pair<Ponto, Long>> =
        listOf((if (variante % 2 == 0) PASSE_1 else PASSE_2) to 400L)
}
