package br.fixa.dunkbot

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Base64

/**
 * Leitura de HUD + entidades, OTIMIZADA pra jogo rapido (v27, pedido do
 * Fixa: "drible move tudo num instante", deteccao em dezenas de ms).
 *
 * O que mudou sem mudar as regras de deteccao (mesmos limiares/filtros):
 *  - 1 passada so nos pixels: getPixels() pra um IntArray reutilizado e
 *    classificacao das 5 cores (anel ciano, anel azul, circulo vermelho,
 *    bola laranja, icone-bola) na mesma varredura passo 2. Antes eram
 *    5 varreduras completas com getPixel() por pixel amostrado
 *    (~810 mil chamadas/quadro em 1200x540).
 *  - Componentes conexos so sobre as celulas da cor (lista coletada na
 *    classificacao), com buffers reutilizados (grade/selo/pilha): zero
 *    alocacao de grade por quadro.
 *  - ROI: com rastro ativo, fora da regiao ao redor da posicao prevista
 *    do meu anel/alvo a amostragem cai pra passo 4 (peso 4 na contagem,
 *    pra os filtros de tamanho continuarem valendo). Quadro-chave de
 *    varredura completa a cada 6 quadros, sem rastro, ou logo apos
 *    perder meu anel: reacquisicao nunca depende do passo 4.
 *  - Templates HUD: Dice esparso (so os pixels brancos do template,
 *    nao a caixa inteira x 49 deslocamentos); rotulo de habilidade a
 *    cada 2 quadros (muda devagar; contexto ataque/defesa continua
 *    TODO quadro, e o template da Roubada so roda quando pode mudar
 *    a decisao de contexto).
 *  - Previsao com latencia: EstadoJogo carrega euPrev/oponentePrev =
 *    posicao + velocidade * (latencia estimada / dt do quadro), pro
 *    movimento mirar onde o alvo VAI estar. Toco/roubada NAO usam a
 *    previsao: continuam exigindo alvo visto neste quadro, perto e
 *    confirmado (ConfirmacaoOponente).
 *
 * Templates (teste offline nos videos do Fixa): habilidade caixa
 * (1002,186)-(1118,236) em 1200x540; contexto (1020,510)-(1185,540)
 * "Passe + Arremessar" x "Roubada + Negacao Absoluta", mais a caixa da
 * Roubada (875,510)-(985,540). Mascara branca (>185), Dice +-3px.
 * Roda de habilidades aberta = leitura indefinida: segura a ultima
 * valida por ate 2 quadros.
 */
object LeitorTela {
    private data class Caixa(val x0: Int, val y0: Int, val x1: Int, val y1: Int)
    private val CAIXA_HABILIDADE = Caixa(1002, 186, 1118, 236)
    private val CAIXA_CONTEXTO = Caixa(1020, 510, 1185, 540)
    private val CAIXA_ROUBADA = Caixa(875, 510, 985, 540)

