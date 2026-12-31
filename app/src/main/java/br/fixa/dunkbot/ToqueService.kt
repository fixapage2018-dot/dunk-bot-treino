package br.fixa.dunkbot

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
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
    // Gesto despachado mais recente: callback de gesto DIFERENTE e
    // obsoleto (segmento substituido apos timeout de pausa/reinicio
    // de cadeia) e NAO pode mexer no estado. Sem isso, o callback
    // atrasado anulava strokeAtual do segmento NOVO, o laco despachava
    // outro gesto por cima e o sistema cancelava o em voo - cascata
    // compativel com os 637/1183 cancelados da sessao v30.
    private var gestoAtual: GestureDescription? = null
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
                strokeAtual = null; gestoAtual = null
                segmentoEmAndamento = false; soltando = false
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
     * ASSISTIDO (regra dura): SO toque curto de habilidade. Nunca segura
     * botao (o Defesa segurado de 650ms a cada 900ms brigava com o joystick
     * do Fixa, travava o boneco e ocupava o canal de gestos, matando os
     * toques de arremesso/toco), nunca toca a area do joystick (metade
     * esquerda da tela e do Fixa). Retorna false se recusou o toque.
     */
    fun tocarCurtoAssistido(x: Float, y: Float, largura: Int): Boolean {
        if (BotService.modo != ModoBot.ASSISTIDO) return false
        if (x < largura * 0.43f) return false // area do joystick: intocavel
        tocar(x, y, 60L)
        return true
    }

    /**
     * Solta QUALQUER gesto em andamento e impede encadeamento novo.
     * Chamado ao trocar pra ASSISTIDO e ao parar: o segmento atual do
     * joystick (max. ~300ms) termina em soltura, sem proximo segmento.
     */
    fun cancelarGestos() {
        try {
            synchronized(trava) {
                alvoX = null; alvoY = null; pausado = true; querSoltar = true
                if (!segmentoEmAndamento) {
                    strokeAtual = null; gestoAtual = null; soltando = false
                }
            }
        } catch (_: Throwable) {}
    }

    /**
     * Mantem o dedo segurado no joystick, deslocado (dx, dy) do centro.
     * Chamado a cada ciclo de decisao (~8x/s): se ja esta segurando, so
     * atualiza a direcao do proximo segmento, sem levantar o dedo.
     */
    fun manterJoystick(dx: Float, dy: Float, largura: Int, altura: Int) {
      // ASSISTIDO: movimento e 100% do Fixa. Trava na origem, mesmo se
      // algum chamador errar: no assistido o bot NUNCA toca o joystick.
      // Direcao ~zero tambem e parado: solta em vez de segurar no centro.
      if (BotService.modo != ModoBot.AUTOMATICO ||
          (kotlin.math.abs(dx) < 2f && kotlin.math.abs(dy) < 2f)) {
          cancelarGestos(); return
      }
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
                strokeAtual = null; gestoAtual = null
                segmentoEmAndamento = false; soltando = false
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
        synchronized(trava) {
            strokeAtual = null; gestoAtual = null
            segmentoEmAndamento = false; soltando = false
        }
    }

    /** Solta o joystick de vez (botao PARAR). Nao bloqueia. */
    fun soltarJoystick() {
        try {
            synchronized(trava) {
                alvoX = null; alvoY = null; pausado = true; querSoltar = true
                if (!segmentoEmAndamento) {
                    strokeAtual = null; gestoAtual = null; soltando = false
                }
            }
        } catch (_: Throwable) {}
    }

    // ---- maquina de segmentos encadeados (sempre com `trava` segurada) ----

    private fun iniciarSegmento() {
        if (segmentoEmAndamento) return // despachar por cima cancela o em voo
        val ax = alvoX ?: return
        val ay = alvoY ?: return
        val caminho = Path().apply { moveTo(centroX, centroY); lineTo(ax, ay) }
        // Segmento curto (v27): a direcao so muda no fim do segmento,
        // entao 200-300ms era latencia de movimento por cima da deteccao.
        val stroke = GestureDescription.StrokeDescription(caminho, 0, 100L, true)
        posX = ax; posY = ay
        despachar(stroke)
    }

    private fun continuarSegmento() {
        val atual = strokeAtual ?: return
        val ax = alvoX ?: return
        val ay = alvoY ?: return
        // Direcao EXATA pro alvo percebido (regra dura): nada de finta,
        // hesitacao, giro ou desvio lateral sorteado - era isso que fazia
        // o automatico correr aleatorio/pra tras. So a intensidade varia
        // um pouco (0,92-1,0) ao longo da MESMA direcao do alvo.
        val ox = ax - centroX; val oy = ay - centroY
        val intensidade = Random.nextDouble(0.92, 1.0).toFloat()
        val destinoX = centroX + ox * intensidade
        val destinoY = centroY + oy * intensidade
        val duracao = Random.nextLong(90L, 141L) // curto: direcao nova a cada ~0,1s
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
        gestoAtual = gesto
        val ok = try { dispatchGesture(gesto, callback, handler) } catch (e: Throwable) {
            RegistroErro.registrar(this, "ToqueService.despachar", e); false
        }
        ultimoGesto = if (ok) "ok" else "recusado"
        if (!ok) RelatorioSessao.gesto("recusado")
        if (!ok) {
            strokeAtual = null; gestoAtual = null
            segmentoEmAndamento = false; soltando = false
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
          // Callback obsoleto (segmento ja substituido): nao toca no
          // estado do segmento novo.
          if (synchronized(trava) { gestureDescription !== gestoAtual }) {
              RelatorioSessao.gesto("cancelado-obsoleto"); return
          }
          ultimoCallbackMs = System.currentTimeMillis(); ultimoGesto = "ok"; RelatorioSessao.gesto("ok")
          try {
            synchronized(trava) {
                segmentoEmAndamento = false
                when {
                    soltando -> {
                        // Dedo levantou. Se ja pediram pra retomar (botao
                        // tocado ou nova decisao), volta pro joystick ja.
                        soltando = false; strokeAtual = null; gestoAtual = null
                        if (alvoX != null && !pausado) { querSoltar = false; iniciarSegmento() }
                    }
                    querSoltar || pausado || alvoX == null -> despacharSoltura()
                    // Encadeia o proximo segmento NA HORA, sem levantar o dedo.
                    else -> continuarSegmento()
                }
            }
          } catch (e: Throwable) {
            RegistroErro.registrar(this@ToqueService, "ToqueService.onCompleted", e)
            synchronized(trava) {
                segmentoEmAndamento = false; strokeAtual = null
                gestoAtual = null; soltando = false
            }
          }
        }

        override fun onCancelled(gestureDescription: GestureDescription) {
          if (synchronized(trava) { gestureDescription !== gestoAtual }) {
              RelatorioSessao.gesto("cancelado-obsoleto"); return
          }
          ultimoCallbackMs = System.currentTimeMillis(); ultimoGesto = "cancelado"; RelatorioSessao.gesto("cancelado")
          try {
            synchronized(trava) {
                segmentoEmAndamento = false; soltando = false
                strokeAtual = null; gestoAtual = null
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
