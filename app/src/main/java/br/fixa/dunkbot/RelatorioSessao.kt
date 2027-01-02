package br.fixa.dunkbot

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * RELATORIO DE SESSAO (ideia do Fixa): ele joga a partida e no final gera
 * um arquivo .md pra baixar/mandar pra mano analisar: por que deu comando
 * mas nao fez a acao, por que anda so pros lados, o que detecta e o que
 * nao detecta.
 *
 * Log leve: buffer em memoria (linhas de texto), contadores simples,
 * amostragem de quadro (1 linha a cada ~0,5s ou quando algo muda) e
 * TODA acao disparada registrada. Nada de escrita em disco no laco;
 * o arquivo so e gerado quando o Fixa toca em "Gerar relatorio".
 */
object RelatorioSessao {
    private val trava = Any()
    private val linhas = StringBuilder()
    private var inicioMs = 0L
    private var ultimoLogQuadroMs = 0L
    private var ultimaAssinatura = 0

    // Velocidade do laco (v27): tempo por quadro captura/deteccao/total
    // e intervalo entre quadros (fps real). Media + pior + histograma
    // do total pra p95 aproximado. E ISSO que diz se a deteccao esta
    // em dezenas de ms no Redmi de verdade.
    private var somaCapturaMs = 0.0; private var somaDeteccaoMs = 0.0
    private var somaTotalMs = 0.0; private var piorTotalMs = 0f
    private var piorDeteccaoMs = 0f
    private var somaIntervaloMs = 0.0; private var intervalos = 0L
    private var quadrosMedidos = 0L // denominador das medias de ms
    private val histTotal = LongArray(7) // <10,10-20,20-33,33-50,50-80,80-120,120+ ms

    // Contadores do resumo
    private var quadros = 0L
    private var quadrosComAnel = 0L
    private var quadrosComOponente = 0L
    private var quadrosComIconeBola = 0L
    private var quadrosPortaoAberto = 0L
    private var quadrosAtaque = 0L
    private var quadrosDefesa = 0L
    private var quadrosSemLeitura = 0L
    private var periodosSemQuadro = 0L
    private var msSemQuadro = 0L
    private var inicioSemQuadroMs = 0L
    private val acoesPorTipo = mutableMapOf<String, Int>()
    private val decisoesPorTipo = mutableMapOf<String, Int>()
    private var toquesDisparados = 0L
    private var gestosOk = 0L
    private var gestosCancelados = 0L
    private var gestosObsoletos = 0L // callback de gesto ja substituido
    private var gestosRecusados = 0L
    private var modoInicial = "-"
    @Volatile private var modoAtual: ModoBot = ModoBot.AUTOMATICO

    /** Contadores separados por modo: Fixa testa os dois na MESMA partida. */
    private class StatsModo {
        var quadros = 0L; var comAnel = 0L; var comOponente = 0L
        var comIconeBola = 0L; var portaoAberto = 0L
        var ataque = 0L; var defesa = 0L; var semLeitura = 0L
        var somaTotalMs = 0.0; var piorTotalMs = 0f; var somaIntervaloMs = 0.0; var intervalos = 0L
        var toques = 0L; var gestosOk = 0L; var gestosCancelados = 0L; var gestosRecusados = 0L
        val acoes = mutableMapOf<String, Int>()
        val decisoes = mutableMapOf<String, Int>()
    }
    private val porModo = mutableMapOf<ModoBot, StatsModo>()
    private fun stats(modo: ModoBot) = porModo.getOrPut(modo) { StatsModo() }
    @Volatile var temSessao = false
        private set

