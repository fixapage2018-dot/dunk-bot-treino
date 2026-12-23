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
    val anelPerto: Boolean = false          // aneis dos jogadores proximos no centro da quadra
)

/** ASSISTIDO: Fixa move o boneco, bot so dispara habilidade/combo/toco/roubada.
 *  AUTOMATICO: bot move quase constante tipo player real + decisoes/combos. */
enum class ModoBot { ASSISTIDO, AUTOMATICO }

/** Limiares ajustaveis do timing (calibrar no treino contra bot). */
object Limiares {
    const val COOLDOWN_ROUBADA_MS = 2600L   // errar roubada deixa estatico: nunca spam
    const val COOLDOWN_TOCO_MS = 1800L
    const val COOLDOWN_COMBO_MS = 4200L
    const val COOLDOWN_PASSADA_MS = 3500L
}

enum class Acao {
    INFILTRAR_CARGA_ENTERRADA, PASSAR_LIVRE, PASSADA_DO_REI, FADEAWAY,
    CONCENTRADO_3, ESPACAR_SEM_BOLA, DEFENDER_POSICAO, NEGACAO_ABSOLUTA,
    ROUBADA, GIRO_TANQUE, AGUARDAR_LEITURA,
    // Repertorio de combos (pesquisa de partidas/guias): nao e 1 combo so.
    CARGA_GIRO_ENTERRADA, GIRAR_SALTAR_TRAS, COM_UMA_MAO, ENTERRADA_TANQUE,
    CORTAR_SEM_BOLA
}

data class Decisao(val acao: Acao, val motivo: String)

/** Regras do playbook do LeBron base (build fisica). Somente treino contra bot. */
object MotorDecisao {
    fun decidir(e: EstadoJogo): Decisao {
        // BUG CENTRAL corrigido: leitura parcial nao pode virar loop
        // esquerda-direita de espera. Sem contexto, segue o repertorio de
        // ataque (cooldown no servico evita spam) e o movimento varia.
        if (e.atacando == null) {
            val combo = Repertorio.comboAtaque(e)
            return Decisao(combo, "leitura parcial: repertorio mesmo assim, sem loop de espera")
        }
        if (!e.atacando) {
            return when {
                // Toco na janela: bola subindo = animacao comprometida.
                e.atacanteAnimandoArremesso || e.bolaSubindo ->
                    Decisao(Acao.NEGACAO_ABSOLUTA, "bola subindo: toco agora, pega de qualquer angulo")
                // Roubada so perto (bola exposta); cooldown no servico evita spam.
                e.anelPerto ->
                    Decisao(Acao.ROUBADA, "perto do atacante: tentar roubada sem sair da posicao")
                else -> Decisao(Acao.DEFENDER_POSICAO, "ficar entre o homem e a cesta, nao pular cedo")
            }
        }
        if (e.comBola == false) {
            val bonus = if (e.placarDiferenca <= -3) " (perdendo 3+: Concentrado 3 mais rapido)" else ""
            return Decisao(Acao.ESPACAR_SEM_BOLA, "abrir na linha de 3 p/ Concentrado 3 de recepcao$bonus")
        }
        if (e.doisMarcando || (e.companheiroLivre == true && (e.defensorDistanciaM ?: 9f) < 2f))
            return Decisao(Acao.PASSAR_LIVRE, "defensor colado/dois em cima: bola no companheiro livre")
        if (e.defensorRecuou) {
            return if ((e.moralPassada ?: 0) >= 1300)
                Decisao(Acao.PASSADA_DO_REI, "defensor fechou infiltracao e ha Moral: side-step + arremesso")
            else Decisao(Acao.FADEAWAY, "defensor recuou, sem Moral p/ Passada: Fadeaway Infiltrado")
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
        // Janela perfeita pode nunca aparecer na leitura real: relaxar com
        // cooldown (servico) em vez de nunca agir. Overlay diz o motivo.
        if (e.atacando == null) {
            val combo = Repertorio.comboAssistido(e)
            return Decisao(combo, "assistido: leitura parcial, disparo com cooldown")
        }
        if (!e.atacando) {
            return when {
                e.bolaSubindo || e.atacanteAnimandoArremesso ->
                    Decisao(Acao.NEGACAO_ABSOLUTA, "assistido: bola subindo, toco na janela")
                e.anelPerto ->
                    Decisao(Acao.ROUBADA, "assistido: perto, roubada na bola exposta")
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
