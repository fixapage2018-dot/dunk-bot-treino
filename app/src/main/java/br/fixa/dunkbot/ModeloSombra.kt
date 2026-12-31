package br.fixa.dunkbot

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * MODELO EM MODO SOMBRA (v30, aprovado pelo Fixa em 2026-12-31):
 * a CNN heatmap (ensemble reduzido, sem TTA) roda em thread separada,
 * OBSERVA, mostra no overlay e registra no relatorio/quadros.
 * Ela NAO dispara toque, toco, roubada nem combo: a acao continua
 * governada so pelas percepcoes ja provadas (anel/circulo/corpo
 * escuro + portao de partida). O teste desta versao mede no Redmi:
 * ms/quadro do modelo e se as deteccoes na tela dele ajudam.
 *
 * Forward em Kotlin puro (zero dependencia nova): mesma arquitetura
 * de comum_cnn.Net (U-Net mini, entrada 384x180 RGB/255, saida
 * heatmap 2 canais 128x60 oponente/aliado, stride 3), BatchNorm
 * dobrado no conv na exportacao (exportar-modelo-sombra.py).
 * Pesos no asset modelo-sombra.bin (formato DKS1).
 * Pos-processamento igual ao avaliador oficial: thr 0,5, cap 3/classe,
 * NMS raio 5 celulas, cross-classe 8px (classe unica), sem zona HUD.
 *
 * Custo (MAC/quadro, sem TTA): rede c1=12 = 958M, c1=8 = 431M.
 * Ensemble completo de 4 com TTA seria 5,56 GMAC - pesado demais pra
 * Kotlin puro no celular; a reducao escolhida esta na descricao do
 * asset e no relatorio de sessao.
 */
object ModeloSombra {
    const val LARGURA = 384
    const val ALTURA = 180
    private const val SAIDA_L = 128 // 384/3
    private const val SAIDA_A = 60  // 180/3
    private const val LIMIAR = 0.5f
    private const val TETO_CLASSE = 3
    private const val NMS_CELULAS = 5
    private const val CROSS_PX = 8f

    data class Deteccao(val classe: Int, val x: Float, val y: Float, val conf: Float) {
        val nome: String get() = if (classe == 0) "opp" else "ali"
    }

    data class Resultado(
        val deteccoes: List<Deteccao>,
        val ms: Float,
        val quandoMs: Long
    ) {
        val oponentes: Int get() = deteccoes.count { it.classe == 0 }
        val aliados: Int get() = deteccoes.count { it.classe == 1 }
    }

    private class Camada(val inC: Int, val outC: Int, val k: Int,
                         val pesos: FloatArray, val bias: FloatArray)
    private class Rede(val c1: Int, val camadas: List<Camada>)
    private class Tensor(val c: Int, val h: Int, val w: Int, val dados: FloatArray)

    @Volatile private var redes: List<Rede> = emptyList()
    @Volatile var descricao: String = "nao carregado"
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

