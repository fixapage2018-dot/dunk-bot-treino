package br.fixa.dunkbot

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.util.Base64

/**
 * Leitura de HUD v4: templates de rotulo nas regioes fixas, iguais aos do
 * teste offline nos videos do Fixa (habilidade/personagem 98%, contexto
 * ataque x defesa ~93%):
 *  - habilidade principal: caixa (1002,186)-(1118,236) em 1200x540
 *  - contexto: rotulos inferiores direitos (1020,510)-(1185,540)
 *    "Passe + Arremessar" (ataque) x "Roubada + Negacao Absoluta" (defesa),
 *    mais a caixa da Roubada (875,510)-(985,540) como reforco da defesa.
 * Mascara de pixels brancos (>185 nos 3 canais), similaridade Dice com
 * deslocamento de ate +-3px (coordenadas do template, metade da tela cheia).
 * Quando a roda de habilidades abre, os rotulos saem do lugar e a leitura
 * fica indefinida: mantemos a ultima leitura valida por ate 2 quadros.
 */
object LeitorTela {
    // Caixas em coordenadas do quadro de referencia 1200x540.
    private data class Caixa(val x0: Int, val y0: Int, val x1: Int, val y1: Int)
    private val CAIXA_HABILIDADE = Caixa(1002, 186, 1118, 236)
    private val CAIXA_CONTEXTO = Caixa(1020, 510, 1185, 540)
    private val CAIXA_ROUBADA = Caixa(875, 510, 985, 540)

    private class Template(val nome: String, val largura: Int, val altura: Int, b64: String) {
        val bits: BooleanArray
        val total: Int
        init {
            // v7: template defeituoso vira template vazio, nunca
            // ExceptionInInitializerError derrubando o processo.
            var decodificado = BooleanArray(0)
            var n = 0
            try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                decodificado = BooleanArray(largura * altura)
                for (i in decodificado.indices) {
                    val b = bytes.getOrNull(i / 8)?.toInt() ?: 0
                    decodificado[i] = (b shr (7 - i % 8)) and 1 == 1
                    if (decodificado[i]) n++
                }
            } catch (_: Throwable) {
                decodificado = BooleanArray(largura * altura); n = 0
            }
            bits = decodificado
            total = n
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

    // Ultima leitura valida, segurada por ate 2 quadros indefinidos
    // (roda de habilidades aberta, transicao, rebote).
    private var ultimoAtacando: Boolean? = null
    private var quadrosSemContexto = 99
    private var ultimaHabilidade: String? = null
    private var quadrosSemHabilidade = 99

    fun reiniciar() {
        ultimoAtacando = null; quadrosSemContexto = 99
        ultimaHabilidade = null; quadrosSemHabilidade = 99
        bolaYAnterior = null
        rastreadorEu.reiniciar(); rastreadorAlvo.reiniciar()
    }

    /** Mascara branca da caixa, amostrada na resolucao do template (1200x540). */
    private fun mascara(b: Bitmap, caixa: Caixa): BooleanArray {
        val largura = caixa.x1 - caixa.x0
        val altura = caixa.y1 - caixa.y0
        val mascara = BooleanArray(largura * altura)
        for (y in 0 until altura) {
            val py = ((caixa.y0 + y) * b.height / 540).coerceIn(0, b.height - 1)
            for (x in 0 until largura) {
                val px = ((caixa.x0 + x) * b.width / 1200).coerceIn(0, b.width - 1)
                val c = b.getPixel(px, py)
                mascara[y * largura + x] =
                    Color.red(c) > 185 && Color.green(c) > 185 && Color.blue(c) > 185
            }
        }
        return mascara
    }

    /** Dice maximo sobre deslocamentos de +-3px, igual ao teste offline. */
    private fun dice(mascara: BooleanArray, t: Template): Float {
        var totalMascara = 0
        for (v in mascara) if (v) totalMascara++
        if (totalMascara == 0 || t.total == 0) return 0f
        var melhor = 0f
        for (dy in -3..3) for (dx in -3..3) {
            var inter = 0
            for (y in 0 until t.altura) {
                val my = y + dy
                if (my < 0 || my >= t.altura) continue
                val linhaM = my * t.largura
                val linhaT = y * t.largura
                for (x in 0 until t.largura) {
                    val mx = x + dx
                    if (mx < 0 || mx >= t.largura) continue
                    if (mascara[linhaM + mx] && t.bits[linhaT + x]) inter++
                }
            }
            val d = 2f * inter / (totalMascara + t.total)
            if (d > melhor) melhor = d
        }
        return melhor
    }

