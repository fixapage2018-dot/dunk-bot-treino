package br.fixa.dunkbot

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * MODELO EM MODO SOMBRA (v31): mesma CNN heatmap da v30 (ensemble
 * v1 c1=12 + v3 c1=8, entrada 384x180, heatmap 2 canais 128x60),
 * mas rodando no ONNX Runtime Android com pesos INT8 (QDQ, calibrado
 * so em quadros de treino) em vez do forward Kotlin puro da v30,
 * que mediu ~6,7s/inferencia no Redmi (0,1 fps - inviavel).
 * Continua SOMBRA: observa, mostra no overlay e registra no
 * relatorio/quadros; NAO dispara toque/toco/roubada/combo.
 *
 * Provedor de execucao, em ordem, com fallback se falhar:
 *  1) XNNPACK (CPU NEON/dotprod, kernels int8) - caminho principal;
 *  2) CPU do ORT (MLAS int8) se o XNNPACK nao criar/rodar a sessao;
 *  3) sombra desligada com erro visivel no overlay/relatorio
 *     (nunca derruba o bot nem volta pro Kotlin puro de 6,7s).
 * NNAPI ficou fora de proposito: driver MediaTek/Mali imprevisivel,
 * compilacao lenta na 1a vez, depreciado no Android 15 e risco de
 * crash nativo do driver - o XNNPACK int8 ja mira <100ms no G99.
 *
 * Pos-processamento = metodo novo (2026-12-31): candidatos uniao4
 * (picos cap4/canal, thr 0,5, NMS raio 15px, dedupe 9px) +
 * atribuicao GLOBAL exatamente <=3 opp / <=3 ali maximizando a soma
 * dos log-odds de classe (o jogo e 3x3). Igual ao avaliador
 * avaliar-metodo-novo.py / velocidade-v31.py.
 */
object ModeloSombra {
    const val LARGURA = 384
    const val ALTURA = 180
    private const val SAIDA_L = 128 // 384/3
    private const val SAIDA_A = 60  // 180/3
    private const val CELULA_PX = 3f
    private const val LIMIAR = 0.5f
    private const val CAP_CANDIDATOS = 4
    private const val NMS_CELULAS = 5 // raio 15px
    private const val DEDUPE_PX2 = 81f // 9px
    private const val THREADS = 4

    data class Deteccao(val classe: Int, val x: Float, val y: Float, val conf: Float) {
        val nome: String get() = if (classe == 0) "opp" else "ali"
    }

    data class Resultado(
        val deteccoes: List<Deteccao>,
        val ms: Float,
        val quandoMs: Long,
        // Arquivo do quadro exato de entrada no zip da sessao
        // (modelo-entrada-NNNN.jpg); null = teto de armazenamento.
        val entradaNome: String? = null
    ) {
        val oponentes: Int get() = deteccoes.count { it.classe == 0 }
        val aliados: Int get() = deteccoes.count { it.classe == 1 }
    }

    @Volatile private var sessao: OrtSession? = null
    @Volatile var descricao: String = "nao carregado"
        private set
    @Volatile var provedor: String = "-"
        private set
    @Volatile var erro: String? = null
        private set
    @Volatile var ultimo: Resultado? = null
        private set

    // Estatisticas da sessao (escritas so pela thread sombra).
    @Volatile var inferencias = 0L
        private set
    @Volatile var somaMs = 0.0
        private set
    @Volatile var piorMs = 0f
        private set
    @Volatile var quadros3mais3 = 0L
        private set
    private val contagemOpp = LongArray(4)
    private val contagemAli = LongArray(4)

    // Buffers reaproveitados (so a thread sombra usa).
    private val entradaBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(3 * ALTURA * LARGURA * 4).order(ByteOrder.nativeOrder())
    private val heat = FloatArray(2 * SAIDA_A * SAIDA_L)

    val pronto: Boolean get() = sessao != null

    fun reiniciarStats() {
        inferencias = 0; somaMs = 0.0; piorMs = 0f; quadros3mais3 = 0
        contagemOpp.fill(0); contagemAli.fill(0)
        ultimo = null
    }

