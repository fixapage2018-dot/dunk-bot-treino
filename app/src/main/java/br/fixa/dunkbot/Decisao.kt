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
    ROUBADA, GIRO_TANQUE, AGUARDAR_LEITURA
}

data class Decisao(val acao: Acao, val motivo: String)

/** Regras do playbook do LeBron base (build fisica). Somente treino contra bot. */
object MotorDecisao {
    fun decidir(e: EstadoJogo): Decisao {
        if (e.atacando == null) return Decisao(Acao.AGUARDAR_LEITURA, "sem leitura de ataque/defesa")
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
        val d = e.defensorDistanciaM
        if (d == null || d >= 2f)
            return Decisao(Acao.INFILTRAR_CARGA_ENTERRADA, "angulo livre: Carga do Tanque empurra e enterra")
        return Decisao(Acao.PASSAR_LIVRE, "defensor a menos de 2m sem angulo: nao forcar")
    }
}

/**
 * Modo ASSISTIDO: quem move e o Fixa. O bot so dispara na janela que a
 * leitura enxerga: contexto ataque/defesa + habilidade pronta + sinais de
 * bola/anel. Fora da janela, AGUARDAR_LEITURA = nao toca em nada.
 */
object MotorAssistido {
    fun decidir(e: EstadoJogo): Decisao {
        if (e.atacando == null) return Decisao(Acao.AGUARDAR_LEITURA, "assistido: sem leitura, nao disparo")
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
        if (e.habilidadePrincipal != "Passada do Rei")
            return Decisao(Acao.AGUARDAR_LEITURA, "assistido: LeBron nao e o ativo, nao disparo")
        if ((e.moralPassada ?: 0) >= 1300 || e.habilidadePronta)
            return Decisao(Acao.PASSADA_DO_REI, "assistido: Passada pronta, side-step + arremesso")
        if (e.anelPerto)
            return Decisao(Acao.GIRO_TANQUE, "assistido: defensor colado, giro de tanque")
        return Decisao(Acao.INFILTRAR_CARGA_ENTERRADA,
            "assistido: janela de ataque, combo Carga de Tanque -> Enterrada")
    }
}
