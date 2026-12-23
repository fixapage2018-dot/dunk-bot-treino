package br.fixa.dunkbot

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Executa toques via dispatchGesture. Sem nenhum truque de ocultacao.
 *
 * v3 - movimento QUASE CONSTANTE: o dedo virtual fica SEGURADO no joystick,
 * sem soltar entre ciclos. Usa StrokeDescription com willContinue=true e
 * continueStroke encadeado (API 26+, minSdk do app e 26): cada segmento de
 * ~250ms termina e o proximo e despachado imediatamente no onCompleted,
 * a partir do ponto exato onde o anterior parou, ja na direcao atual da
 * decisao. Nao ha micro-pausa de dedo levantado entre gestos como na v2.
 * O dedo so levanta ao parar o bot ou para tocar num botao de habilidade
 * (e volta pro joystick logo em seguida, via manterJoystick).
 */
class ToqueService : AccessibilityService() {
    companion object {
        @Volatile var instancia: ToqueService? = null
        // Diagnostico pro overlay: ultimo resultado da cadeia de gestos.
        @Volatile var ultimoGesto: String = "nunca"
        @Volatile var ultimoCallbackMs: Long = 0L
        fun estadoGesto(): String {
            val idade = if (ultimoCallbackMs == 0L) -1
                else (System.currentTimeMillis() - ultimoCallbackMs) / 1000
            return if (idade < 0) ultimoGesto else "$ultimoGesto ha ${idade}s"
        }
    }

    private val trava = Any()
    private val handler = Handler(Looper.getMainLooper())

    // Estado do dedo segurado no joystick (tudo guardado por `trava`).
    private var strokeAtual: GestureDescription.StrokeDescription? = null
    private var segmentoEmAndamento = false
    private var soltando = false      // segmento final (willContinue=false) despachado
    private var querSoltar = false    // soltar assim que o segmento atual terminar
    private var pausado = false       // pausado para toque de botao / bot parado
    private var alvoX: Float? = null  // ponto absoluto onde o dedo deve ficar
    private var alvoY: Float? = null
    private var centroX = 0f
    private var centroY = 0f
    private var posX = 0f             // fim do ultimo segmento despachado
    private var posY = 0f
    private var wiggleParaUmLado = true

    override fun onServiceConnected() {
        // v7: instancia primeiro e NENHUMA mutacao de serviceInfo. O XML ja
        // declara tudo (canPerformGestures etc.); reescrever o serviceInfo
        // na partida e um suspeito classico de servico "com problemas".
        instancia = this
        try {
            RegistroErro.instalarHandlerGlobal(this)
            Log.i("DunkBot", "ToqueService conectado")
        } catch (e: Throwable) {
            RegistroErro.registrar(this, "ToqueService.onServiceConnected", e)
        }
    }
    override fun onDestroy() {
        try {
            synchronized(trava) {
                alvoX = null; alvoY = null; pausado = true; querSoltar = true
                strokeAtual = null; segmentoEmAndamento = false; soltando = false
            }
        } catch (_: Throwable) {}
        if (instancia === this) instancia = null
        super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** Toque simples num botao do HUD. Chamar com o joystick ja pausado. */
    fun tocar(x: Float, y: Float, duracaoMs: Long = 60L) {
        try {
            val caminho = Path().apply { moveTo(x, y) }
            val gesto = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(caminho, 0, duracaoMs))
                .build()
            dispatchGesture(gesto, null, null)
        } catch (e: Throwable) {
            RegistroErro.registrar(this, "ToqueService.tocar", e)
        }
    }