    /**
     * Carrega o modelo ONNX int8 (bytes do asset .b64 ja decodificado).
     * Tenta XNNPACK e cai pro CPU do ORT se falhar; aquece com 3
     * inferencias zeradas pra pagar o custo de empacotar pesos fora da
     * partida. Falha total vira [erro] visivel, nunca crash.
     */
    fun carregar(entrada: InputStream): Boolean {
        val bytes = try {
            entrada.readBytes()
        } catch (e: Throwable) {
            erro = "leitura asset: ${e.javaClass.simpleName}: ${e.message}"
            return false
        }
        val tentativas = listOf<Pair<String, (OrtSession.SessionOptions) -> Unit>>(
            "XNNPACK int8" to { opts -> opts.addXnnpack(emptyMap()) },
            "CPU ORT int8 (fallback)" to { opts -> opts.addCPU(true) }
        )
        var ultimoErro: Throwable? = null
        for ((nome, configurar) in tentativas) {
            try {
                val env = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions()
                opts.setIntraOpNumThreads(THREADS)
                opts.setInterOpNumThreads(1)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                configurar(opts)
                val nova = env.createSession(bytes, opts)
                // Aquecimento + prova de que o provedor roda de verdade.
                val t0 = System.nanoTime()
                repeat(3) { rodar(nova, FloatArray(3 * ALTURA * LARGURA)) }
                val msAquecimento = (System.nanoTime() - t0) / 3_000_000f
                sessao?.close()
                sessao = nova
                provedor = nome
                descricao = "par v1+v3 int8 ONNX Runtime 1.22, $nome, " +
                    "$THREADS threads, aquecimento %.0fms".format(msAquecimento)
                erro = null
                return true
            } catch (e: Throwable) {
                ultimoErro = e
            }
        }
        sessao = null
        provedor = "-"
        erro = "${ultimoErro?.javaClass?.simpleName}: ${ultimoErro?.message}"
        return false
    }

    /** Roda a sessao e copia o heatmap (2x60x128) pra [heat]. */
    private fun rodar(s: OrtSession, rgb: FloatArray) {
        val env = OrtEnvironment.getEnvironment()
        entradaBuffer.clear()
        entradaBuffer.asFloatBuffer().put(rgb, 0, 3 * ALTURA * LARGURA)
        entradaBuffer.rewind()
        OnnxTensor.createTensor(
            env, entradaBuffer.asFloatBuffer(),
            longArrayOf(1, 3, ALTURA.toLong(), LARGURA.toLong())
        ).use { tensor ->
            s.run(mapOf("rgb" to tensor)).use { resultado ->
                val saida = resultado[0] as OnnxTensor
                saida.floatBuffer.get(heat)
            }
        }
    }

    /**
     * Inferencia de um quadro 384x180. [rgb] = CHW float 0..1.
     * Chamar SO da thread sombra (nunca do laco de leitura/acao).
     */
    fun inferir(rgb: FloatArray, entradaNome: String? = null): Resultado? {
        val s = sessao ?: return null
        if (rgb.size < 3 * ALTURA * LARGURA) return null
        val inicioNs = System.nanoTime()
        rodar(s, rgb)
        val dets = decodificar(heat)
        val ms = (System.nanoTime() - inicioNs) / 1_000_000f
        val resultado = Resultado(dets, ms, System.currentTimeMillis(), entradaNome)
        ultimo = resultado
        inferencias++
        somaMs += ms
        if (ms > piorMs) piorMs = ms
        if (resultado.oponentes == 3 && resultado.aliados == 3) quadros3mais3++
        contagemOpp[min(3, resultado.oponentes)]++
        contagemAli[min(3, resultado.aliados)]++
        return resultado
    }

    private class Candidato(val xPx: Float, val yPx: Float,
                            val heatOpp: Float, val heatAli: Float)

    /** Picos de um canal: thr/cap/NMS iguais ao peaks1() oficial. */
    private fun picosCanal(heat: FloatArray, canal: Int): List<Candidato> {
        val plano = SAIDA_L * SAIDA_A
        val m = FloatArray(plano)
        System.arraycopy(heat, canal * plano, m, 0, plano)
        val out = mutableListOf<Candidato>()
        while (out.size < CAP_CANDIDATOS) {
            var melhorIdx = 0; var melhorV = m[0]
            for (i in 1 until plano) if (m[i] > melhorV) { melhorV = m[i]; melhorIdx = i }
            if (melhorV < LIMIAR) break
            val yy = melhorIdx / SAIDA_L
            val xx = melhorIdx % SAIDA_L
            for (y in max(0, yy - NMS_CELULAS)..min(SAIDA_A - 1, yy + NMS_CELULAS)) {
                val base = y * SAIDA_L
                for (x in max(0, xx - NMS_CELULAS)..min(SAIDA_L - 1, xx + NMS_CELULAS)) {
                    m[base + x] = 0f
                }
            }
            out.add(Candidato(
                xx * CELULA_PX, yy * CELULA_PX,
                heat[yy * SAIDA_L + xx], heat[plano + yy * SAIDA_L + xx]
            ))
        }
        return out
    }

    private fun logit(p: Float): Double {
        val q = p.toDouble()
        return ln((q + 1e-4) / (1 - q + 1e-4))
    }

