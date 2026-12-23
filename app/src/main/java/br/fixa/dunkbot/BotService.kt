package br.fixa.dunkbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Servico do bot de TREINO contra bot:
 * captura de tela com permissao (MediaProjection) -> leitura -> decisao -> toque.
 * Overlay sempre visivel com a decisao e botao PARAR. Nada escondido.
 */
class BotService : Service() {
    companion object {
        const val EXTRA_RESULTADO = "resultado"
        const val EXTRA_DADOS = "dados"
        @Volatile var rodando = false
    }

    private var projecao: MediaProjection? = null
    private var telaVirtual: VirtualDisplay? = null
    private var leitor: ImageReader? = null
    private var janela: WindowManager? = null
    private var overlay: LinearLayout? = null
    private var textoDecisao: TextView? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var ativo = false
    private var largura = 2400
    private var altura = 1080
    private var ultimoToque = 0L
    private var ultimoFlipDirecao = 0L
    private var proximoFlipMs = 600L      // varia a cada troca de lado
    private var proximoCooldownMs = 900L  // varia a cada combo
    private var defesaParaDireita = true // alterna o deslize lateral na defesa
    // Ultima direcao de movimento: mantida mesmo sem quadro novo ou em erro
    // de leitura - o personagem nunca fica parado (punicao por inatividade).
    @Volatile private var ultimoMovDx = 0.6f
    @Volatile private var ultimoMovDy = 0f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultado = intent?.getIntExtra(EXTRA_RESULTADO, 0) ?: 0
        @Suppress("DEPRECATION")
        val dados = intent?.getParcelableExtra<Intent>(EXTRA_DADOS)
        if (dados == null) { stopSelf(); return START_NOT_STICKY }

        startForeground(1, notificacao())
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projecao = mpm.getMediaProjection(resultado, dados)

