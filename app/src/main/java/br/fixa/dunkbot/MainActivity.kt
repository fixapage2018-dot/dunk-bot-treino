package br.fixa.dunkbot

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Tela de preparo: concede as 3 permissoes (sobreposicao, acessibilidade, captura)
 * e inicia o bot de treino. Uso: somente treino contra bot.
 */
class MainActivity : Activity() {
    private val pedidoCaptura = 42

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 48, 48, 48) }
        layout.addView(TextView(this).apply {
            text = "DunkBot Treino\n\nBot de estudo para o treino contra bot do Dunk City Dynasty (LeBron base).\n" +
                "Ele le a tela, mostra a decisao no overlay e toca nos botoes. Botao PARAR sempre visivel.\n\n" +
                "Passo 1: permitir sobreposicao.\nPasso 2: ativar acessibilidade 'DunkBot Treino - toques'.\n" +
                "Passo 3: iniciar e aceitar a captura de tela.\nPasso 4: abrir o jogo no treino contra bot."
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            text = "1) Permitir sobreposicao"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        })
        layout.addView(Button(this).apply {
            text = "2) Ativar acessibilidade (toques)"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        layout.addView(Button(this).apply {
            text = "3) Iniciar bot de treino"
            setOnClickListener { iniciar() }
        })
        setContentView(layout)
    }

    private fun iniciar() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Falta permitir a sobreposicao (passo 1)", Toast.LENGTH_LONG).show(); return
        }
        if (ToqueService.instancia == null) {
            Toast.makeText(this, "Falta ativar a acessibilidade (passo 2)", Toast.LENGTH_LONG).show(); return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), pedidoCaptura)
    }

    @Deprecated("fluxo simples do prototipo")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pedidoCaptura && resultCode == RESULT_OK && data != null) {
            val servico = Intent(this, BotService::class.java).apply {
                putExtra(BotService.EXTRA_RESULTADO, resultCode)
                putExtra(BotService.EXTRA_DADOS, data)
            }
            startForegroundService(servico)
            Toast.makeText(this, "Bot de treino iniciado. Abra o jogo no treino contra bot.", Toast.LENGTH_LONG).show()
        }
    }
}
