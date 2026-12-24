package br.fixa.dunkbot

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Tela de preparo: concede as 3 permissoes (sobreposicao, acessibilidade, captura)
 * e inicia o bot de treino. Uso: somente treino contra bot.
 */
class MainActivity : Activity() {
    private val pedidoCaptura = 42
    private var diagnostico: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RegistroErro.instalarHandlerGlobal(this)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 24, 32, 24) }
        layout.addView(TextView(this).apply {
            text = "DunkBot Treino\n\nBot de estudo para o treino contra bot do Dunk City Dynasty (LeBron base).\n" +
                "Ele le a tela, mostra a decisao no overlay e toca nos botoes. Botao PARAR sempre visivel.\n\n" +
                "Passo 1: permitir sobreposicao.\nPasso 2: ativar acessibilidade 'DunkBot Treino - toques'.\n" +
                "Passo 3: com o celular DEITADO (paisagem), iniciar e aceitar a captura da tela inteira.\n" +
                "Passo 4: abrir o jogo no treino contra bot. Nao use gravador de tela junto: ele disputa a captura e o bot fica cego."
            textSize = 14f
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
        diagnostico = TextView(this).apply { textSize = 14f; setPadding(0, 20, 0, 12) }
        layout.addView(diagnostico)
        layout.addView(Button(this).apply {
            text = "2b) Liberar inicio automatico (Xiaomi/HyperOS)"
            setOnClickListener { abrirInicioAutomatico() }
        })
        layout.addView(Button(this).apply {
            text = "2c) Bateria sem restricoes"
            setOnClickListener { pedirBateriaSemRestricoes() }
        })
        val textoModo = TextView(this).apply { textSize = 14f; setPadding(0, 20, 0, 8) }
        fun modoSalvo(): ModoBot = try {
            ModoBot.valueOf(getSharedPreferences("dunkbot", MODE_PRIVATE)
                .getString("modo", ModoBot.AUTOMATICO.name) ?: ModoBot.AUTOMATICO.name)
        } catch (_: Throwable) { ModoBot.AUTOMATICO }
        fun mostrarModo() {
            textoModo.text = "Modo atual: " + modoSalvo().name + "\n" +
                "ASSISTIDO = voce move o boneco; o bot so ataca/faz combo, " +
                "da toco e rouba bola na janela certa.\n" +
                "AUTOMATICO = bot tipo jogador real: move quase constante, " +
                "decide e faz os combos sozinho.\n" +
                "(da pra trocar tambem no botao MODO da janelinha, dentro do jogo)"
        }
        layout.addView(textoModo)
        layout.addView(Button(this).apply {
            text = "Modo ASSISTIDO (eu movo, bot ataca/toco/roubada)"
            setOnClickListener {
                getSharedPreferences("dunkbot", MODE_PRIVATE).edit()
                    .putString("modo", ModoBot.ASSISTIDO.name).apply()
                BotService.modo = ModoBot.ASSISTIDO; mostrarModo()
            }
        })
        layout.addView(Button(this).apply {
            text = "Modo AUTOMATICO (bot jogador real)"
            setOnClickListener {
                getSharedPreferences("dunkbot", MODE_PRIVATE).edit()
                    .putString("modo", ModoBot.AUTOMATICO.name).apply()
                BotService.modo = ModoBot.AUTOMATICO; mostrarModo()
            }
        })
        mostrarModo()
        layout.addView(Button(this).apply {
            text = "3) Iniciar bot de treino"
            setOnClickListener { iniciar() }
        })
        layout.addView(Button(this).apply {
            text = "4) Gerar relatorio + quadros da sessao (Downloads + compartilhar)"
            setOnClickListener { gerarRelatorio() }
        })
        layout.addView(Button(this).apply {
            text = "Limpar registro de erro"
            setOnClickListener { RegistroErro.limpar(this@MainActivity); atualizarDiagnostico() }
        })
        // v6: tela rolavel - diagnostico e botoes 2b/2c/3 nao podem ficar
        // fora da tela (em paisagem a altura e curta).
        val rolagem = ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        }
        setContentView(rolagem)
    }

    override fun onResume() { super.onResume(); atualizarDiagnostico() }

    /** Relatorio de sessao (ideia do Fixa): salva .md em Downloads e abre
     *  o compartilhar pra ele mandar o arquivo pra mano analisar. */
    private fun gerarRelatorio() {
        if (!RelatorioSessao.temSessao && RelatorioSessao.textoSalvo(this) == null) {
            Toast.makeText(this, "Nenhuma sessao ainda: inicie o bot e jogue uma partida primeiro.",
                Toast.LENGTH_LONG).show(); return
        }
        val uri = RelatorioSessao.salvar(this)
        if (uri == null) {
            Toast.makeText(this, "Nao consegui salvar o relatorio.", Toast.LENGTH_LONG).show(); return
        }
        val uriQuadros = QuadrosSessao.exportarZip(this)
        Toast.makeText(this, if (uriQuadros != null)
            "Relatorio + quadros salvos em Downloads. Compartilhe os 2 pra mandar pra mano."
            else "Relatorio salvo em Downloads. Compartilhe pra mandar pra mano.",
            Toast.LENGTH_LONG).show()
        try {
            startActivity(Intent.createChooser(
                QuadrosSessao.intentCompartilharTudo(uri, uriQuadros),
                "Mandar relatorio + quadros da sessao"))
        } catch (e: Throwable) {
            RegistroErro.registrar(this, "MainActivity.gerarRelatorio", e)
        }
    }

    private fun acessibilidadeLigadaNasConfiguracoes(): Boolean {
        val ligados = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val meu = "$packageName/${ToqueService::class.java.name}"
        val curto = "$packageName/.ToqueService"
        return ligados.split(':').any { it.equals(meu, true) || it.equals(curto, true) }
    }

    private fun atualizarDiagnostico() {
        val ligada = acessibilidadeLigadaNasConfiguracoes()
        val conectado = ToqueService.instancia != null
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val bateriaLivre = pm.isIgnoringBatteryOptimizations(packageName)
        diagnostico?.text = "DIAGNOSTICO v7\n" +
            "Acessibilidade ligada nas configuracoes: " + (if (ligada) "SIM" else "NAO") + "\n" +
            "Servico de toques conectado: " + (if (conectado) "SIM" else "NAO") + "\n" +
            "Bateria sem restricoes: " + (if (bateriaLivre) "SIM" else "NAO") + "\n" +
            "Sobreposicao permitida: " + (if (Settings.canDrawOverlays(this)) "SIM" else "NAO") +
            (if (ligada && !conectado)
                "\n\nLigada mas nao conectado = processo caiu ou foi morto. " +
                "Faca os passos 2b e 2c, depois desligue e ligue a acessibilidade."
            else "") +
            "\n\nUltimo erro registrado: " +
            (RegistroErro.ler(this) ?: "nenhum")
    }

    private fun abrirInicioAutomatico() {
        // Tela de inicio automatico da Xiaomi/HyperOS; se nao existir, abre
        // a pagina do app nas configuracoes.
        val tentativas = listOf(
            Intent().setClassName("com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"))
        )
        for (intent in tentativas) {
            try { startActivity(intent); return } catch (e: Exception) { /* proxima */ }
        }
    }

    private fun pedirBateriaSemRestricoes() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")))
        }
    }

    private fun iniciar() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Falta permitir a sobreposicao (passo 1)", Toast.LENGTH_LONG).show(); return
        }
        if (ToqueService.instancia == null) {
            Toast.makeText(this, "Falta ativar a acessibilidade (passo 2)", Toast.LENGTH_LONG).show(); return
        }
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            // Android 14: forca captura da TELA INTEIRA. Sem isso o sistema
            // oferece "um app so" e, se escolher o app errado, o bot fica
            // cego no jogo ("sem quadro") mesmo com tudo ligado.
            val pedido = if (Build.VERSION.SDK_INT >= 34)
                mpm.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent()
            startActivityForResult(pedido, pedidoCaptura)
        } catch (e: Throwable) {
            RegistroErro.registrar(this, "MainActivity.iniciar", e)
            Toast.makeText(this, "Erro ao iniciar: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            atualizarDiagnostico()
        }
    }

    @Deprecated("fluxo simples do prototipo")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pedidoCaptura && resultCode == RESULT_OK && data != null) {
            val servico = Intent(this, BotService::class.java).apply {
                putExtra(BotService.EXTRA_RESULTADO, resultCode)
                putExtra(BotService.EXTRA_DADOS, data)
            }
            try {
                startForegroundService(servico)
                Toast.makeText(this, "Bot de treino iniciado. Abra o jogo no treino contra bot.", Toast.LENGTH_LONG).show()
            } catch (e: Throwable) {
                RegistroErro.registrar(this, "MainActivity.onActivityResult", e)
                Toast.makeText(this, "Erro ao iniciar o servico: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                atualizarDiagnostico()
            }
        }
    }
}