        val metricas = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metricas)
        largura = metricas.widthPixels; altura = metricas.heightPixels
        // Em paisagem o jogo roda 2400x1080 no Redmi do Fixa.
        if (altura > largura) { val t = largura; largura = altura; altura = t }

        leitor = ImageReader.newInstance(largura, altura, PixelFormat.RGBA_8888, 2)
        telaVirtual = projecao?.createVirtualDisplay(
            "DunkBotTreino", largura, altura, metricas.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, leitor?.surface, null, null
        )
        mostrarOverlay()
        LeitorTela.reiniciar()
        ativo = true; rodando = true
        executor.execute { laco() }
        return START_NOT_STICKY
    }

    private fun laco() {
        while (ativo) {
            try {
                val imagem = leitor?.acquireLatestImage()
                if (imagem != null) {
                    val plano = imagem.planes[0]
                    val buffer = plano.buffer
                    val larguraReal = largura + (plano.rowStride - plano.pixelStride * largura) / plano.pixelStride
                    val bitmap = Bitmap.createBitmap(larguraReal, altura, Bitmap.Config.ARGB_8888)
                    bitmap.copyPixelsFromBuffer(buffer)
                    imagem.close()
                    val quadro = if (larguraReal != largura)
                        Bitmap.createBitmap(bitmap, 0, 0, largura, altura) else bitmap

                    val estado = LeitorTela.ler(quadro)
                    val decisao = MotorDecisao.decidir(estado)
                    val ctx = when (estado.atacando) { true -> "ATAQUE"; false -> "DEFESA"; null -> "?" }
                    val hab = estado.habilidadePrincipal ?: "-"
                    handler.post { textoDecisao?.text = "TREINO $ctx | $hab: ${decisao.acao}\n${decisao.motivo}" }

                    val agora = System.currentTimeMillis()
                    val toques = ToqueService.instancia
                    // Deslize lateral alterna em intervalo variado (450-900ms),
                    // nao num relogio mecanico - ritmo de player real.
                    if ((decisao.acao == Acao.DEFENDER_POSICAO ||
                            decisao.acao == Acao.AGUARDAR_LEITURA ||
                            decisao.acao == Acao.CONCENTRADO_3) &&
                        agora - ultimoFlipDirecao > proximoFlipMs) {
                        ultimoFlipDirecao = agora
                        proximoFlipMs = kotlin.random.Random.nextLong(450L, 901L)
                        defesaParaDireita = !defesaParaDireita
                    }
                    // Movimento QUASE CONSTANTE (v3): dedo segurado no joystick
                    // sem soltar entre ciclos (continueStroke no ToqueService).
                    // Aqui so atualizamos a direcao a cada ciclo, em TODA acao,
                    // inclusive esperando leitura. Nunca parado: o jogo pune
                    // inatividade/queda. Raio ~9% da largura da tela.
                    val mov = Botoes.movimento(decisao.acao, defesaParaDireita)
                    if (mov != null) { ultimoMovDx = mov.dx; ultimoMovDy = mov.dy }
                    val raio = largura * 0.09f
                    toques?.manterJoystick(ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)

                    // Toques de botao/combo com tempo variando leve (cooldown
                    // 800-1150ms e esperas +-25%): nada de padrao igualzinho.
                    if (agora - ultimoToque > proximoCooldownMs) {
                        val seq = Botoes.sequencia(decisao.acao)
                        if (seq.isNotEmpty() && toques != null) {
                            ultimoToque = agora
                            proximoCooldownMs = kotlin.random.Random.nextLong(800L, 1151L)
                            // Solta o joystick so pra tocar nos botoes...
                            toques.pausarJoystickParaBotao()
                            for ((ponto, espera) in seq) {
                                val (x, y) = ponto.px(largura, altura)
                                toques.tocar(x, y)
                                val esperaHumana = (espera *
                                    kotlin.random.Random.nextDouble(0.8, 1.25)).toLong()
                                Thread.sleep(esperaHumana)
                                if (!ativo) break
                            }
                            // ...e volta pro joystick na hora, se mexendo.
                            if (ativo) toques.manterJoystick(
                                ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)
                        }
                    }
                } else {
                    // Sem quadro novo: mantem o dedo segurado na ultima direcao.
                    val raio = largura * 0.09f
                    ToqueService.instancia?.manterJoystick(
                        ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)
                }
                Thread.sleep(120) // ~8 leituras/s: leve pro Helio G99 Ultra
            } catch (e: Exception) {
                handler.post { textoDecisao?.text = "TREINO: erro de leitura (${e.javaClass.simpleName})" }
                // Mesmo com erro de leitura, o dedo continua segurado se
                // mexendo (a cadeia de segmentos roda no ToqueService).
                val raio = largura * 0.09f
                ToqueService.instancia?.manterJoystick(
                    ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)
                Thread.sleep(300)
            }
        }
    }

    private fun mostrarOverlay() {
        janela = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        textoDecisao = TextView(this).apply {
            text = "TREINO: aguardando leitura..."
            setTextColor(Color.WHITE); textSize = 14f
            setBackgroundColor(Color.argb(160, 0, 0, 0)); setPadding(24, 16, 24, 16)
        }
        val parar = Button(this).apply {
            text = "PARAR"; textSize = 20f
            setBackgroundColor(Color.rgb(200, 30, 30)); setTextColor(Color.WHITE)
            setOnClickListener { pararTudo() }
        }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(textoDecisao); addView(parar)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 8 }
        janela?.addView(overlay, params)
    }

    private fun pararTudo() {
        ativo = false; rodando = false
        ToqueService.instancia?.soltarJoystick() // so aqui o dedo levanta de vez
        overlay?.let { janela?.removeView(it) }; overlay = null
        telaVirtual?.release(); projecao?.stop(); leitor?.close()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() { if (ativo) pararTudo(); super.onDestroy() }

    private fun notificacao(): Notification {
        val canal = NotificationChannel("treino", "DunkBot Treino", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(canal)
        return Notification.Builder(this, "treino")
            .setContentTitle("DunkBot Treino rodando")
            .setContentText("Treino contra bot. Toque em PARAR no overlay para encerrar.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
    }
}
