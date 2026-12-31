package br.fixa.dunkbot

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Dataset da sessao (prova modelo-leve: falta quadros de varias quadras
 * rotulados pra treinar CNN de verdade). O app salva uma AMOSTRA leve de
 * quadros em partida (1 a cada ~3s, 600x270 JPEG, teto de [MAX_QUADROS])
 * com um indice .csv do que o bot enxergou em cada um. Ao gerar o
 * relatorio, os quadros vao junto num .zip em Downloads, prontos pro
 * Fixa mandar pra mano rotular (anel/marcacao/icone/jogadores).
 */
object QuadrosSessao {
    private const val MAX_QUADROS = 90
    private const val INTERVALO_MS = 3000L
    // Entradas do modelo sombra: 384x180 JPEG ~20KB; teto 200 =
    // ~4MB no zip, sem estourar armazenamento nem o envio do Fixa.
    const val MAX_ENTRADAS_MODELO = 200
    private var ultimoSalvoMs = 0L
    private var contador = 0
    private var contadorEntradas = 0
    @Volatile var totalSalvos = 0
        private set
    @Volatile var totalEntradasModelo = 0
        private set

    private fun pasta(contexto: Context) = File(contexto.filesDir, "quadros-sessao")

    /** Nova sessao: limpa quadros da anterior (so a ultima partida fica). */
    fun iniciar(contexto: Context) {
        try {
            pasta(contexto).deleteRecursively()
            pasta(contexto).mkdirs()
        } catch (_: Throwable) {}
        ultimoSalvoMs = 0L; contador = 0; totalSalvos = 0
        contadorEntradas = 0; totalEntradasModelo = 0
    }

    /**
     * Salva o quadro EXATO de entrada de uma inferencia do modelo
     * (384x180, o mesmo bitmap que virou tensor) como
     * modelo-entrada-NNNN.jpg na pasta da sessao (vai no mesmo zip).
     * Retorna o nome do arquivo, ou null se bateu o teto (quem chama
     * recicla o bitmap). Com o nome, reciclar e responsabilidade
     * daqui (compressao em outra thread, fora do laco).
     */
    fun salvarEntradaModelo(contexto: Context, entrada: Bitmap): String? {
        synchronized(travaArquivo) {
            if (contadorEntradas >= MAX_ENTRADAS_MODELO) return null
            contadorEntradas++
        }
        val nome = "modelo-entrada-%04d.jpg".format(contadorEntradas)
        val numero = contadorEntradas
        val dir = pasta(contexto)
        Thread {
            try {
                synchronized(travaArquivo) {
                    dir.mkdirs()
                    FileOutputStream(File(dir, nome)).use {
                        entrada.compress(Bitmap.CompressFormat.JPEG, 80, it)
                    }
                    if (numero > totalEntradasModelo) totalEntradasModelo = numero
                }
            } catch (_: Throwable) {
            } finally {
                try { entrada.recycle() } catch (_: Throwable) {}
            }
        }.start()
        return nome
    }

    /**
     * Oferece um quadro; salva so se passou o intervalo e nao bateu o teto.
     * Chamar so com portao de partida aberto (quadro de menu nao vira dataset).
     */
    private val travaArquivo = Any()