    /**
     * Mantem o dedo segurado no joystick, deslocado (dx, dy) do centro.
     * Chamado a cada ciclo de decisao (~8x/s): se ja esta segurando, so
     * atualiza a direcao do proximo segmento, sem levantar o dedo.
     */
    fun manterJoystick(dx: Float, dy: Float, largura: Int, altura: Int) {
      try {
        synchronized(trava) {
            val (cx, cy) = Botoes.JOYSTICK.px(largura, altura)
            centroX = cx; centroY = cy
            alvoX = cx + dx; alvoY = cy + dy
            pausado = false
            querSoltar = false
            if (segmentoEmAndamento && ultimoCallbackMs > 0 &&
                System.currentTimeMillis() - ultimoCallbackMs > 1500) {
                // Cadeia travada (callback nunca veio): limpa e recomeca,
                // senao o dedo fica preso e o personagem nao mexe nunca.
                strokeAtual = null; segmentoEmAndamento = false; soltando = false
                ultimoGesto = "reiniciado"
            }
            // Se um segmento esta rolando (inclusive o de soltar), o
            // onCompleted encadeia o proximo ja com este alvo. Se esta
            // parado, comeca agora.
            if (!segmentoEmAndamento && strokeAtual == null) iniciarSegmento()
        }
      } catch (e: Throwable) {
        RegistroErro.registrar(this, "ToqueService.manterJoystick", e)
      }
    }

    /**
     * Solta o joystick para tocar num botao de habilidade e espera o dedo
     * levantar (no maximo ~600ms). O alvo fica guardado; manterJoystick
     * retoma o movimento logo depois dos toques.
     */
    fun pausarJoystickParaBotao() {
        synchronized(trava) { pausado = true; querSoltar = true }
        val limite = System.currentTimeMillis() + 600
        while (System.currentTimeMillis() < limite) {
            val livre = synchronized(trava) { strokeAtual == null && !segmentoEmAndamento }
            if (livre) return
            Thread.sleep(10)
        }
        // Se nao soltou a tempo, o dispatch do toque do botao cancela o
        // gesto segurado de qualquer forma; limpa o estado pra retomar limpo.
        synchronized(trava) { strokeAtual = null; segmentoEmAndamento = false; soltando = false }
    }

    /** Solta o joystick de vez (botao PARAR). Nao bloqueia. */
    fun soltarJoystick() {
        try {
            synchronized(trava) {
                alvoX = null; alvoY = null; pausado = true; querSoltar = true
                if (!segmentoEmAndamento) { strokeAtual = null; soltando = false }
            }
        } catch (_: Throwable) {}
    }

    // ---- maquina de segmentos encadeados (sempre com `trava` segurada) ----

    private fun iniciarSegmento() {
        val ax = alvoX ?: return
        val ay = alvoY ?: return
        val caminho = Path().apply { moveTo(centroX, centroY); lineTo(ax, ay) }
        val stroke = GestureDescription.StrokeDescription(caminho, 0, 200L, true)
        posX = ax; posY = ay
        despachar(stroke)
    }

    private fun continuarSegmento() {
        val atual = strokeAtual ?: return
        val ax = alvoX ?: return
        val ay = alvoY ?: return
        // Variacao humana (pedido do Fixa): nada de empurrao robotico igual
        // sempre. A cada segmento a direcao gira um pouco, a intensidade
        // muda, o ritmo muda, e de vez em quando vem uma finta lateral ou
        // uma hesitacao breve - mas o dedo NUNCA para nem levanta.
        var ox = ax - centroX; var oy = ay - centroY
        val norma = sqrt(ox * ox + oy * oy)
        var px = 1f; var py = 0f
        if (norma >= 1f) { px = -oy / norma; py = ox / norma }

        // Giro leve de direcao (+-7 graus) e intensidade variando: player
        // real nao segura o joystick num angulo matematicamente fixo.
        val giro = Random.nextDouble(-0.12, 0.12)
        val cosG = cos(giro).toFloat(); val sinG = sin(giro).toFloat()
        val rx = ox * cosG - oy * sinG
        val ry = ox * sinG + oy * cosG
        ox = rx; oy = ry
        var intensidade = Random.nextDouble(0.82, 1.0).toFloat()
        var lateralExtra = 0f
        when (Random.nextInt(100)) {
            // Hesitacao breve (~10%): alivia o joystick, mas nao solta nem
            // para - personagem desacelera um instante, igual gente.
            in 0..9 -> intensidade = Random.nextDouble(0.45, 0.65).toFloat()
            // Finta curta (~8%): desvio lateral rapido, volta no proximo
            // segmento (vai-e-volta de quem esta lendo o defensor).
            in 10..17 -> lateralExtra =
                (if (Random.nextBoolean()) 1f else -1f) *
                    Random.nextDouble(40.0, 70.0).toFloat()
            // Arrancada (~7%): empurrao mais forte que o normal.
            in 18..24 -> intensidade = Random.nextDouble(1.0, 1.12).toFloat()
        }

        // Micro-correcao perpendicular alternando, amplitude variando.
        val sinal = (if (wiggleParaUmLado) 1f else -1f) *
            Random.nextDouble(8.0, 22.0).toFloat()
        wiggleParaUmLado = !wiggleParaUmLado

        val destinoX = centroX + ox * intensidade + px * (sinal + lateralExtra)
        val destinoY = centroY + oy * intensidade + py * (sinal + lateralExtra)
        // Ritmo humano: segmento de 180 a 340ms, nunca igualzinho.
        val duracao = Random.nextLong(180L, 341L)
        // continueStroke exige o caminho comecando onde o segmento anterior
        // terminou (posX, posY) - e isso que mantem o dedo sem levantar.
        val caminho = Path().apply { moveTo(posX, posY); lineTo(destinoX, destinoY) }
        val stroke = atual.continueStroke(caminho, 0, duracao, true)
        posX = destinoX; posY = destinoY
        despachar(stroke)
    }

