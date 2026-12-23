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
)

enum class Acao {
    INFILTRAR_CARGA_ENTERRADA, PASSAR_LIVRE, PASSADA_DO_REI, FADEAWAY,
    CONCENTRADO_3, ESPACAR_SEM_BOLA, DEFENDER_POSICAO, NEGACAO_ABSOLUTA,
    AGUARDAR_LEITURA
}

data class Decisao(val acao: Acao, val motivo: String)

/** Regras do playbook do LeBron base (build fisica). Somente treino contra bot. */
object MotorDecisao {
    fun decidir(e: EstadoJogo): Decisao {
        if (e.atacando == null) return Decisao(Acao.AGUARDAR_LEITURA, "sem leitura de ataque/defesa")
        if (!e.atacando) {
            return if (e.atacanteAnimandoArremesso)
                Decisao(Acao.NEGACAO_ABSOLUTA, "atacante animando: toco pega de qualquer angulo")
            else Decisao(Acao.DEFENDER_POSICAO, "ficar entre o homem e a cesta, nao pular cedo")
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