    /**
     * [larguraUtil] < quadro.width quando a captura tem padding.
     * A copia reduzida e feita na hora (o bitmap da captura e
     * reutilizado no proximo quadro), mas comprimir/gravar roda em
     * outra thread: JPEG no laco de leitura era um pico de dezenas
     * de ms a cada 3s bem no meio da partida.
     */
    fun oferecer(contexto: Context, quadro: Bitmap, larguraUtil: Int,
                 modo: ModoBot, estado: EstadoJogo, decisao: Decisao) {
        val agora = System.currentTimeMillis()
        if (agora - ultimoSalvoMs < INTERVALO_MS || contador >= MAX_QUADROS) return
        if (quadro.isRecycled || larguraUtil <= 0 || quadro.height <= 0) return
        ultimoSalvoMs = agora
        try {
            contador++
            val nome = "quadro-%03d.jpg".format(contador)
            val numero = contador
            // Metade da captura (600x270): leve pra mandar, suficiente pra rotular.
            val recorte = if (larguraUtil < quadro.width)
                Bitmap.createBitmap(quadro, 0, 0, larguraUtil, quadro.height) else quadro
            val pequeno = Bitmap.createScaledBitmap(
                recorte, maxOf(1, larguraUtil / 2), maxOf(1, quadro.height / 2), true)
            if (recorte !== quadro && recorte !== pequeno)
                try { recorte.recycle() } catch (_: Throwable) {}
            val ctx = when (estado.atacando) { true -> "ATAQUE"; false -> "DEFESA"; null -> "SEM_LEITURA" }
            fun pos(x: Float, y: Float) = if (x < 0f) "" else "%.3f;%.3f".format(x, y)
            // Modelo sombra (v30): deteccoes mais recentes junto do
            // quadro salvo, com idade - rotular depois compara direto.
            val sombra = ModeloSombra.ultimo
            val modeloTxt = if (sombra == null) "modelo=sem-inferencia" else
                "modeloMs=%.0f;modeloIdadeMs=%d;modeloEntrada=%s;modelo=%s".format(
                    sombra.ms, agora - sombra.quandoMs,
                    sombra.entradaNome ?: "sem-salvar(teto)",
                    ModeloSombra.formatarDeteccoes(sombra))
            val linha = "$nome;${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(agora))};" +
                "$modo;$ctx;eu=${pos(estado.euX, estado.euY)};" +
                "euVisto=${estado.euNesteQuadro};oponente=${pos(estado.oponenteX, estado.oponenteY)};" +
                "oponenteVisto=${estado.oponenteNesteQuadro};iconeBola=${pos(estado.iconeBolaX, estado.iconeBolaY)};" +
                "decisao=${decisao.acao};$modeloTxt\n"
            val dir = pasta(contexto)
            Thread {
                try {
                    synchronized(travaArquivo) {
                        dir.mkdirs()
                        FileOutputStream(File(dir, nome)).use {
                            pequeno.compress(Bitmap.CompressFormat.JPEG, 70, it)
                        }
                        val indice = File(dir, "indice.csv")
                        if (!indice.exists()) indice.writeText(
                            "arquivo;hora;modo;contexto;eu;euVisto;oponente;oponenteVisto;iconeBola;decisao;modeloMs;modeloIdadeMs;modeloEntrada;modelo\n")
                        indice.appendText(linha)
                        totalSalvos = numero
                    }
                } catch (_: Throwable) {
                } finally {
                    try { pequeno.recycle() } catch (_: Throwable) {}
                }
            }.start()
        } catch (_: Throwable) { /* dataset nunca derruba o bot */ }
    }

    /**
     * Empacota quadros+indice num .zip em Downloads e devolve a Uri
     * (null se nao ha quadro salvo). Mesmo caminho do relatorio.
     */
    fun exportarZip(contexto: Context): Uri? {
        val dir = pasta(contexto)
        val arquivos = dir.listFiles()?.filter { it.isFile && it.length() > 0 }
            ?.sortedBy { it.name } ?: return null
        if (arquivos.none { it.name.endsWith(".jpg") }) return null
        val nome = "quadros-dunkbot-" +
            SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val valores = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, nome)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contexto.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: return null
                val saida = contexto.contentResolver.openOutputStream(uri) ?: return null
                ZipOutputStream(saida).use { zip ->
                    for (f in arquivos) {
                        zip.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                uri
            } else {
                val arquivo = File(contexto.getExternalFilesDir(null), nome)
                ZipOutputStream(FileOutputStream(arquivo)).use { zip ->
                    for (f in arquivos) {
                        zip.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                Uri.fromFile(arquivo)
            }
        } catch (_: Throwable) { null }
    }

    /** Compartilhar relatorio + zip de quadros juntos (2 arquivos). */
    fun intentCompartilharTudo(relatorio: Uri, quadros: Uri?): Intent {
        if (quadros == null) return RelatorioSessao.intentCompartilhar(relatorio)
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(relatorio, quadros))
            putExtra(Intent.EXTRA_SUBJECT, "Relatorio + quadros da sessao DunkBot")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