    private fun despacharSoltura() {
        val atual = strokeAtual ?: run { soltando = false; return }
        val caminho = Path().apply { moveTo(posX, posY) }
        val stroke = atual.continueStroke(caminho, 0, 60L, false)
        soltando = true
        despachar(stroke)
    }

    private fun despachar(stroke: GestureDescription.StrokeDescription) {
        strokeAtual = stroke
        segmentoEmAndamento = true
        val gesto = GestureDescription.Builder().addStroke(stroke).build()
        val ok = try { dispatchGesture(gesto, callback, handler) } catch (e: Throwable) {
            RegistroErro.registrar(this, "ToqueService.despachar", e); false
        }
        ultimoGesto = if (ok) "ok" else "recusado"
        if (!ok) RelatorioSessao.gesto("recusado")
        if (!ok) {
            strokeAtual = null; segmentoEmAndamento = false; soltando = false
            agendarRetomada()
        }
    }

    private fun agendarRetomada() {
        handler.postDelayed({
            synchronized(trava) {
                if (!segmentoEmAndamento && strokeAtual == null &&
                    alvoX != null && !pausado && !querSoltar) iniciarSegmento()
            }
        }, 80L)
    }

    private val callback = object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription) {
          ultimoCallbackMs = System.currentTimeMillis(); ultimoGesto = "ok"; RelatorioSessao.gesto("ok")
          try {
            synchronized(trava) {
                segmentoEmAndamento = false
                when {
                    soltando -> {
                        // Dedo levantou. Se ja pediram pra retomar (botao
                        // tocado ou nova decisao), volta pro joystick ja.
                        soltando = false; strokeAtual = null
                        if (alvoX != null && !pausado) { querSoltar = false; iniciarSegmento() }
                    }
                    querSoltar || pausado || alvoX == null -> despacharSoltura()
                    // Encadeia o proximo segmento NA HORA, sem levantar o dedo.
                    else -> continuarSegmento()
                }
            }
          } catch (e: Throwable) {
            RegistroErro.registrar(this@ToqueService, "ToqueService.onCompleted", e)
            synchronized(trava) { segmentoEmAndamento = false; strokeAtual = null; soltando = false }
          }
        }

        override fun onCancelled(gestureDescription: GestureDescription) {
          ultimoCallbackMs = System.currentTimeMillis(); ultimoGesto = "cancelado"; RelatorioSessao.gesto("cancelado")
          try {
            synchronized(trava) {
                segmentoEmAndamento = false; soltando = false; strokeAtual = null
                // Cancelado pelo sistema (ex.: limite de duracao do gesto):
                // se era pra estar se mexendo, recomeca do centro do joystick.
                if (alvoX != null && !pausado && !querSoltar) agendarRetomada()
            }
          } catch (e: Throwable) {
            RegistroErro.registrar(this@ToqueService, "ToqueService.onCancelled", e)
          }
        }
    }
}