    private fun relogio(agora: Long): String {
        val s = if (inicioMs == 0L) 0 else (agora - inicioMs) / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    fun iniciar(modo: ModoBot) {
        synchronized(trava) {
            linhas.setLength(0)
            inicioMs = System.currentTimeMillis()
            ultimoLogQuadroMs = 0; ultimaAssinatura = 0
            somaCapturaMs = 0.0; somaDeteccaoMs = 0.0; somaTotalMs = 0.0
            piorTotalMs = 0f; piorDeteccaoMs = 0f
            somaIntervaloMs = 0.0; intervalos = 0; quadrosMedidos = 0; histTotal.fill(0)
            quadros = 0; quadrosComAnel = 0; quadrosComOponente = 0
            quadrosComIconeBola = 0; quadrosPortaoAberto = 0
            quadrosAtaque = 0; quadrosDefesa = 0; quadrosSemLeitura = 0
            periodosSemQuadro = 0; msSemQuadro = 0; inicioSemQuadroMs = 0
            acoesPorTipo.clear(); decisoesPorTipo.clear()
            toquesDisparados = 0; gestosOk = 0; gestosCancelados = 0; gestosRecusados = 0; gestosObsoletos = 0
            modoInicial = modo.name; modoAtual = modo; porModo.clear()
            temSessao = true
            linhas.appendLine("[00:00] SESSAO INICIADA modo=$modo")
        }
    }

    /** Troca de modo no meio da partida, com horario na linha do tempo. */
    fun trocaModo(novo: ModoBot) {
        synchronized(trava) {
            val antigo = modoAtual; modoAtual = novo
            if (!temSessao) return
            linhas.appendLine("[${relogio(System.currentTimeMillis())}] " +
                "=== TROCA DE MODO: $antigo -> $novo ===")
        }
    }

    fun evento(texto: String) {
        synchronized(trava) {
            if (!temSessao) return
            linhas.appendLine("[${relogio(System.currentTimeMillis())}] $texto")
        }
    }

    /**
     * Um quadro lido. Contadores sempre; linha no log amostrada
     * (a cada 500ms ou quando a assinatura muda: contexto/portao/anel/acao).
     */
    fun quadro(modo: ModoBot, estado: EstadoJogo, decisao: Decisao,
               podeClicar: Boolean, movDx: Float, movDy: Float,
               capturaMs: Float = -1f, deteccaoMs: Float = -1f,
               totalMs: Float = -1f, intervaloMs: Float = -1f) {
        val agora = System.currentTimeMillis()
        synchronized(trava) {
            if (!temSessao) return
            if (inicioSemQuadroMs > 0) {
                msSemQuadro += agora - inicioSemQuadroMs
                inicioSemQuadroMs = 0
                linhas.appendLine("[${relogio(agora)}] QUADRO VOLTOU")
            }
            quadros++
            if (estado.euX >= 0f) quadrosComAnel++
            if (estado.oponenteX >= 0f) quadrosComOponente++
            if (estado.iconeBolaX >= 0f) quadrosComIconeBola++
            if (PortaoPartida.aberto) quadrosPortaoAberto++
            when (estado.atacando) {
                true -> quadrosAtaque++; false -> quadrosDefesa++; null -> quadrosSemLeitura++
            }
            decisoesPorTipo[decisao.acao.name] = (decisoesPorTipo[decisao.acao.name] ?: 0) + 1
            modoAtual = modo
            val st = stats(modo)
            st.quadros++
            if (estado.euX >= 0f) st.comAnel++
            if (estado.oponenteX >= 0f) st.comOponente++
            if (estado.iconeBolaX >= 0f) st.comIconeBola++
            if (PortaoPartida.aberto) st.portaoAberto++
            when (estado.atacando) {
                true -> st.ataque++; false -> st.defesa++; null -> st.semLeitura++
            }
            st.decisoes[decisao.acao.name] = (st.decisoes[decisao.acao.name] ?: 0) + 1
            if (totalMs >= 0f && capturaMs >= 0f && deteccaoMs >= 0f) {
                quadrosMedidos++
                somaCapturaMs += capturaMs; somaDeteccaoMs += deteccaoMs
                somaTotalMs += totalMs
                if (totalMs > piorTotalMs) piorTotalMs = totalMs
                if (deteccaoMs > piorDeteccaoMs) piorDeteccaoMs = deteccaoMs
                histTotal[when {
                    totalMs < 10f -> 0; totalMs < 20f -> 1; totalMs < 33f -> 2
                    totalMs < 50f -> 3; totalMs < 80f -> 4; totalMs < 120f -> 5
                    else -> 6
                }]++
                st.somaTotalMs += totalMs
                if (totalMs > st.piorTotalMs) st.piorTotalMs = totalMs
            }
            if (intervaloMs > 0f) {
                somaIntervaloMs += intervaloMs; intervalos++
                st.somaIntervaloMs += intervaloMs; st.intervalos++
            }

            val ctx = when (estado.atacando) { true -> "ATAQUE"; false -> "DEFESA"; null -> "SEM_LEITURA" }
            // Assinatura sem alocar String a cada quadro (laco rapido).
            var assinatura = modo.ordinal * 31 + decisao.acao.ordinal
            assinatura = assinatura * 31 + (estado.atacando?.let { if (it) 1 else 0 } ?: 2)
            if (PortaoPartida.aberto) assinatura += 1000
            if (estado.euX >= 0f) assinatura += 2000
            if (estado.oponentePerto) assinatura += 4000
            if (estado.euComBola) assinatura += 8000
            if (agora - ultimoLogQuadroMs >= 500 || assinatura != ultimaAssinatura) {
                ultimoLogQuadroMs = agora; ultimaAssinatura = assinatura
                fun pos(x: Float, y: Float) =
                    if (x < 0f) "nao-vi" else "(%.2f,%.2f)".format(x, y)
                // BUG v30 corrigido: o .format() pegava so o ultimo
                // pedaco da concatenacao - joystick saia "(%.2f,%.2f)"
                // literal e capt/det recebiam movDx/movDy (ms negativos
                // no log). Agora a linha inteira e formatada de uma vez
                // e ms nunca sai negativo.
                linhas.appendLine(
                    ("[${relogio(agora)}] modo=$modo ctx=$ctx " +
                    "portao=${if (PortaoPartida.aberto) "ABERTO" else "fechado"} podeClicar=$podeClicar " +
                    "portaoPontos=${PortaoPartida.pontos(estado)} placarBranco=%.2f direitaBranco=%.2f " +
                    "hab=${estado.habilidadePrincipal ?: "-"} scores hab=%.2f ctx=%.2f " +
                    "eu=${pos(estado.euX, estado.euY)}${if (estado.euX >= 0f && !estado.euNesteQuadro) "~rastreado" else ""} " +
                    "oponente=${pos(estado.oponenteX, estado.oponenteY)}${if (estado.oponenteX >= 0f && !estado.oponenteNesteQuadro) "~rastreado" else ""}" +
                    (if (estado.oponentePerto) " PERTO" else "") +
                    " iconeBola=${pos(estado.iconeBolaX, estado.iconeBolaY)}" +
                    (if (estado.euComBola) " EU-COM-BOLA" else if (estado.companheiroComBola) " companheiro-com-bola" else "") +
                    " bolaSubindo=${estado.bolaSubindo} moral=${estado.moralPassada ?: -1} " +
                    "decisao=${decisao.acao} motivo=\"${decisao.motivo.replace("%", "%%")}\" " +
                    "joystick=(%.2f,%.2f) alvo=${Comportamento.nomeFase()} gesto=${ToqueService.estadoGesto()} " +
                    "ms capt=%.1f det=%.1f total=%.1f intervalo=%s")
                        .format(estado.placarBranco, estado.direitaBranco,
                            estado.scoreHabilidade, estado.scoreContexto,
                            movDx, movDy,
                            capturaMs.coerceAtLeast(0f), deteccaoMs.coerceAtLeast(0f),
                            totalMs.coerceAtLeast(0f),
                            if (intervaloMs > 0f) "%.1f".format(intervaloMs) else "-"))
            }
        }
    }

    /** Acao realmente disparada (sequencia de toques), com coordenadas. */
    fun acaoDisparada(modo: ModoBot, acao: Acao, motivo: String, pontos: List<Pair<Float, Float>>, latenciaMs: Long = -1) {
        synchronized(trava) {
            if (!temSessao) return
            acoesPorTipo[acao.name] = (acoesPorTipo[acao.name] ?: 0) + 1
            toquesDisparados += pontos.size
            val st = stats(modo)
            st.acoes[acao.name] = (st.acoes[acao.name] ?: 0) + 1
            st.toques += pontos.size
            val coords = pontos.joinToString(" ") { "(%.0f,%.0f)".format(it.first, it.second) }
            linhas.appendLine(
                "[${relogio(System.currentTimeMillis())}] ACAO modo=$modo $acao motivo=\"$motivo\" toques=${pontos.size} latenciaDeteccaoAcaoMs=$latenciaMs coordsPx=$coords")
        }
    }

    /**
     * Uma inferencia do modelo sombra (v31): classe, x, y, confianca
     * de cada deteccao + ms. Toda inferencia entra (ritmo dela ja e
     * baixo); e o dado pra julgar se o modelo ajuda na tela do Fixa.
     */
    fun modeloSombra(resultado: ModeloSombra.Resultado) {
        synchronized(trava) {
            if (!temSessao) return
            linhas.appendLine(
                "[${relogio(System.currentTimeMillis())}] MODELO-SOMBRA " +
                "entrada=${resultado.entradaNome ?: "sem-salvar(teto)"} " +
                "ms=%.0f %s".format(resultado.ms, ModeloSombra.formatarDeteccoes(resultado)))
        }
    }

    /** Resultado de gesto do ToqueService (ok/cancelado/recusado). */
    fun gesto(resultado: String) {
        synchronized(trava) {
            if (!temSessao) return
            val st = stats(modoAtual)
            when (resultado) {
                "ok" -> { gestosOk++; st.gestosOk++ }
                "cancelado" -> { gestosCancelados++; st.gestosCancelados++ }
                "recusado" -> { gestosRecusados++; st.gestosRecusados++ }
                "cancelado-obsoleto" -> gestosObsoletos++
            }
        }
    }

    /** Captura parou de entregar quadro (chamar 1x por periodo). */
    fun semQuadro(causa: String) {
        synchronized(trava) {
            if (!temSessao || inicioSemQuadroMs > 0) return
            inicioSemQuadroMs = System.currentTimeMillis()
            periodosSemQuadro++
            linhas.appendLine("[${relogio(inicioSemQuadroMs)}] SEM QUADRO: $causa")
        }
    }

    /**
     * Ao apertar PARAR: grava o relatorio num arquivo interno do app.
     * Assim o log da partida sobrevive mesmo se o processo morrer antes
     * de o Fixa gerar/compartilhar na tela do app.
     */
    fun persistirAoParar(contexto: Context) {
        try {
            if (!temSessao) return
            File(contexto.filesDir, "ultima-sessao.md")
                .writeText(gerarTexto(), Charsets.UTF_8)
        } catch (_: Throwable) {}
    }

    /** Sessao salva em arquivo (ultimo PARAR), se houver. */
    fun textoSalvo(contexto: Context): String? = try {
        val f = File(contexto.filesDir, "ultima-sessao.md")
        if (f.exists() && f.length() > 0) f.readText(Charsets.UTF_8) else null
    } catch (_: Throwable) { null }

    fun gerarTexto(): String {
        synchronized(trava) {
            val agora = System.currentTimeMillis()
            val duracaoS = if (inicioMs == 0L) 0 else (agora - inicioMs) / 1000
            var semQuadroTotal = msSemQuadro
            if (inicioSemQuadroMs > 0) semQuadroTotal += agora - inicioSemQuadroMs
            fun pct(parte: Long) = if (quadros == 0L) "0%" else "%.1f%%".format(parte * 100.0 / quadros)
            val sb = StringBuilder()
            sb.appendLine("# Relatorio de sessao - DunkBot Treino")
            sb.appendLine()
            sb.appendLine("- Data: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale("pt", "BR")).format(Date(agora)))
            sb.appendLine("- Duracao da sessao: ${duracaoS / 60}min ${duracaoS % 60}s (modo inicial: $modoInicial)")
            sb.appendLine("- Quadros lidos: $quadros")
            sb.appendLine()
            sb.appendLine("## Resumo - o que ele detectou")
            sb.appendLine("- Meu anel visto/rastreado: $quadrosComAnel quadros (${pct(quadrosComAnel)})")
            sb.appendLine("- Oponente visto/rastreado: $quadrosComOponente quadros (${pct(quadrosComOponente)})")
            sb.appendLine("- Quadros da sessao salvos p/ dataset: ${QuadrosSessao.totalSalvos} (zip junto do relatorio)")
            sb.appendLine("- Icone de bola visto: $quadrosComIconeBola quadros (${pct(quadrosComIconeBola)})")
            sb.appendLine("- Portao de partida aberto: $quadrosPortaoAberto quadros (${pct(quadrosPortaoAberto)})")
            sb.appendLine("- Contexto: ataque $quadrosAtaque, defesa $quadrosDefesa, sem leitura $quadrosSemLeitura")
            sb.appendLine("- Periodos sem quadro: $periodosSemQuadro, tempo total sem percepcao: ${semQuadroTotal / 1000}s")
            sb.appendLine()
            sb.appendLine("## Velocidade do laco de leitura (captura+deteccao+decisao)")
            if (quadrosMedidos > 0 && somaTotalMs > 0) {
                val fpsReal = if (intervalos > 0) 1000.0 / (somaIntervaloMs / intervalos) else 0.0
                // p95 aproximado pelo histograma do tempo total.
                val limites = listOf("10", "20", "33", "50", "80", "120", "120+")
                var acumulado = 0L; var p95 = "120+"
                for (i in histTotal.indices) {
                    acumulado += histTotal[i]
                    if (acumulado >= quadrosMedidos * 0.95) { p95 = limites[i]; break }
                }
                sb.appendLine("- FPS real medio do laco: %.1f (intervalo medio %.1fms entre quadros)"
                    .format(fpsReal, if (intervalos > 0) somaIntervaloMs / intervalos else 0.0))
                sb.appendLine("- Tempo medio por quadro: captura %.1fms + deteccao %.1fms = total %.1fms (em $quadrosMedidos quadros medidos)"
                    .format(somaCapturaMs / quadrosMedidos, somaDeteccaoMs / quadrosMedidos, somaTotalMs / quadrosMedidos))
                sb.appendLine("- Pior quadro: total %.1fms, deteccao %.1fms; p95 do total <= %sms"
                    .format(piorTotalMs, piorDeteccaoMs, p95))
                sb.appendLine("- Histograma do total: <10ms=${histTotal[0]}, 10-20=${histTotal[1]}, " +
                    "20-33=${histTotal[2]}, 33-50=${histTotal[3]}, 50-80=${histTotal[4]}, " +
                    "80-120=${histTotal[5]}, 120+=${histTotal[6]}")
                sb.appendLine("- Alvo: deteccao em dezenas de ms; se a media passar de ~50ms, " +
                    "o drible ja mudou antes da decisao.")
            } else {
                sb.appendLine("- Sem quadros medidos nesta sessao.")
            }
            sb.appendLine()
            sb.appendLine("## Modelo integrado a decisao (par int8 + decode C; incerteza = nao age)")
            for (linha in ModeloSombra.resumoRelatorio()) sb.appendLine(linha)
            sb.appendLine()
            sb.appendLine("## Resumo - o que ele decidiu e fez")
            sb.appendLine("- Decisoes por tipo: " +
                (if (decisoesPorTipo.isEmpty()) "nenhuma"
                 else decisoesPorTipo.entries.sortedByDescending { it.value }
                     .joinToString(", ") { "${it.key}=${it.value}" }))
            sb.appendLine("- Acoes disparadas por tipo: " +
                (if (acoesPorTipo.isEmpty()) "nenhuma (nunca clicou)"
                 else acoesPorTipo.entries.sortedByDescending { it.value }
                     .joinToString(", ") { "${it.key}=${it.value}" }))
            sb.appendLine("- Toques disparados: $toquesDisparados")
            sb.appendLine("- Gestos: ok=$gestosOk cancelado=$gestosCancelados recusado=$gestosRecusados " +
                "cancelado-obsoleto=$gestosObsoletos (callback de segmento ja substituido, ignorado)")
            for (modo in ModoBot.values()) {
                val st = porModo[modo] ?: continue
                if (st.quadros == 0L && st.toques == 0L) continue
                fun pctM(parte: Long) =
                    if (st.quadros == 0L) "0%" else "%.1f%%".format(parte * 100.0 / st.quadros)
                sb.appendLine()
                sb.appendLine("## Resumo modo $modo")
                sb.appendLine("- Quadros neste modo: ${st.quadros} (ataque ${st.ataque}, defesa ${st.defesa}, sem leitura ${st.semLeitura})")
                sb.appendLine("- Meu anel visto: ${st.comAnel} (${pctM(st.comAnel)}), oponente: ${st.comOponente} (${pctM(st.comOponente)}), icone de bola: ${st.comIconeBola} (${pctM(st.comIconeBola)})")
                sb.appendLine("- Portao aberto: ${st.portaoAberto} (${pctM(st.portaoAberto)})")
                if (st.quadros > 0 && st.somaTotalMs > 0) {
                    val fpsM = if (st.intervalos > 0) 1000.0 / (st.somaIntervaloMs / st.intervalos) else 0.0
                    sb.appendLine("- Velocidade neste modo: fps real %.1f, total medio %.1fms/quadro, pior %.1fms"
                        .format(fpsM, st.somaTotalMs / st.quadros, st.piorTotalMs))
                }
                sb.appendLine("- Decisoes: " + (if (st.decisoes.isEmpty()) "nenhuma" else
                    st.decisoes.entries.sortedByDescending { it.value }
                        .joinToString(", ") { "${it.key}=${it.value}" }))
                sb.appendLine("- Acoes disparadas: " + (if (st.acoes.isEmpty()) "nenhuma" else
                    st.acoes.entries.sortedByDescending { it.value }
                        .joinToString(", ") { "${it.key}=${it.value}" }))
                sb.appendLine("- Toques: ${st.toques}; gestos ok=${st.gestosOk} cancelado=${st.gestosCancelados} recusado=${st.gestosRecusados}")
            }
            sb.appendLine()
            sb.appendLine("## Linha do tempo (amostra de quadros + todas as acoes)")
            sb.appendLine("```")
            sb.append(linhas)
            sb.appendLine("```")
            return sb.toString()
        }
    }

    /**
     * Salva o relatorio em Downloads (MediaStore, sem permissao extra no
     * Android 10+) e devolve a Uri pra compartilhar. Fallback: pasta do app.
     */
    fun salvar(contexto: Context): Uri? {
        val texto = if (temSessao) gerarTexto() else textoSalvo(contexto) ?: return null
        val nome = "relatorio-dunkbot-" +
            SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".md"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val valores = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, nome)
                    put(MediaStore.Downloads.MIME_TYPE, "text/markdown")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contexto.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: return null
                contexto.contentResolver.openOutputStream(uri)?.use {
                    it.write(texto.toByteArray(Charsets.UTF_8))
                } ?: return null
                uri
            } else {
                val arquivo = File(contexto.getExternalFilesDir(null), nome)
                arquivo.writeText(texto, Charsets.UTF_8)
                Uri.fromFile(arquivo)
            }
        } catch (_: Throwable) { null }
    }

    /** Intent de compartilhar o arquivo gerado (WhatsApp, Drive, etc.). */
    fun intentCompartilhar(uri: Uri): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Relatorio de sessao DunkBot")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
