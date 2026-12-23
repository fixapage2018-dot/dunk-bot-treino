package br.fixa.dunkbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

/** Executa toques via dispatchGesture. Sem nenhum truque de ocultacao. */
class ToqueService : AccessibilityService() {
    companion object { @Volatile var instancia: ToqueService? = null }

    override fun onServiceConnected() { instancia = this }
    override fun onDestroy() { if (instancia === this) instancia = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun tocar(x: Float, y: Float, duracaoMs: Long = 60L) {
        val caminho = Path().apply { moveTo(x, y) }
        val gesto = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(caminho, 0, duracaoMs))
            .build()
        dispatchGesture(gesto, null, null)
    }

    /** Arrastar o joystick virtual a partir do centro dele. */
    fun joystick(dx: Float, dy: Float, duracaoMs: Long = 350L, largura: Int, altura: Int) {
        val (cx, cy) = Botoes.JOYSTICK.px(largura, altura)
        val caminho = Path().apply { moveTo(cx, cy); lineTo(cx + dx, cy + dy) }
        val gesto = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(caminho, 0, duracaoMs))
            .build()
        dispatchGesture(gesto, null, null)
    }
}