    private class Template(val nome: String, val largura: Int, val altura: Int, b64: String) {
        // Pontos brancos esparsos (y*largura+x): Dice so neles.
        val pontos: IntArray
        val total: Int get() = pontos.size
        init {
            var lista = IntArray(0)
            try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val tmp = IntArray(largura * altura); var n = 0
                for (i in tmp.indices) {
                    val b = bytes.getOrNull(i / 8)?.toInt() ?: 0
                    if ((b shr (7 - i % 8)) and 1 == 1) tmp[n++] = i
                }
                lista = tmp.copyOf(n)
            } catch (_: Throwable) {
                // Template defeituoso vira template vazio, nunca crash.
                lista = IntArray(0)
            }
            pontos = lista
        }
    }

    private val templatesHabilidade = listOf(
        Template("Passada do Rei", TemplatesHud.PASSADA_LARGURA, TemplatesHud.PASSADA_ALTURA, TemplatesHud.PASSADA),
        Template("3 Pontos Nobre", TemplatesHud.NOBRE_LARGURA, TemplatesHud.NOBRE_ALTURA, TemplatesHud.NOBRE),
        Template("Rebote Motivado", TemplatesHud.REBOTE_LARGURA, TemplatesHud.REBOTE_ALTURA, TemplatesHud.REBOTE),
        Template("Step-back BTL", TemplatesHud.STEPBACK_LARGURA, TemplatesHud.STEPBACK_ALTURA, TemplatesHud.STEPBACK)
    )
    private val templateAtaque = Template(
        "ataque", TemplatesHud.CTX_ATAQUE_LARGURA, TemplatesHud.CTX_ATAQUE_ALTURA, TemplatesHud.CTX_ATAQUE)
    private val templateDefesa = Template(
        "defesa", TemplatesHud.CTX_DEFESA_LARGURA, TemplatesHud.CTX_DEFESA_ALTURA, TemplatesHud.CTX_DEFESA)
    private val templateRoubada = Template(
        "roubada", TemplatesHud.ROUBADA_LARGURA, TemplatesHud.ROUBADA_ALTURA, TemplatesHud.ROUBADA)

    private var ultimoAtacando: Boolean? = null
    private var quadrosSemContexto = 99
    private var ultimaHabilidade: String? = null
    private var quadrosSemHabilidade = 99

    // Cache do rotulo de habilidade (2 quadros): nome + score crus.
    private var cacheHabNome: String? = null
    private var cacheHabScore = 0f
    private var quadrosDesdeHab = 99

    // ROI / quadro-chave.
    private var contadorQuadros = 0L
    private var forcarQuadroChave = true

    // Latencia/dt pra previsao (EMA simples, sem alocacao).
    private var ultimoInicioNs = 0L
    private var dtQuadroMs = 50f
    private var deteccaoMs = 20f

    // Buffers reutilizados entre quadros (crescem 1x, nunca encolhem).
    private var pixels = IntArray(0)
    private var grade = ByteArray(0)          // bits das 5 cores por celula
    private var selo = IntArray(0)            // visitado por geracao
    private var seloAtual = 0
    private var pilha = IntArray(0)
    private val celulas = Array(5) { IntArray(1024) }
    private val qtdCelulas = IntArray(5)
    private val mascaraBuf = BooleanArray(200 * 60)

    fun reiniciar() {
        ultimoAtacando = null; quadrosSemContexto = 99
        ultimaHabilidade = null; quadrosSemHabilidade = 99
        bolaYAnterior = null
        rastreadorEu.reiniciar(); rastreadorAlvo.reiniciar()
        cacheHabNome = null; cacheHabScore = 0f; quadrosDesdeHab = 99
        contadorQuadros = 0; forcarQuadroChave = true
        ultimoInicioNs = 0L; dtQuadroMs = 50f; deteccaoMs = 20f
    }

    /** Mascara branca da caixa no buffer reutilizado; retorna o total. */
    private fun mascara(caixa: Caixa, w: Int, h: Int): Int {
        val largura = caixa.x1 - caixa.x0
        val altura = caixa.y1 - caixa.y0
        var total = 0
        for (y in 0 until altura) {
            val py = ((caixa.y0 + y) * h / 540).coerceIn(0, h - 1)
            val base = py * w
            val linha = y * largura
            for (x in 0 until largura) {
                val px = ((caixa.x0 + x) * w / 1200).coerceIn(0, w - 1)
                val c = pixels[base + px]
                val branco = ((c shr 16) and 0xFF) > 185 &&
                    ((c shr 8) and 0xFF) > 185 && (c and 0xFF) > 185
                mascaraBuf[linha + x] = branco
                if (branco) total++
            }
        }
        return total
    }

    /** Dice maximo +-3px, so sobre os pontos brancos do template. */
    private fun dice(totalMascara: Int, t: Template): Float {
        if (totalMascara == 0 || t.total == 0) return 0f
        var melhor = 0f
        val larg = t.largura; val alt = t.altura
        for (dy in -3..3) for (dx in -3..3) {
            var inter = 0
            for (p in t.pontos) {
                val x = p % larg + dx
                if (x < 0 || x >= larg) continue
                val y = p / larg + dy
                if (y < 0 || y >= alt) continue
                if (mascaraBuf[y * larg + x]) inter++
            }
            val d = 2f * inter / (totalMascara + t.total)
            if (d > melhor) melhor = d
        }
        return melhor
    }

    private fun mediaRegiao(w: Int, h: Int, x1000: Int, y1000: Int, raio: Int = 6): Triple<Int, Int, Int> {
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        for (dx in -raio..raio step 3) for (dy in -raio..raio step 3) {
            val x = ((x1000 + dx) * w / 1000).coerceIn(0, w - 1)
            val y = ((y1000 + dy) * h / 1000).coerceIn(0, h - 1)
            val c = pixels[y * w + x]
            r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bl += c and 0xFF; n++
        }
        return Triple((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    private data class LeituraCrua(
        val habilidade: String?, val scoreHab: Float,
        val atacando: Boolean?, val scoreCtx: Float,
        val habilidadePronta: Boolean,
        val bolaSubindo: Boolean = false,
        val anelPerto: Boolean = false,
        val azulX: Float = -1f, val azulY: Float = -1f,
        val vermelhoX: Float = -1f, val vermelhoY: Float = -1f,
        val bolaX: Float = -1f, val bolaY: Float = -1f,
        val iconeBolaX: Float = -1f, val iconeBolaY: Float = -1f,
        val euNesteQuadro: Boolean = false,
        val oponenteNesteQuadro: Boolean = false,
        val placarBranco: Float = 0f,
        val direitaBranco: Float = 0f
    ) { val melhorScore get() = maxOf(scoreHab, scoreCtx) }

    private var bolaYAnterior: Float? = null
    private val rastreadorEu = RastreadorAlvo()
    private val rastreadorAlvo = RastreadorAlvo()

    private data class Sinais(
        val bolaSubindo: Boolean, val anelPerto: Boolean,
        val azulX: Float, val azulY: Float,
        val vermelhoX: Float, val vermelhoY: Float,
        val bolaX: Float, val bolaY: Float,
        val iconeBolaX: Float, val iconeBolaY: Float,
        val euNesteQuadro: Boolean, val oponenteNesteQuadro: Boolean
    )

    // Classes de cor (bits na grade).
    private const val COR_CIANO = 0   // anel ciano vivo
    private const val COR_AZUL = 1    // anel azul (0,133,216)
    private const val COR_VERMELHO = 2 // circulo de marcacao
    private const val COR_BOLA = 3    // bola laranja
    private const val COR_ICONE = 4   // icone-bola azul saturado

    /**
     * 1 passada passo 2 classificando as 5 cores. ROI (em celulas da
     * grade, [x0,y0,x1,y1] inclusivo; null = quadro inteiro): fora da
     * ROI das cores de anel/marcacao so amostra passo 4 (gx,gy pares).
     * Bola/icone sao pequenos e sempre passo 2 no quadro inteiro.
     */
    private fun classificar(w: Int, h: Int, roiEu: IntArray?, roiOp: IntArray?) {
        val gw = w / 2; val gh = h / 2
        if (grade.size < gw * gh) {
            grade = ByteArray(gw * gh); selo = IntArray(gw * gh); pilha = IntArray(gw * gh)
        }
        java.util.Arrays.fill(grade, 0, gw * gh, 0)
        qtdCelulas.fill(0)
        for (gy in 0 until gh) {
            val basePix = gy * 2 * w
            val baseGrade = gy * gw
            val gyPar = gy % 2 == 0
            for (gx in 0 until gw) {
                val c = pixels[basePix + gx * 2]
                val r = (c shr 16) and 0xFF
                var bits = 0
                if (r > 165) {
                    val g = (c shr 8) and 0xFF; val bl = c and 0xFF
                    if (g < 75 && bl < 135 && r > g + 110 && r > bl + 80)
                        bits = bits or (1 shl COR_VERMELHO)
                    else if (r > 210 && g in 100..185 && bl < 80)
                        bits = bits or (1 shl COR_BOLA)
                } else if (r < 110) {
                    val g = (c shr 8) and 0xFF; val bl = c and 0xFF
                    if (bl > 100) {
                        if (g > 170 && bl > 190) bits = bits or (1 shl COR_CIANO)
                        if (bl > 170 && g in 90..195 && r < 70 && bl > g + 25)
                            bits = bits or (1 shl COR_AZUL)
                        if (bl > r + 50 && g in 40..170 && r < 95)
                            bits = bits or (1 shl COR_ICONE)
                    }
                }
                if (bits == 0) continue
                // Fora da ROI: passo 4 pras cores de anel/marcacao.
                if ((roiEu != null || roiOp != null) && !(gyPar && gx % 2 == 0)) {
                    if (roiEu != null && (gx < roiEu[0] || gx > roiEu[2] ||
                            gy < roiEu[1] || gy > roiEu[3]))
                        bits = bits and ((1 shl COR_CIANO) or (1 shl COR_AZUL)).inv()
                    if (roiOp != null && (gx < roiOp[0] || gx > roiOp[2] ||
                            gy < roiOp[1] || gy > roiOp[3]))
                        bits = bits and (1 shl COR_VERMELHO).inv()
                    if (bits == 0) continue
                }
                val idx = baseGrade + gx
                grade[idx] = bits.toByte()
                var b = bits; var classe = 0
                while (b != 0) {
                    if (b and 1 != 0) {
                        if (qtdCelulas[classe] == celulas[classe].size)
                            celulas[classe] = celulas[classe].copyOf(celulas[classe].size * 2)
                        celulas[classe][qtdCelulas[classe]++] = idx
                    }
                    b = b shr 1; classe++
                }
            }
        }
    }

    /**
     * Componentes conexos (8 vizinhos) de uma cor, so sobre as celulas
     * coletadas. Celula fora da ROI (amostrada passo 4) pesa 4 na
     * contagem/centroide: os filtros de tamanho calibrados no passo 2
     * continuam valendo. Retorna [cx, cy, larg, alt, nEquiv] normalizado.
     */
    private fun componentes(classe: Int, gw: Int, gh: Int, roi: IntArray?): List<FloatArray> {
        val bit = 1 shl classe
        seloAtual++
        if (seloAtual == Int.MAX_VALUE) { selo.fill(0); seloAtual = 1 }
        val saida = mutableListOf<FloatArray>()
        val lista = celulas[classe]; val qtd = qtdCelulas[classe]
        for (li in 0 until qtd) {
            val inicio = lista[li]
            if (selo[inicio] == seloAtual) continue
            var n = 0; var sx = 0; var sy = 0
            var minX = gw; var maxX = 0; var minY = gh; var maxY = 0
            var temFora = false
            var topo = 0
            pilha[topo++] = inicio; selo[inicio] = seloAtual
            while (topo > 0) {
                val j = pilha[--topo]; val x = j % gw; val y = j / gw
                val fora = roi != null && (x < roi[0] || x > roi[2] || y < roi[1] || y > roi[3])
                val peso = if (fora) 4 else 1
                if (fora) temFora = true
                n += peso; sx += x * peso; sy += y * peso
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= gh) continue
                    val baseN = ny * gw
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= gw) continue
                        val k = baseN + nx
                        if (grade[k].toInt() and bit != 0 && selo[k] != seloAtual) {
                            selo[k] = seloAtual; pilha[topo++] = k
                        }
                    }
                }
            }
            val extra = if (temFora) 1 else 0
            saida.add(floatArrayOf(sx.toFloat() / n / gw, sy.toFloat() / n / gh,
                (maxX - minX + 1 + extra).toFloat() / gw,
                (maxY - minY + 1 + extra).toFloat() / gh, n.toFloat()))
        }
        return saida
    }

    /** ROI em celulas ao redor de (cx,cy) normalizado, ou null sem centro. */
    private fun roiAoRedor(cx: Float, cy: Float, raioX: Float, raioY: Float,
                          gw: Int, gh: Int): IntArray? {
        if (cx < 0f) return null
        return intArrayOf(
            ((cx - raioX) * gw).toInt().coerceIn(0, gw - 1),
            ((cy - raioY) * gh).toInt().coerceIn(0, gh - 1),
            ((cx + raioX) * gw).toInt().coerceIn(0, gw - 1),
            ((cy + raioY) * gh).toInt().coerceIn(0, gh - 1))
    }

    private fun sinaisJanela(w: Int, h: Int): Sinais {
        val gw = w / 2; val gh = h / 2
        // Quadro-chave (varredura completa passo 2): a cada 6, sem
        // rastro do meu anel, ou apos perder meu anel no quadro anterior.
        val quadroChave = forcarQuadroChave || contadorQuadros % 6L == 0L ||
            !rastreadorEu.ativo
        val (euPx, euPy) = rastreadorEu.previsao()
        val (alvoPx0, alvoPy0) = rastreadorAlvo.previsao()
        val roiEu = if (quadroChave) null
            else roiAoRedor(euPx, euPy, 0.20f, 0.24f, gw, gh)
        // Alvo sem rastro = busca completa do circulo (ele pode estar
        // longe de mim; ROI em volta de mim enviesava/perdia o anel
        // distante no benchmark offline). Com rastro, ROI na previsao.
        val roiOp = if (quadroChave || alvoPx0 < 0f) null
            else roiAoRedor(alvoPx0, alvoPy0, 0.22f, 0.26f, gw, gh)
        classificar(w, h, roiEu, roiOp)
        contadorQuadros++

        // Anel do controlado: AZUL (0,133,216) e ciano vivo, duas
        // mascaras + fusao de fragmentos alinhados em y (pes do anel).
        fun fragmentos(classe: Int) = componentes(classe, gw, gh, roiEu)
            .filter { it[0] in 0.06f..0.94f && it[1] in 0.20f..0.95f &&
                it[2] in 0.006f..0.09f && it[3] in 0.003f..0.075f &&
                it[2] / maxOf(it[3], 0.001f) >= 1.4f && it[4] >= 3f &&
                !(it[0] > 0.86f && it[1] < 0.55f) && // botoes HUD direita
                !(it[0] < 0.43f && it[1] < 0.82f) }   // overlay na captura
        val frags = fragmentos(COR_CIANO) + fragmentos(COR_AZUL)
        data class Cand(val x: Float, val y: Float, val score: Float)
        val cands = mutableListOf<Cand>()
        for (c in frags) if (c[4] >= 8f) cands.add(Cand(c[0], c[1], c[4]))
        for (i in frags.indices) for (j in i + 1 until frags.size) {
            val a = frags[i]; val c = frags[j]
            if (kotlin.math.abs(a[1] - c[1]) <= 0.02f &&
                kotlin.math.abs(a[0] - c[0]) in 0.03f..0.14f &&
                frags.count { kotlin.math.abs(it[1] - a[1]) <= 0.02f } <= 2) {
                val n = a[4] + c[4]
                cands.add(Cand((a[0] * a[4] + c[0] * c[4]) / n,
                    (a[1] * a[4] + c[1] * c[4]) / n, n * 1.5f))
            }
        }
        val melhor = cands.maxByOrNull { c ->
            var sc = c.score * (0.6f + c.y)
            if (euPx >= 0f) {
                val d = kotlin.math.hypot(c.x - euPx, c.y - euPy)
                if (d < 0.18f) sc *= 2.5f
            }
            sc
        }
        val (euTx, euTy, euVisto) = rastreadorEu.atualizar(melhor?.x, melhor?.y)
        val eu: FloatArray? = if (euTx >= 0f) floatArrayOf(euTx, euTy) else null
        // Perdeu meu anel: proximo quadro e varredura completa.
        forcarQuadroChave = !euVisto
        // Oponente-alvo: CIRCULO DE MARCACAO vermelho/rosa oco (prova
        // offline analise/marcacao: 76% quadros de defesa, 5% FP).
        val vermelhosCrus = if (eu == null) emptyList() else
            componentes(COR_VERMELHO, gw, gh, roiOp)
                .filter { c ->
                    val fill = c[4] / maxOf(1f, (c[2] * gw) * (c[3] * gh))
                    c[0] in 0.06f..0.84f && c[1] in 0.324f..0.935f &&
                    c[2] in 0.015f..0.117f && c[3] in 0.009f..0.089f &&
                    c[2] / maxOf(c[3], 0.001f) >= 0.77f && c[4] in 4f..275f &&
                    fill <= 0.62f && !(c[4] * 4f > 500f && fill > 0.33f) &&
                    !(c[0] < 0.225f && c[1] > 0.59f) && // joystick
                    !(c[0] > 0.79f && c[1] > 0.53f) }   // botoes direita
        val vermelhos = mutableListOf<FloatArray>()
        for (c in vermelhosCrus.sortedByDescending { it[4] }) {
            val junto = vermelhos.firstOrNull {
                kotlin.math.abs(it[1] - c[1]) <= 0.067f &&
                kotlin.math.abs(it[0] - c[0]) <= 0.079f }
            if (junto == null) vermelhos.add(c.copyOf()) else {
                val tot = junto[4] + c[4]
                junto[0] = (junto[0] * junto[4] + c[0] * c[4]) / tot
                junto[1] = (junto[1] * junto[4] + c[1] * c[4]) / tot
                junto[4] = tot
            }
        }
        // Sinal do Fixa (prova analise/oponente-escuro): oponente de
        // preto/cinza escuro, aliado colorido. Avulso nao separa (piso
        // preto da caveira funde, cenario gera FP), mas acima do circulo
        // de marcacao confirma: 67/75 candidatos com fracao escura >0,18
        // e os FP conhecidos (chevron/botao) com ~0,01. Veto no
        // quase-zero + bonus na escolha entre circulos.
        fun corpoEscuroAcima(cx: Float, cy: Float): Float {
            val altPx = (45f + (cy * 540f - 175f) * 0.22f).coerceIn(35f, 120f)
            val largPx = altPx * 0.55f
            val x0 = ((cx * 1200f - largPx / 2) * w / 1200f).toInt()
            val x1 = ((cx * 1200f + largPx / 2) * w / 1200f).toInt()
            val y1 = ((cy * 540f - 4f) * h / 540f).toInt()
            val y0 = ((cy * 540f - altPx) * h / 540f).toInt()
            var escuros = 0; var total = 0
            var y = y0.coerceAtLeast(0)
            while (y < y1.coerceAtMost(h)) {
                var x = x0.coerceAtLeast(0)
                while (x < x1.coerceAtMost(w)) {
                    val c = pixels[y * w + x]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val bl = c and 0xFF
                    val mx = maxOf(r, g, bl); val mn = minOf(r, g, bl)
                    if (mx < 95 && mx - mn < 42) escuros++
                    total++; x += 3
                }
                y += 3
            }
            return if (total == 0) 0f else escuros.toFloat() / total
        }
        val vermelhosComCorpo = vermelhos
            .map { it to corpoEscuroAcima(it[0], it[1]) }
            .filter { it.second >= 0.04f }
        val (alvoPx, alvoPy) = rastreadorAlvo.previsao()
        val opCand = if (eu == null) null else if (alvoPx >= 0f)
            vermelhosComCorpo.filter {
                kotlin.math.hypot(it.first[0] - alvoPx, it.first[1] - alvoPy) <= 0.28f
            }.minByOrNull {
                kotlin.math.hypot(it.first[0] - eu[0], it.first[1] - eu[1]) +
                0.7f * kotlin.math.hypot(it.first[0] - alvoPx, it.first[1] - alvoPy) -
                0.12f * it.second }?.first
        else vermelhosComCorpo.minByOrNull {
            kotlin.math.hypot(it.first[0] - eu[0], it.first[1] - eu[1]) -
            0.12f * it.second }?.first
        val (opTx, opTy, opVisto) = rastreadorAlvo.atualizar(opCand?.get(0), opCand?.get(1))
        val op: FloatArray? = if (opTx >= 0f) floatArrayOf(opTx, opTy) else null
        val bolas = componentes(COR_BOLA, gw, gh, null)
            .filter { it[0] in 0.06f..0.94f && it[1] in 0.10f..0.95f && it[4] in 2f..40f }
        val bola = bolas.maxByOrNull { it[4] }
        val bolaY = bola?.get(1) ?: -1f
        val bolaSubindo = if (bolaY >= 0f) {
            val anterior = bolaYAnterior; bolaYAnterior = bolaY
            anterior != null && anterior - bolaY > 0.045f
        } else { bolaYAnterior = null; false }
        // Icone de bola: disco azul saturado c/ aro branco acima da cabeca
        // de quem tem a bola (prova offline analise/icone-bola).
        val icones = componentes(COR_ICONE, gw, gh, null)
            .filter { it[0] in 0.10f..0.84f && it[1] in 0.16f..0.68f &&
                it[2] in 0.010f..0.030f && it[3] in 0.020f..0.065f && it[4] in 12f..110f }
            .filter { c ->
                val cx = (c[0] * w).toInt(); val cy = (c[1] * h).toInt()
                val rad = c[2] * w / 2f + 2f; var hits = 0; var tot = 0
                for (a in 0 until 24) {
                    val x = (cx + rad * kotlin.math.cos(a * Math.PI / 12)).toInt()
                    val y = (cy + rad * kotlin.math.sin(a * Math.PI / 12)).toInt()
                    if (x in 0 until w && y in 0 until h) {
                        tot++; val cor = pixels[y * w + x]
                        if (((cor shr 16) and 0xFF) > 165 &&
                            ((cor shr 8) and 0xFF) > 165 && (cor and 0xFF) > 165) hits++
                    }
                }
                tot > 0 && hits.toFloat() / tot >= 0.45f
            }
            .sortedByDescending { it[4] }
        val icone = icones.firstOrNull()
        val dist = if (eu != null && op != null)
            kotlin.math.hypot(eu[0] - op[0], eu[1] - op[1]) else 9f
        return Sinais(bolaSubindo, dist < 0.20f,
            eu?.get(0) ?: -1f, eu?.get(1) ?: -1f,
            op?.get(0) ?: -1f, op?.get(1) ?: -1f,
            bola?.get(0) ?: -1f, bolaY,
            icone?.get(0) ?: -1f, icone?.get(1) ?: -1f,
            euVisto, opVisto)
    }

    private fun lerCru(b: Bitmap, w: Int): LeituraCrua {
        val h = b.height
        if (pixels.size < w * h) pixels = IntArray(w * h)
        b.getPixels(pixels, 0, w, 0, 0, w, h)
        // Habilidade: rotulo muda devagar, 1 a cada 2 quadros basta
        // (score/nome do cache no quadro pulado). Contexto: TODO quadro.
        quadrosDesdeHab++
        // Cache so vale com rotulo confiante: sem rotulo (roda aberta/
        // menu), recalcula todo quadro pra reacquirir na hora.
        if (quadrosDesdeHab >= 2 || cacheHabScore < 0.32f) {
            quadrosDesdeHab = 0
            val totalHab = mascara(CAIXA_HABILIDADE, w, h)
            var melhorHab: String? = null
            var melhorScoreHab = 0f
            for (t in templatesHabilidade) {
                val s = dice(totalHab, t)
                if (s > melhorScoreHab) { melhorScoreHab = s; melhorHab = t.nome }
            }
            cacheHabNome = melhorHab; cacheHabScore = melhorScoreHab
        }
        val totalCtx = mascara(CAIXA_CONTEXTO, w, h)
        val scoreAtaque = dice(totalCtx, templateAtaque)
        var scoreDefesa = dice(totalCtx, templateDefesa)
        // Roubada so quando pode virar o contexto: se defesa ja venceu
        // com folga do limiar, o max() nao muda atacando nem o portao.
        if (!(scoreDefesa >= 0.75f && scoreDefesa > scoreAtaque)) {
            val totalRoubada = mascara(CAIXA_ROUBADA, w, h)
            scoreDefesa = maxOf(scoreDefesa, dice(totalRoubada, templateRoubada))
        }
        val scoreCtx = maxOf(scoreAtaque, scoreDefesa)
        // Sinais do portao (replay 31/12): fracao de branco no placar
        // (canto sup. esquerdo) e na faixa dos botoes a direita.
        // Amostragem passo 2 sobre pixels ja lidos: custo pequeno.
        fun fracaoBranco(x0: Int, y0: Int, x1: Int, y1: Int, limiar: Int): Float {
            var brancos = 0; var total = 0
            var y = y0
            while (y < y1) {
                val base = y * w
                var x = x0
                while (x < x1) {
                    val c = pixels[base + x]
                    if (((c shr 16) and 0xFF) > limiar &&
                        ((c shr 8) and 0xFF) > limiar && (c and 0xFF) > limiar) brancos++
                    total++; x += 2
                }
                y += 2
            }
            return if (total == 0) 0f else brancos.toFloat() / total
        }
        val placarBranco = fracaoBranco(0, 0, (w * 0.14f).toInt(), (h * 0.14f).toInt(), 185)
        val direitaBranco = fracaoBranco(
            (w * 0.72f).toInt(), (h * 0.30f).toInt(), w, (h * 0.92f).toInt(), 200)
        val (r, g, bl) = mediaRegiao(w, h, 830, 330)
        val s = sinaisJanela(w, h)
        return LeituraCrua(
            habilidade = if (cacheHabScore >= 0.32f) cacheHabNome else null,
            scoreHab = cacheHabScore,
            atacando = if (scoreCtx >= 0.35f) scoreAtaque > scoreDefesa else null,
            scoreCtx = scoreCtx,
            habilidadePronta = g > 150 && g > r + 40 && g > bl + 40,
            bolaSubindo = s.bolaSubindo,
            anelPerto = s.anelPerto,
            azulX = s.azulX, azulY = s.azulY,
            vermelhoX = s.vermelhoX, vermelhoY = s.vermelhoY,
            bolaX = s.bolaX, bolaY = s.bolaY,
            iconeBolaX = s.iconeBolaX, iconeBolaY = s.iconeBolaY,
            euNesteQuadro = s.euNesteQuadro,
            oponenteNesteQuadro = s.oponenteNesteQuadro,
            placarBranco = placarBranco,
            direitaBranco = direitaBranco
        )
    }

    private fun rotacionar(b: Bitmap, graus: Float): Bitmap? = try {
        val m = Matrix().apply { postRotate(graus) }
        Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    } catch (_: Throwable) { null }

    /**
     * Le um quadro. [larguraUtil] < b.width quando o bitmap da captura
     * tem padding de rowStride: le so a area util, sem criar bitmap
     * recortado a cada quadro.
     */
    fun ler(b: Bitmap, larguraUtil: Int = b.width): EstadoJogo {
        if (b.isRecycled || b.width <= 0 || b.height <= 0) return EstadoJogo()
        val inicioNs = System.nanoTime()
        if (ultimoInicioNs > 0L) {
            val dt = (inicioNs - ultimoInicioNs) / 1_000_000f
            if (dt in 1f..1000f) dtQuadroMs = 0.7f * dtQuadroMs + 0.3f * dt
        }
        ultimoInicioNs = inicioNs
        var crua: LeituraCrua
        var quadroW = larguraUtil
        if (larguraUtil >= b.height) {
            crua = lerCru(b, larguraUtil)
        } else {
            // Quadro em retrato: tenta as duas rotacoes, fica com a
            // que casar melhor (templates sao de paisagem).
            crua = LeituraCrua(null, 0f, null, 0f, false)
            for (graus in floatArrayOf(90f, -90f)) {
                val rot = rotacionar(b, graus) ?: continue
                try {
                    val tentativa = lerCru(rot, rot.width)
                    if (tentativa.melhorScore > crua.melhorScore) {
                        crua = tentativa; quadroW = rot.width
                    }
                } finally {
                    try { rot.recycle() } catch (_: Throwable) {}
                }
            }
        }
        deteccaoMs = 0.7f * deteccaoMs +
            0.3f * ((System.nanoTime() - inicioNs) / 1_000_000f)

        val habilidade: String?
        if (crua.habilidade != null) {
            habilidade = crua.habilidade
            ultimaHabilidade = crua.habilidade; quadrosSemHabilidade = 0
        } else if (quadrosSemHabilidade < 2) {
            quadrosSemHabilidade++
            habilidade = ultimaHabilidade
        } else habilidade = null

        val atacando: Boolean?
        if (crua.atacando != null) {
            atacando = crua.atacando
            ultimoAtacando = crua.atacando; quadrosSemContexto = 0
        } else if (quadrosSemContexto < 2) {
            quadrosSemContexto++
            atacando = ultimoAtacando
        } else atacando = null

        // Sem contexto, nao da pra dizer quem sou eu: entidades -1.
        val (euX, euY, opX, opY) = if (atacando == null)
            listOf(-1f, -1f, -1f, -1f)
        else listOf(crua.azulX, crua.azulY, crua.vermelhoX, crua.vermelhoY)
        // Previsao compensando a latencia do laco (deteccao + gesto):
        // posicao prevista = atual + velocidade * fator, fator em
        // quadros, limitado pra nao extrapolar drible nenhum.
        val fator = ((deteccaoMs + 30f) / maxOf(dtQuadroMs, 1f)).coerceIn(0f, 2.5f)
        val (euPrevX, euPrevY) = if (atacando == null || euX < 0f) -1f to -1f
            else rastreadorEu.previsaoApos(fator)
        val (opPrevX, opPrevY) = if (atacando == null || opX < 0f) -1f to -1f
            else rastreadorAlvo.previsaoApos(fator)
        fun perto(x1: Float, y1: Float, x2: Float, y2: Float, raio: Float) =
            x1 >= 0f && x2 >= 0f && kotlin.math.hypot(x1 - x2, y1 - y2) < raio
        val oponentePerto = perto(euX, euY, opX, opY, 0.20f)
        return EstadoJogo(
            comBola = if (atacando == true && crua.iconeBolaX >= 0f)
                perto(euX, euY, crua.iconeBolaX, crua.iconeBolaY, 0.17f) else null,
            atacando = atacando,
            habilidadePrincipal = habilidade,
            moralPassada = if (habilidade == "Passada do Rei" && crua.habilidadePronta) 1300 else null,
            quadroLargura = quadroW,
            quadroAltura = b.height,
            scoreHabilidade = crua.scoreHab,
            scoreContexto = crua.scoreCtx,
            habilidadePronta = crua.habilidadePronta,
            bolaSubindo = crua.bolaSubindo,
            atacanteAnimandoArremesso = crua.bolaSubindo,
            anelPerto = oponentePerto,
            euX = euX, euY = euY, euNesteQuadro = atacando != null && crua.euNesteQuadro,
            oponenteX = opX, oponenteY = opY,
            oponenteNesteQuadro = atacando != null && crua.oponenteNesteQuadro,
            euPrevX = euPrevX, euPrevY = euPrevY,
            oponentePrevX = opPrevX, oponentePrevY = opPrevY,
            bolaX = crua.bolaX, bolaY = crua.bolaY,
            oponentePerto = oponentePerto,
            bolaPertoDeMim = perto(euX, euY, crua.bolaX, crua.bolaY, 0.16f),
            iconeBolaX = crua.iconeBolaX, iconeBolaY = crua.iconeBolaY,
            euComBola = perto(euX, euY, crua.iconeBolaX, crua.iconeBolaY, 0.17f),
            companheiroComBola = crua.iconeBolaX >= 0f &&
                !perto(euX, euY, crua.iconeBolaX, crua.iconeBolaY, 0.17f),
            placarBranco = crua.placarBranco,
            direitaBranco = crua.direitaBranco
        )
    }
}