    // Um trabalhador auxiliar: cada conv e dividido em 2 metades de
    // canais de saida (quem chama faz uma, o auxiliar faz a outra).
    // Deterministico: cada canal de saida e calculado por uma thread so.
    private val auxiliar = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dunkbot-modelo-aux").apply {
            priority = Thread.NORM_PRIORITY - 1
            isDaemon = true
        }
    }

    val pronto: Boolean get() = redes.isNotEmpty()

    fun reiniciarStats() {
        inferencias = 0; somaMs = 0.0; piorMs = 0f; quadros3mais3 = 0
        contagemOpp.fill(0); contagemAli.fill(0)
        ultimo = null
    }

    /** Carrega o asset DKS1. Falha vira [erro] visivel, nunca crash. */
    fun carregar(entrada: InputStream): Boolean {
        return try {
            val bytes = entrada.readBytes()
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4); buf.get(magic)
            require(String(magic, Charsets.US_ASCII) == "DKS1") { "magic invalido" }
            val descLen = buf.int
            val desc = ByteArray(descLen); buf.get(desc)
            val numRedes = buf.int
            require(numRedes in 1..8) { "numRedes=$numRedes" }
            val lista = mutableListOf<Rede>()
            repeat(numRedes) {
                val c1 = buf.int
                val numCamadas = buf.int
                require(numCamadas == 13) { "numCamadas=$numCamadas" }
                val camadas = mutableListOf<Camada>()
                repeat(numCamadas) {
                    val inC = buf.int; val outC = buf.int; val k = buf.int
                    val pesos = FloatArray(outC * inC * k * k)
                    buf.asFloatBuffer().get(pesos)
                    buf.position(buf.position() + pesos.size * 4)
                    val bias = FloatArray(outC)
                    buf.asFloatBuffer().get(bias)
                    buf.position(buf.position() + bias.size * 4)
                    camadas.add(Camada(inC, outC, k, pesos, bias))
                }
                lista.add(Rede(c1, camadas))
            }
            redes = lista
            descricao = String(desc, Charsets.UTF_8)
            erro = null
            true
        } catch (e: Throwable) {
            erro = "${e.javaClass.simpleName}: ${e.message}"
            redes = emptyList()
            false
        }
    }

    /**
     * Inferencia de um quadro 384x180. [rgb] = CHW float 0..1
     * (3*180*384), igual ao treino (RGB/255). Devolve null sem modelo.
     * Chamar SO da thread sombra (nunca do laco de leitura/acao).
     */
    fun inferir(rgb: FloatArray): Resultado? {
        val lista = redes
        if (lista.isEmpty() || rgb.size < 3 * ALTURA * LARGURA) return null
        val inicioNs = System.nanoTime()
        val entrada = Tensor(3, ALTURA, LARGURA, rgb)
        var soma: FloatArray? = null
        for (rede in lista) {
            val z = forward(rede, entrada)
            val s = soma
            if (s == null) soma = z else {
                for (i in s.indices) s[i] += z[i]
            }
        }
        val heat = soma ?: return null
        if (lista.size > 1) {
            val inv = 1f / lista.size
            for (i in heat.indices) heat[i] *= inv
        }
        val dets = picos(heat)
        val ms = (System.nanoTime() - inicioNs) / 1_000_000f
        val resultado = Resultado(dets, ms, System.currentTimeMillis())
        ultimo = resultado
        inferencias++
        somaMs += ms
        if (ms > piorMs) piorMs = ms
        if (resultado.oponentes == 3 && resultado.aliados == 3) quadros3mais3++
        contagemOpp[min(3, resultado.oponentes)]++
        contagemAli[min(3, resultado.aliados)]++
        return resultado
    }

    /** Heatmap cru (2*60*128) da media das redes - p/ paridade offline. */
    fun heatmap(rgb: FloatArray): FloatArray? {
        val lista = redes
        if (lista.isEmpty()) return null
        val entrada = Tensor(3, ALTURA, LARGURA, rgb)
        var soma: FloatArray? = null
        for (rede in lista) {
            val z = forward(rede, entrada)
            val s = soma
            if (s == null) soma = z else for (i in s.indices) s[i] += z[i]
        }
        val heat = soma ?: return null
        if (lista.size > 1) {
            val inv = 1f / lista.size
            for (i in heat.indices) heat[i] *= inv
        }
        return heat
    }

    private fun forward(rede: Rede, entrada: Tensor): FloatArray {
        val c = rede.camadas
        // Blocos na ordem exportada: e1,e2,e3,mid,d2,d1 (2 convs cada) + out.
        val e1 = bloco(entrada, c[0], c[1])                 // 384x180
        val e2 = bloco(pool2(e1), c[2], c[3])               // 192x90
        val e3 = bloco(pool2(e2), c[4], c[5])               // 96x45
        val mid = bloco(e3, c[6], c[7])                     // 96x45
        val d2 = bloco(concat(bilinear(mid, e2.h, e2.w), e2), c[8], c[9])
        val d1 = bloco(
            concat(bilinear(d2, SAIDA_A, SAIDA_L), bilinear(e1, SAIDA_A, SAIDA_L)),
            c[10], c[11]
        )                                                   // 128x60
        val saida = conv(d1, c[12], relu = false)
        val dados = saida.dados
        for (i in dados.indices) dados[i] = 1f / (1f + exp(-dados[i]))
        return dados
    }

    private fun bloco(x: Tensor, c1: Camada, c2: Camada): Tensor =
        conv(conv(x, c1, relu = true), c2, relu = true)

    private fun conv(x: Tensor, camada: Camada, relu: Boolean): Tensor {
        val out = FloatArray(camada.outC * x.h * x.w)
        val hw = x.h * x.w
        for (oc in 0 until camada.outC) {
            val b = camada.bias[oc]
            val base = oc * hw
            for (i in 0 until hw) out[base + i] = b
        }
        if (camada.outC >= 4 && hw >= 4096) {
            val meio = camada.outC / 2
            val futuro = auxiliar.submit {
                convCanais(x, camada, out, meio, camada.outC)
            }
            convCanais(x, camada, out, 0, meio)
            futuro.get()
        } else {
            convCanais(x, camada, out, 0, camada.outC)
        }
        if (relu) {
            for (i in out.indices) if (out[i] < 0f) out[i] = 0f
        }
        return Tensor(camada.outC, x.h, x.w, out)
    }

    /**
     * Conv 3x3 pad1 (ou 1x1) como 9 axpy deslocados por (ic,ky,kx):
     * o laco interno varre a linha de saida contigua, sem alocacao.
     */
    private fun convCanais(x: Tensor, camada: Camada, out: FloatArray,
                           ocInicio: Int, ocFim: Int) {
        val h = x.h; val w = x.w; val hw = h * w
        val entrada = x.dados; val pesos = camada.pesos
        val k = camada.k; val pad = k / 2
        var oc = ocInicio
        while (oc < ocFim) {
            val outBase = oc * hw
            var ic = 0
            while (ic < camada.inC) {
                val inBase = ic * hw
                val pesoBase = (oc * camada.inC + ic) * k * k
                var ky = 0
                while (ky < k) {
                    val dy = ky - pad
                    val yInicio = max(0, -dy)
                    val yFim = min(h, h - dy)
                    var kx = 0
                    while (kx < k) {
                        val peso = pesos[pesoBase + ky * k + kx]
                        if (peso != 0f) {
                            val dx = kx - pad
                            val xInicio = max(0, -dx)
                            val xFim = min(w, w - dx)
                            var y = yInicio
                            while (y < yFim) {
                                var idxOut = outBase + y * w + xInicio
                                var idxIn = inBase + (y + dy) * w + xInicio + dx
                                val idxFim = outBase + y * w + xFim
                                while (idxOut < idxFim) {
                                    out[idxOut] += peso * entrada[idxIn]
                                    idxOut++; idxIn++
                                }
                                y++
                            }
                        }
                        kx++
                    }
                    ky++
                }
                ic++
            }
            oc++
        }
    }

    private fun pool2(x: Tensor): Tensor {
        val oh = x.h / 2; val ow = x.w / 2
        val out = FloatArray(x.c * oh * ow)
        for (c in 0 until x.c) {
            val inBase = c * x.h * x.w
            val outBase = c * oh * ow
            for (y in 0 until oh) {
                val linha0 = inBase + (2 * y) * x.w
                val linha1 = linha0 + x.w
                var idxOut = outBase + y * ow
                var xx = 0
                while (xx < ow) {
                    val i0 = linha0 + 2 * xx
                    val i1 = linha1 + 2 * xx
                    out[idxOut++] = max(
                        max(x.dados[i0], x.dados[i0 + 1]),
                        max(x.dados[i1], x.dados[i1 + 1])
                    )
                    xx++
                }
            }
        }
        return Tensor(x.c, oh, ow, out)
    }

    /** Bilinear align_corners=false, igual ao F.interpolate do treino. */
    private fun bilinear(x: Tensor, oh: Int, ow: Int): Tensor {
        if (x.h == oh && x.w == ow) return x
        val out = FloatArray(x.c * oh * ow)
        val escalaY = x.h.toFloat() / oh
        val escalaX = x.w.toFloat() / ow
        // Indices e pesos por eixo (pequenos, 1x por chamada).
        val y0 = IntArray(oh); val y1 = IntArray(oh); val fy = FloatArray(oh)
        for (y in 0 until oh) {
            var src = (y + 0.5f) * escalaY - 0.5f
            if (src < 0f) src = 0f
            val i0 = src.toInt().coerceAtMost(x.h - 1)
            y0[y] = i0; y1[y] = min(i0 + 1, x.h - 1); fy[y] = src - i0
        }
        val x0 = IntArray(ow); val x1 = IntArray(ow); val fx = FloatArray(ow)
        for (xx in 0 until ow) {
            var src = (xx + 0.5f) * escalaX - 0.5f
            if (src < 0f) src = 0f
            val i0 = src.toInt().coerceAtMost(x.w - 1)
            x0[xx] = i0; x1[xx] = min(i0 + 1, x.w - 1); fx[xx] = src - i0
        }
        for (c in 0 until x.c) {
            val inBase = c * x.h * x.w
            val outBase = c * oh * ow
            for (y in 0 until oh) {
                val linha0 = inBase + y0[y] * x.w
                val linha1 = inBase + y1[y] * x.w
                val wy0 = 1f - fy[y]; val wy1 = fy[y]
                var idxOut = outBase + y * ow
                for (xx in 0 until ow) {
                    val wx0 = 1f - fx[xx]; val wx1 = fx[xx]
                    out[idxOut++] =
                        (x.dados[linha0 + x0[xx]] * wx0 + x.dados[linha0 + x1[xx]] * wx1) * wy0 +
                        (x.dados[linha1 + x0[xx]] * wx0 + x.dados[linha1 + x1[xx]] * wx1) * wy1
                }
            }
        }
        return Tensor(x.c, oh, ow, out)
    }

    private fun concat(a: Tensor, b: Tensor): Tensor {
        val out = FloatArray((a.c + b.c) * a.h * a.w)
        System.arraycopy(a.dados, 0, out, 0, a.dados.size)
        System.arraycopy(b.dados, 0, out, a.dados.size, b.dados.size)
        return Tensor(a.c + b.c, a.h, a.w, out)
    }

    /** Picos igual ao peaks() oficial (thr/cap/NMS/cross, sem zona HUD). */
    private fun picos(heat: FloatArray): List<Deteccao> {
        val dets = mutableListOf<Deteccao>()
        val plano = SAIDA_L * SAIDA_A
        for (classe in 0..1) {
            val m = FloatArray(plano)
            System.arraycopy(heat, classe * plano, m, 0, plano)
            var cnt = 0; var guard = 0
            while (cnt < TETO_CLASSE && guard < 20) {
                guard++
                var melhorIdx = 0; var melhorV = m[0]
                for (i in 1 until plano) {
                    if (m[i] > melhorV) { melhorV = m[i]; melhorIdx = i }
                }
                if (melhorV < LIMIAR) break
                val yy = melhorIdx / SAIDA_L
                val xx = melhorIdx % SAIDA_L
                for (y in max(0, yy - NMS_CELULAS)..min(SAIDA_A - 1, yy + NMS_CELULAS)) {
                    val base = y * SAIDA_L
                    for (x in max(0, xx - NMS_CELULAS)..min(SAIDA_L - 1, xx + NMS_CELULAS)) {
                        m[base + x] = 0f
                    }
                }
                // Coordenada normalizada no quadro (centro da celula x3px).
                dets.add(Deteccao(
                    classe,
                    (xx * 3).toFloat() / LARGURA,
                    (yy * 3).toFloat() / ALTURA,
                    melhorV
                ))
                cnt++
            }
        }
        // Classe unica: deteccao mais fraca a <8px de outra classe sai.
        val ordenadas = dets.sortedByDescending { it.conf }
        val mantidas = mutableListOf<Deteccao>()
        for (d in ordenadas) {
            val duplicada = mantidas.any { o ->
                if (o.classe == d.classe) false else {
                    val dxPx = (o.x - d.x) * LARGURA
                    val dyPx = (o.y - d.y) * ALTURA
                    dxPx * dxPx + dyPx * dyPx < CROSS_PX * CROSS_PX
                }
            }
            if (!duplicada) mantidas.add(d)
        }
        return mantidas
    }

    /** Linha curta pro overlay (sem poluir: 1 linha). */
    fun resumoOverlay(): String {
        erro?.let { return "Modelo(sombra): ERRO $it" }
        if (!pronto) return "Modelo(sombra): carregando..."
        val r = ultimo ?: return "Modelo(sombra): pronto, aguardando partida"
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
        linhas.add("- Inferencias do modelo: $inferencias (so com portao aberto, quadro descartado se ocupado)")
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