    private fun mediaRegiao(b: Bitmap, x1000: Int, y1000: Int, raio: Int = 6): Triple<Int, Int, Int> {
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        for (dx in -raio..raio step 3) for (dy in -raio..raio step 3) {
            val x = ((x1000 + dx) * b.width / 1000).coerceIn(0, b.width - 1)
            val y = ((y1000 + dy) * b.height / 1000).coerceIn(0, b.height - 1)
            val c = b.getPixel(x, y)
            r += Color.red(c); g += Color.green(c); bl += Color.blue(c); n++
        }
        return Triple((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    /** Leitura crua de um quadro ja em paisagem (sem segurar ultima valida). */
    private data class LeituraCrua(
        val habilidade: String?, val scoreHab: Float,
        val atacando: Boolean?, val scoreCtx: Float,
        val habilidadePronta: Boolean,
        val bolaSubindo: Boolean = false,
        val anelPerto: Boolean = false,
        // Centroides normalizados 0..1 (-1 = nao viu): anel azul, anel
        // vermelho e bola laranja. Quem e "eu" depende do contexto:
        // atacando meu anel e azul; defendendo, vermelho (cor vira).
        val azulX: Float = -1f, val azulY: Float = -1f,
        val vermelhoX: Float = -1f, val vermelhoY: Float = -1f,
        val bolaX: Float = -1f, val bolaY: Float = -1f,
        val iconeBolaX: Float = -1f, val iconeBolaY: Float = -1f,
        val euNesteQuadro: Boolean = false,
        val oponenteNesteQuadro: Boolean = false
    ) { val melhorScore get() = maxOf(scoreHab, scoreCtx) }

    // Centroide anterior da bola laranja (quadro paisagem normalizado).
    private var bolaYAnterior: Float? = null
    // Tracking com continuidade + previsao (Rastreamento.kt): meu anel
    // e circulo de marcacao nao somem por 1 quadro falho, e candidato
    // longe da previsao nao teleporta o alvo.
    private val rastreadorEu = RastreadorAlvo()
    private val rastreadorAlvo = RastreadorAlvo()

    /**
     * Sinais de janela por cor, amostrados (barato pro Helio G99):
     * - bolaSubindo: centroide dos pixels laranja da bola subiu rapido
     *   entre quadros = arremesso/enterrada animando (janela do toco).
     * - anelPerto: muitos pixels de anel azul/vermelho na faixa central
     *   = jogadores proximos (janela de roubada/giro).
     * Aproximacao honesta: calibra no treino, nao e deteccao perfeita.
     */
    private data class Sinais(
        val bolaSubindo: Boolean, val anelPerto: Boolean,
        val azulX: Float, val azulY: Float,
        val vermelhoX: Float, val vermelhoY: Float,
        val bolaX: Float, val bolaY: Float,
        val iconeBolaX: Float, val iconeBolaY: Float,
        val euNesteQuadro: Boolean, val oponenteNesteQuadro: Boolean
    )

    // Componentes por cor+formato (prova offline no video do Fixa):
    // anel ciano achatado = jogador controlado (~12/23 quadros de partida);
    // centroide de TODOS os pixels azuis era lixo (HUD/cenario).
    private fun componentes(b: Bitmap, teste: (Int, Int, Int) -> Boolean): List<FloatArray> {
        val passo = 2
        val gw = b.width / passo; val gh = b.height / passo
        val grade = BooleanArray(gw * gh)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            val c = b.getPixel(gx * passo, gy * passo)
            grade[gy * gw + gx] = teste(Color.red(c), Color.green(c), Color.blue(c))
        }
        val visto = BooleanArray(gw * gh); val saida = mutableListOf<FloatArray>()
        for (i in grade.indices) {
            if (!grade[i] || visto[i]) continue
            var n = 0; var sx = 0; var sy = 0
            var minX = gw; var maxX = 0; var minY = gh; var maxY = 0
            val pilha = ArrayDeque<Int>(); pilha.add(i); visto[i] = true
            while (pilha.isNotEmpty()) {
                val j = pilha.removeLast(); val x = j % gw; val y = j / gw
                n++; sx += x; sy += y
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until gw && ny in 0 until gh) {
                        val k = ny * gw + nx
                        if (grade[k] && !visto[k]) { visto[k] = true; pilha.add(k) }
                    }
                }
            }
            // centro normalizado, largura/altura normalizadas, pixels amostrados
            saida.add(floatArrayOf(sx.toFloat() / n / gw, sy.toFloat() / n / gh,
                (maxX - minX + 1).toFloat() / gw, (maxY - minY + 1).toFloat() / gh, n.toFloat()))
        }
        return saida
    }