    /**
     * uniao4 + atribuicao global 3/3: escolhe ate 3 candidatos como
     * oponente e ate 3 (disjuntos) como aliado maximizando a soma dos
     * log-odds; candidato fora dos dois conjuntos e descartado (FP).
     */
    private fun decodificar(heat: FloatArray): List<Deteccao> {
        val candidatos = (picosCanal(heat, 0) + picosCanal(heat, 1))
            .sortedByDescending { max(it.heatOpp, it.heatAli) }
        val mantidos = mutableListOf<Candidato>()
        for (c in candidatos) {
            val duplicado = mantidos.any { o ->
                val dx = o.xPx - c.xPx; val dy = o.yPx - c.yPx
                dx * dx + dy * dy < DEDUPE_PX2
            }
            if (!duplicado) mantidos.add(c)
        }
        val n = mantidos.size
        if (n == 0) return emptyList()
        var melhorScore = Double.NEGATIVE_INFINITY
        var melhorOpp = 0; var melhorAli = 0 // mascaras de bits
        for (mascaraOpp in 0 until (1 shl n)) {
            if (Integer.bitCount(mascaraOpp) > 3) continue
            for (mascaraAli in 0 until (1 shl n)) {
                if (Integer.bitCount(mascaraAli) > 3) continue
                if (mascaraOpp and mascaraAli != 0) continue
                var score = 0.0
                for (i in 0 until n) {
                    if (mascaraOpp shr i and 1 == 1) score += logit(mantidos[i].heatOpp)
                    if (mascaraAli shr i and 1 == 1) score += logit(mantidos[i].heatAli)
                }
                if (score > melhorScore) {
                    melhorScore = score; melhorOpp = mascaraOpp; melhorAli = mascaraAli
                }
            }
        }
        val dets = mutableListOf<Deteccao>()
        for (i in 0 until n) {
            val classe = when {
                melhorOpp shr i and 1 == 1 -> 0
                melhorAli shr i and 1 == 1 -> 1
                else -> continue
            }
            val c = mantidos[i]
            dets.add(Deteccao(
                classe, c.xPx / LARGURA, c.yPx / ALTURA,
                if (classe == 0) c.heatOpp else c.heatAli
            ))
        }
        return dets
    }

    /** Linha curta pro overlay (sem poluir: 1 linha). */
    fun resumoOverlay(): String {
        erro?.let { return "Modelo(sombra): ERRO $it" }
        if (!pronto) return "Modelo(sombra): carregando..."
        val r = ultimo ?: return "Modelo(sombra): pronto ($provedor), aguardando partida"
        val fps = if (r.ms > 0f) 1000f / r.ms else 0f
        return "Modelo(sombra): ${r.oponentes} opp / ${r.aliados} ali" +
            " | %.0fms ~%.1ffps".format(r.ms, fps)
    }

    /** Resumo pro relatorio de sessao. */
    fun resumoRelatorio(): List<String> {
        val linhas = mutableListOf<String>()
        linhas.add("- Modelo sombra: $descricao")
        erro?.let { linhas.add("- Modelo sombra ERRO ao carregar: $it") }
        if (inferencias == 0L) {
            linhas.add("- Inferencias do modelo: 0 (portao nunca abriu ou modelo nao carregou)")
            return linhas
        }
        val mediaMs = somaMs / inferencias
        linhas.add("- Inferencias do modelo: $inferencias (so com portao aberto E evidencia forte de partida, quadro descartado se ocupado)")
        linhas.add("- Quadros de entrada das inferencias salvos: ${QuadrosSessao.totalEntradasModelo} " +
            "(modelo-entrada-NNNN.jpg 384x180 no zip, teto ${QuadrosSessao.MAX_ENTRADAS_MODELO}; " +
            "cada linha MODELO-SOMBRA cita o arquivo exato)")
        linhas.add("- Tempo do modelo: media %.0fms/quadro (~%.1f fps de inferencia), pior %.0fms"
            .format(mediaMs, if (mediaMs > 0) 1000.0 / mediaMs else 0.0, piorMs))
        linhas.add("- Quadros com 3 opp + 3 ali: $quadros3mais3 de $inferencias " +
            "(%.1f%%)".format(quadros3mais3 * 100.0 / inferencias))
        linhas.add("- Contagem oponente por quadro: 0=${contagemOpp[0]}, 1=${contagemOpp[1]}, " +
            "2=${contagemOpp[2]}, 3=${contagemOpp[3]}")
        linhas.add("- Contagem aliado por quadro: 0=${contagemAli[0]}, 1=${contagemAli[1]}, " +
            "2=${contagemAli[2]}, 3=${contagemAli[3]}")
        linhas.add("- Modelo NAO disparou acao nesta versao (sombra): so observou e registrou.")
        return linhas
    }

    /** Deteccoes formatadas p/ linha do relatorio/indice de quadros. */
    fun formatarDeteccoes(r: Resultado): String {
        fun lista(classe: Int) = r.deteccoes.filter { it.classe == classe }
            .joinToString(" ") { "(%.2f,%.2f,%.2f)".format(it.x, it.y, it.conf) }
            .ifEmpty { "-" }
        return "opp=[${lista(0)}] ali=[${lista(1)}]"
    }
}