    private fun sinaisJanela(b: Bitmap): Sinais {
        // Anel do controlado (calibrado nos prints 13:02 do Fixa): a cor
        // real e AZUL (0,133,216), nao ciano vivo - o limiar antigo
        // g>170 rejeitava o anel visivel. Em outra quadra ele funde com a
        // linha ciano e vira 2 fragmentos finos (h=0,004) nos pes, que o
        // filtro de altura antigo tambem rejeitava. Duas mascaras
        // separadas + fusao de fragmentos alinhados em y.
        fun fragmentos(teste: (Int, Int, Int) -> Boolean) = componentes(b, teste)
            .filter { it[0] in 0.06f..0.94f && it[1] in 0.20f..0.95f &&
                it[2] in 0.006f..0.09f && it[3] in 0.003f..0.075f &&
                it[2] / maxOf(it[3], 0.001f) >= 1.4f && it[4] >= 3f &&
                !(it[0] > 0.86f && it[1] < 0.55f) && // botoes HUD direita
                !(it[0] < 0.43f && it[1] < 0.82f) }   // overlay na captura
        val frags = fragmentos { r, g, bl -> g > 170 && bl > 190 && r < 110 } +
            fragmentos { r, g, bl -> bl > 170 && g in 90..195 && r < 70 && bl > g + 25 }
        // Candidatos: fragmento forte sozinho ou par alinhado (2 pes do anel)
        data class Cand(val x: Float, val y: Float, val score: Float)
        val cands = mutableListOf<Cand>()
        for (c in frags) if (c[4] >= 8f) cands.add(Cand(c[0], c[1], c[4]))
        for (i in frags.indices) for (j in i + 1 until frags.size) {
            val a = frags[i]; val c = frags[j]
            // >2 fragmentos alinhados = linha da quadra, nao anel
            if (kotlin.math.abs(a[1] - c[1]) <= 0.02f &&
                kotlin.math.abs(a[0] - c[0]) in 0.03f..0.14f &&
                frags.count { kotlin.math.abs(it[1] - a[1]) <= 0.02f } <= 2) {
                val n = a[4] + c[4]
                cands.add(Cand((a[0] * a[4] + c[0] * c[4]) / n,
                    (a[1] * a[4] + c[1] * c[4]) / n, n * 1.5f))
            }
        }
        // Score: tamanho + posicao baixa (pes) + continuidade (perto do
        // anel do quadro anterior vence linha de quadra/HUD distante).
        val melhor = cands.maxByOrNull { c ->
            var sc = c.score * (0.6f + c.y)
            val (px, py) = rastreadorEu.previsao()
            if (px >= 0f) {
                val d = kotlin.math.hypot(c.x - px, c.y - py)
                if (d < 0.18f) sc *= 2.5f
            }
            sc
        }
        val (euTx, euTy, euVisto) = rastreadorEu.atualizar(melhor?.x, melhor?.y)
        val eu: FloatArray? = if (euTx >= 0f) floatArrayOf(euTx, euTy) else null
        // Oponente-alvo: CIRCULO DE MARCACAO (info do Fixa: na defesa fica
        // um circulo embaixo do oponente que ele marca; guias: cone verde/
        // elipse do matchup). Prova offline analise/marcacao: elipse
        // vermelha/rosa oca nucleo ~(190-214,0-10,49-80), 68/90 quadros
        // de defesa (76%) com anel certo, 5% FP. Pode haver 2 aneis:
        // alvo = mais perto do meu anel + continuidade do alvo anterior.
        val gw = b.width / 2; val gh = b.height / 2
        val vermelhosCrus = if (eu == null) emptyList() else
            componentes(b) { r, g, bl -> r > 165 && g < 75 && bl < 135 && r > g + 110 && r > bl + 80 }
                .filter { c ->
                    // Preenchimento: anel e oco/fino; bloco cheio (botao/
                    // banner/faixa rosa) rejeita - filtro da prova que o
                    // Kotlin nao tinha portado.
                    val fill = c[4] / maxOf(1f, (c[2] * gw) * (c[3] * gh))
                    c[0] in 0.06f..0.84f && c[1] in 0.324f..0.935f &&
                    c[2] in 0.015f..0.117f && c[3] in 0.009f..0.089f &&
                    c[2] / maxOf(c[3], 0.001f) >= 0.77f && c[4] in 4f..275f &&
                    fill <= 0.62f && !(c[4] * 4f > 500f && fill > 0.33f) &&
                    !(c[0] < 0.225f && c[1] > 0.59f) && // joystick
                    !(c[0] > 0.79f && c[1] > 0.53f) }   // botoes direita
        // Fusao de fragmentos do mesmo anel (pes cortam em arcos):
        // |dy|<=0,067 e |dx|<=0,079, centroide ponderado por area.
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
        // Alvo: com rastro ativo, so candidato perto da previsao conta
        // (outro anel vermelho longe nao rouba o alvo); sem rastro, o
        // mais perto do meu anel.
        val (alvoPx, alvoPy) = rastreadorAlvo.previsao()
        val opCand = if (eu == null) null else if (alvoPx >= 0f)
            vermelhos.filter {
                kotlin.math.hypot(it[0] - alvoPx, it[1] - alvoPy) <= 0.28f
            }.minByOrNull {
                kotlin.math.hypot(it[0] - eu[0], it[1] - eu[1]) +
                0.7f * kotlin.math.hypot(it[0] - alvoPx, it[1] - alvoPy) }
        else vermelhos.minByOrNull {
            kotlin.math.hypot(it[0] - eu[0], it[1] - eu[1]) }
        val (opTx, opTy, opVisto) = rastreadorAlvo.atualizar(opCand?.get(0), opCand?.get(1))
        val op: FloatArray? = if (opTx >= 0f) floatArrayOf(opTx, opTy) else null
        val bolas = componentes(b) { r, g, bl -> r > 210 && g in 100..185 && bl < 80 }
            .filter { it[0] in 0.06f..0.94f && it[1] in 0.10f..0.95f && it[4] in 2f..40f }
        val bola = bolas.maxByOrNull { it[4] }
        val bolaY = bola?.get(1) ?: -1f
        val bolaSubindo = if (bolaY >= 0f) {
            val anterior = bolaYAnterior; bolaYAnterior = bolaY
            anterior != null && anterior - bolaY > 0.045f
        } else { bolaYAnterior = null; false }
        // Icone de bola: disco azul saturado c/ aro branco acima da cabeca
        // de quem tem a bola (prova offline analise/icone-bola: ataque
        // 14/14 quadros seguidos, FP raro; NAO marca oponente e o piscar
        // de vulneravel nao foi provado a 2fps - nao afrouxa a roubada).
        val icones = componentes(b) { r, g, bl -> bl > 100 && bl > r + 50 && g in 40..170 && r < 95 }
            .filter { it[0] in 0.10f..0.84f && it[1] in 0.16f..0.68f &&
                it[2] in 0.010f..0.030f && it[3] in 0.020f..0.065f && it[4] in 12f..110f }
            .filter { c ->
                val cx = (c[0] * b.width).toInt(); val cy = (c[1] * b.height).toInt()
                val rad = c[2] * b.width / 2f + 2f; var hits = 0; var tot = 0
                for (a in 0 until 24) {
                    val x = (cx + rad * kotlin.math.cos(a * Math.PI / 12)).toInt()
                    val y = (cy + rad * kotlin.math.sin(a * Math.PI / 12)).toInt()
                    if (x in 0 until b.width && y in 0 until b.height) {
                        tot++; val cor = b.getPixel(x, y)
                        if (Color.red(cor) > 165 && Color.green(cor) > 165 && Color.blue(cor) > 165) hits++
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

    private fun lerCru(b: Bitmap): LeituraCrua {
        val mascaraHab = mascara(b, CAIXA_HABILIDADE)
        var melhorHab: String? = null
        var melhorScoreHab = 0f
        for (t in templatesHabilidade) {
            val s = dice(mascaraHab, t)
            if (s > melhorScoreHab) { melhorScoreHab = s; melhorHab = t.nome }
        }
        val mascaraCtx = mascara(b, CAIXA_CONTEXTO)
        val scoreAtaque = dice(mascaraCtx, templateAtaque)
        val scoreDefesa = maxOf(
            dice(mascaraCtx, templateDefesa),
            dice(mascara(b, CAIXA_ROUBADA), templateRoubada)
        )
        val scoreCtx = maxOf(scoreAtaque, scoreDefesa)
        val (r, g, bl) = mediaRegiao(b, 830, 330)
        val s = sinaisJanela(b)
        return LeituraCrua(
            habilidade = if (melhorScoreHab >= 0.32f) melhorHab else null,
            scoreHab = melhorScoreHab,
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
            oponenteNesteQuadro = s.oponenteNesteQuadro
        )
    }

    private fun rotacionar(b: Bitmap, graus: Float): Bitmap? = try {
        val m = Matrix().apply { postRotate(graus) }
        Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    } catch (_: Throwable) { null }

    fun ler(b: Bitmap): EstadoJogo {
        if (b.isRecycled || b.width <= 0 || b.height <= 0) return EstadoJogo()
        // Normalizacao: os templates sao de quadro PAISAGEM (2400x1080).
        // Se o quadro veio em retrato (bot iniciado com celular em pe, jogo
        // rotacionado dentro do espelho), tenta as duas rotacoes e fica com
        // a que casar melhor - em vez de nunca detectar nada.
        var crua: LeituraCrua
        if (b.width >= b.height) {
            crua = lerCru(b)
        } else {
            crua = LeituraCrua(null, 0f, null, 0f, false)
            for (graus in floatArrayOf(90f, -90f)) {
                val rot = rotacionar(b, graus) ?: continue
                try {
                    val tentativa = lerCru(rot)
                    if (tentativa.melhorScore > crua.melhorScore) crua = tentativa
                } finally {
                    try { rot.recycle() } catch (_: Throwable) {}
                }
            }
        }

        // Segura a ultima leitura valida por ate 2 quadros indefinidos
        // (roda de habilidades aberta, transicao, rebote).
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

        // Cerebro de entidades: meu anel e azul atacando, vermelho
        // defendendo (a cor vira com o lado da quadra - teste nos videos).
        // Sem contexto, nao da pra dizer quem sou eu: entidades ficam -1.
        val (euX, euY, opX, opY) = if (atacando == null)
            listOf(-1f, -1f, -1f, -1f)
        else listOf(crua.azulX, crua.azulY, crua.vermelhoX, crua.vermelhoY)
        fun perto(x1: Float, y1: Float, x2: Float, y2: Float, raio: Float) =
            x1 >= 0f && x2 >= 0f && kotlin.math.hypot(x1 - x2, y1 - y2) < raio
        val oponentePerto = perto(euX, euY, opX, opY, 0.20f)
        return EstadoJogo(
            comBola = if (atacando == true && crua.iconeBolaX >= 0f)
                perto(euX, euY, crua.iconeBolaX, crua.iconeBolaY, 0.17f) else null,
            atacando = atacando,
            habilidadePrincipal = habilidade,
            moralPassada = if (habilidade == "Passada do Rei" && crua.habilidadePronta) 1300 else null,
            quadroLargura = b.width,
            quadroAltura = b.height,
            scoreHabilidade = crua.scoreHab,
            scoreContexto = crua.scoreCtx,
            habilidadePronta = crua.habilidadePronta,
            bolaSubindo = crua.bolaSubindo,
            atacanteAnimandoArremesso = crua.bolaSubindo,
            // Oponente perto de verdade (centroides) manda; sinal antigo
            // de contagem so como reserva quando nao viu os dois aneis.
            anelPerto = oponentePerto,
            euX = euX, euY = euY, euNesteQuadro = atacando != null && crua.euNesteQuadro,
            oponenteX = opX, oponenteY = opY,
            oponenteNesteQuadro = atacando != null && crua.oponenteNesteQuadro,
            bolaX = crua.bolaX, bolaY = crua.bolaY,
            oponentePerto = oponentePerto,
            bolaPertoDeMim = perto(euX, euY, crua.bolaX, crua.bolaY, 0.16f),
            iconeBolaX = crua.iconeBolaX, iconeBolaY = crua.iconeBolaY,
            euComBola = perto(euX, euY, crua.iconeBolaX, crua.iconeBolaY, 0.17f),
            companheiroComBola = crua.iconeBolaX >= 0f &&
                !perto(euX, euY, crua.iconeBolaX, crua.iconeBolaY, 0.17f)
        )
    }
}
