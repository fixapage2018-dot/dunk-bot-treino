package br.fixa.dunkbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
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
import android.view.MotionEvent
import android.view.View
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
        @Volatile var modo: ModoBot = ModoBot.AUTOMATICO
    }

    private var projecao: MediaProjection? = null
    private var telaVirtual: VirtualDisplay? = null
    private var leitor: ImageReader? = null
    private var janela: WindowManager? = null
    private var overlay: LinearLayout? = null
    private var textoDecisao: TextView? = null
    private var paramsOverlay: WindowManager.LayoutParams? = null
    private var painelOverlay: LinearLayout? = null
    private var bolinhaOverlay: Button? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var ativo = false
    private var largura = 2400
    private var altura = 1080
    private var ultimoToque = 0L
    private var ultimoFlipDirecao = 0L
    private var proximoFlipMs = 600L      // varia a cada troca de lado
    private var proximoCooldownMs = 900L  // varia a cada combo
    private var ultimoDefesaSegurado = 0L
    private var defesaParaDireita = true // alterna o deslize lateral na defesa
    // Ultima direcao de movimento: mantida mesmo sem quadro novo ou em erro
    // de leitura - o personagem nunca fica parado (punicao por inatividade).
    @Volatile private var ultimoMovDx = 0.6f
    @Volatile private var ultimoMovDy = 0f
    private var ultimaVerificacaoTela = 0L
    private var botaoModo: Button? = null
    private val ultimoDisparoPorAcao = mutableMapOf<Acao, Long>()
    private var varianteCombo = 0
    @Volatile private var ultimoQuadroMs = 0L
    private var capturaLargura = 1080
    private var capturaAltura = 2400
    private var densidade = 440
    private var ultimaRecuperacaoMs = 0L
    private var recuperacoes = 0
    // Diagnostico da captura: quantos quadros o listener viu e quantos o
    // laco conseguiu pegar. Listener 0 = espelho nao entrega (rotacao/
    // outro gravador); listener >0 e quadros 0 = leitor travado.
    @Volatile private var disparosListener = 0L
    @Volatile private var quadrosPegos = 0L
    private var fioCaptura: android.os.HandlerThread? = null
    private var handlerCaptura: Handler? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        RegistroErro.instalarHandlerGlobal(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // v7: NADA aqui pode derrubar o processo. No Android 14 (targetSdk 34)
        // startForeground sem tipo e createVirtualDisplay sem registerCallback
        // lancam excecao - era isso que crashava em loop, matando junto o
        // servico de acessibilidade (mesmo processo).
        try {
            if (ativo) return START_NOT_STICKY // ja rodando: nao reinicia por cima
            val resultado = intent?.getIntExtra(EXTRA_RESULTADO, 0) ?: 0
            @Suppress("DEPRECATION")
            val dados = intent?.getParcelableExtra<Intent>(EXTRA_DADOS)
            if (dados == null) { stopSelf(); return START_NOT_STICKY }

            // Android 14: tipo do servico em primeiro plano tem que ir na
            // chamada, igual ao manifest, senao MissingForegroundServiceType.
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, notificacao(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(1, notificacao())
            }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(resultado, dados)
                ?: throw IllegalStateException("getMediaProjection retornou null")
            projecao = proj
            // Android 14: callback registrado ANTES de createVirtualDisplay,
            // senao SecurityException.
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    handler.post { pararTudo() }
                }
            }, handler)

            val metricas = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(metricas)
            // Captura nas dimensoes REAIS da tela, sem trocar largura/altura.
            // O bot e iniciado com o celular em retrato (1080x2400); forcar
            // 2400x1080 aqui fazia o espelho vir encaixotado/rotacionado e os
            // templates de HUD nunca casavam ("nao ta detectando nada").
            // Quando o jogo gira pra paisagem, o laco redimensiona a captura.
            largura = metricas.widthPixels; altura = metricas.heightPixels
            if (largura <= 0 || altura <= 0) { largura = 2400; altura = 1080 }
            // RAIZ DO "sem quadro": a captura NASCE em paisagem, metade da
            // resolucao (1200x540 = resolucao dos templates), igual ao jogo.
            // Nascendo em retrato (celular em pe ao iniciar) o espelho nunca
            // entregou quadro no jogo em paisagem. A tela de preparo tambem
            // virou paisagem pra consentimento e nascimento combinarem.
            val (capL, capA) = CapturaDimensoes.calcular(largura, altura)
            capturaLargura = capL; capturaAltura = capA
            densidade = metricas.densityDpi
            ultimoQuadroMs = System.currentTimeMillis()
            disparosListener = 0; quadrosPegos = 0; recuperacoes = 0

            leitor = novoLeitor()
            // Android 14: UMA VirtualDisplay por MediaProjection. Criar a
            // segunda com a mesma projecao lanca SecurityException - o
            // watchdog antigo fazia isso e destruia a captura pra sempre.
            telaVirtual = proj.createVirtualDisplay(
                "DunkBotTreino", capturaLargura, capturaAltura, densidade,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, leitor?.surface, null, null
            ) ?: throw IllegalStateException("createVirtualDisplay retornou null")
            modo = try {
                ModoBot.valueOf(getSharedPreferences("dunkbot", MODE_PRIVATE)
                    .getString("modo", ModoBot.AUTOMATICO.name) ?: ModoBot.AUTOMATICO.name)
            } catch (_: Throwable) { ModoBot.AUTOMATICO }
            mostrarOverlay()
            LeitorTela.reiniciar(); Comportamento.reiniciar(); Repertorio.reiniciar()
            PortaoPartida.reiniciar(); ConfirmacaoOponente.reiniciar() // nasce FECHADO: menu nao recebe clique
            RelatorioSessao.iniciar(modo) // log da sessao pro relatorio do Fixa
            ativo = true; rodando = true
            executor.execute { laco() }
        } catch (e: Throwable) {
            RegistroErro.registrar(this, "BotService.onStartCommand", e)
            pararTudo()
        }
        return START_NOT_STICKY
    }

    /**
     * Se a tela girou (retrato -> jogo em paisagem), redimensiona a captura
     * pras dimensoes reais novas. Sem isso o quadro fica no formato antigo
     * e a leitura de HUD nao casa nunca.
     */
    private fun verificarRotacao() {
        val agora = System.currentTimeMillis()
        if (agora - ultimaVerificacaoTela < 800) return
        ultimaVerificacaoTela = agora
        try {
            val metricas = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(metricas)
            val novaLargura = metricas.widthPixels
            val novaAltura = metricas.heightPixels
            if (novaLargura <= 0 || novaAltura <= 0) return
            // CORRECAO (videos do Fixa): NAO redimensionar VirtualDisplay/
            // ImageReader na rotacao. O vd.resize()+setSurface() fazia a
            // captura parar de entregar quadros ("sem quadro ha 16s") nos
            // dois modos. A captura fica nas dimensoes de nascimento e o
            // LeitorTela normaliza a rotacao do quadro; aqui so atualizamos
            // as dimensoes usadas pros TOQUES na tela atual.
            if (novaLargura != largura || novaAltura != altura) {
                largura = novaLargura; altura = novaAltura
                LeitorTela.reiniciar()
            }
        } catch (e: Throwable) {
            RegistroErro.registrar(this, "BotService.verificarRotacao", e)
        }
    }

    /** ImageReader novo com listener contador (diagnostico no overlay). */
    private fun novoLeitor(): ImageReader {
        if (fioCaptura == null) {
            fioCaptura = android.os.HandlerThread("dunkbot-captura").apply { start() }
            handlerCaptura = Handler(fioCaptura!!.looper)
        }
        val r = ImageReader.newInstance(
            capturaLargura, capturaAltura, PixelFormat.RGBA_8888, 4)
        r.setOnImageAvailableListener({ disparosListener++ }, handlerCaptura)
        return r
    }

    /**
     * Watchdog da captura: >2s sem quadro, troca SO a surface por um
     * ImageReader novo (mesmas dimensoes). NUNCA libera/recria a
     * VirtualDisplay: no Android 14 a projecao so cria UMA; recriar
     * lancava excecao depois de liberar a boa e matava a captura.
     * Se mesmo assim nao vier quadro, o overlay mostra a causa provavel.
     */
    private fun recuperarCapturaSeTravou() {
        // NAO trocar surface/leitor: no video do Fixa o listener parou em
        // ~599 quadros apos 4 recuperacoes - cada setSurface() num leitor
        // novo e suspeito de matar o espelho. Sem quadro = zero acao e
        // causa no overlay; recuperar de verdade e parar e iniciar o bot
        // (nova projecao), nao remendar a surface no meio.
    }

    private fun laco() {
        while (ativo) {
            try {
                verificarRotacao()
                val imagem = leitor?.acquireLatestImage()
                if (imagem != null) {
                    var bitmap: Bitmap? = null
                    var quadro: Bitmap? = null
                    try {
                    val planos = imagem.planes
                    if (planos.isEmpty()) throw IllegalStateException("quadro sem planos")
                    val plano = planos[0]
                    val buffer = plano.buffer
                    if (plano.pixelStride <= 0) throw IllegalStateException("pixelStride invalido")
                    val larguraReal = capturaLargura + (plano.rowStride - plano.pixelStride * capturaLargura) / plano.pixelStride
                    if (larguraReal < capturaLargura || larguraReal > capturaLargura * 2)
                        throw IllegalStateException("larguraReal estranha: $larguraReal")
                    bitmap = Bitmap.createBitmap(larguraReal, capturaAltura, Bitmap.Config.ARGB_8888)
                    bitmap.copyPixelsFromBuffer(buffer)
                    try { imagem.close() } catch (_: Throwable) {}
                    quadro = if (larguraReal != capturaLargura)
                        Bitmap.createBitmap(bitmap, 0, 0, capturaLargura, capturaAltura) else bitmap

                    ultimoQuadroMs = System.currentTimeMillis(); quadrosPegos++
                    val inicioQuadroMs = System.currentTimeMillis()
                    val estado = LeitorTela.ler(quadro)
                    // PORTAO: so age com certeza de partida (HUD confiante
                    // por quadros seguidos). Menu/carregamento/leitura fraca
                    // = zero cliques, zero joystick.
                    val podeClicar = PortaoPartida.atualizar(estado)
                    val decisao = if (modo == ModoBot.ASSISTIDO)
                        MotorAssistido.decidir(estado) else MotorDecisao.decidir(estado)
                    val ctx = when (estado.atacando) { true -> "ATAQUE"; false -> "DEFESA"; null -> "sem leitura" }
                    val hab = estado.habilidadePrincipal ?: "-"
                    // Diagnostico no overlay: quadro real, scores dos templates
                    // e se o servico de toques esta conectado/gesticulando.
                    val diag = "quadro ${estado.quadroLargura}x${estado.quadroAltura} total $quadrosPegos" +
                        " hab %.2f ctx %.2f".format(estado.scoreHabilidade, estado.scoreContexto) +
                        " | toques ${if (ToqueService.instancia != null) "SIM" else "NAO"}" +
                        " gesto ${ToqueService.estadoGesto()}"
                    handler.post { textoDecisao?.text =
                        "TREINO ${modo.name} $ctx | $hab: ${decisao.acao}" +
                        " fase ${Comportamento.nomeFase()}\n" +
                        "${PortaoPartida.descricao(estado)}\n" +
                        "${estado.resumoEntidades()}\n${decisao.motivo}\n$diag" }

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
                    // Movimento tipo player real: maquina de fases (sondar,
                    // hesitar, fintar, atacar diagonal, resetar, espacar,
                    // cortar, deslizar) - NAO so pra frente.
                    val mov = Comportamento.direcao(estado, agora)
                    ultimoMovDx = mov.dx; ultimoMovDy = mov.dy
                    RelatorioSessao.quadro(modo, estado, decisao, podeClicar, mov.dx, mov.dy)
                    val raio = minOf(largura, altura) * 0.13f
                    if (modo == ModoBot.AUTOMATICO && PortaoPartida.podeMover()) {
                        toques?.manterJoystick(ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)
                    } else {
                        // ASSISTIDO: quem move e o Fixa. Portao fechado
                        // (menu/sem HUD): joystick SOLTO, zero arrasto.
                        toques?.soltarJoystick()
                    }

                    // Toques de botao/combo com tempo variando leve (cooldown
                    // 800-1150ms e esperas +-25%): nada de padrao igualzinho.
                    val cooldownAcao = when (decisao.acao) {
                        Acao.ROUBADA -> Limiares.COOLDOWN_ROUBADA_MS
                        Acao.NEGACAO_ABSOLUTA, Acao.CONTEST_DEFESA -> Limiares.COOLDOWN_TOCO_MS
                        Acao.PASSADA_DO_REI -> Limiares.COOLDOWN_PASSADA_MS
                        Acao.INFILTRAR_CARGA_ENTERRADA, Acao.GIRO_TANQUE,
                        Acao.CARGA_GIRO_ENTERRADA, Acao.GIRAR_SALTAR_TRAS,
                        Acao.COM_UMA_MAO, Acao.ENTERRADA_TANQUE,
                        Acao.FADEAWAY, Acao.CONCENTRADO_3, Acao.PUMP_FAKE, Acao.STEP_BACK,
                        Acao.PULL_UP -> Limiares.COOLDOWN_COMBO_MS
                        Acao.REBOTE -> Limiares.COOLDOWN_REBOTE_MS
                        else -> proximoCooldownMs
                    }
                    // BOTAO DEFESA (pesquisa: SEGURAR mantem na frente do
                    // ball handler e aumenta contest; nao e 100% - relato
                    // Fixa). Segura ~650ms repetido enquanto defende com
                    // alvo marcado visto; no assistido tambem (ele move).
                    if (podeClicar && estado.atacando == false && estado.oponenteX >= 0f &&
                        agora - ultimoDefesaSegurado > 900L && toques != null &&
                        decisao.acao != Acao.NEGACAO_ABSOLUTA && decisao.acao != Acao.ROUBADA) {
                        ultimoDefesaSegurado = agora
                        val (dxp, dyp) = Botoes.SLOT_3.px(largura, altura)
                        if (modo == ModoBot.AUTOMATICO) toques.pausarJoystickParaBotao()
                        toques.tocar(dxp, dyp, 650L)
                        if (ativo && modo == ModoBot.AUTOMATICO) toques.manterJoystick(
                            ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)
                    }
                    val desdeUltimoDesta = agora - (ultimoDisparoPorAcao[decisao.acao] ?: 0L)
                    // Clique SO com portao aberto e HUD confiante neste
                    // quadro. Fora de partida: nada, nunca.
                    if (podeClicar && agora - ultimoToque > Limiares.COOLDOWN_GLOBAL_MS &&
                        desdeUltimoDesta > cooldownAcao) {
                        val seq = Botoes.sequenciaCombo(decisao.acao, varianteCombo)
                        if (seq.isNotEmpty() && toques != null) {
                            ultimoToque = agora
                            ultimoDisparoPorAcao[decisao.acao] = agora
                            varianteCombo++
                            proximoCooldownMs = kotlin.random.Random.nextLong(800L, 1151L)
                            // Solta o joystick so pra tocar nos botoes
                            // (no assistido ele ja esta solto: e do Fixa).
                            if (modo == ModoBot.AUTOMATICO) toques.pausarJoystickParaBotao()
                            val coordsAcao = mutableListOf<Pair<Float, Float>>()
                            // Combo RAPIDO (feedback Fixa: lento e na hora
                            // errada): esperas pela metade e SEM dormir
                            // depois do ultimo toque (era 600ms mortos
                            // travando o laco a cada acao).
                            val latenciaMs = System.currentTimeMillis() - inicioQuadroMs
                            for ((i, par) in seq.withIndex()) {
                                val (ponto, espera) = par
                                val (x, y) = ponto.px(largura, altura)
                                coordsAcao.add(x to y)
                                toques.tocar(x, y)
                                if (i < seq.size - 1) {
                                    val esperaRapida = (espera * 0.5 *
                                        kotlin.random.Random.nextDouble(0.85, 1.15)).toLong()
                                    Thread.sleep(esperaRapida)
                                }
                                if (!ativo) break
                            }
                            RelatorioSessao.acaoDisparada(modo, decisao.acao, decisao.motivo, coordsAcao, latenciaMs)
                            // ...e volta pro joystick na hora, se mexendo.
                            if (ativo && modo == ModoBot.AUTOMATICO) toques.manterJoystick(
                                ultimoMovDx * raio, ultimoMovDy * raio, largura, altura)
                        }
                    }
                    } finally {
                        // v7: imagem sempre fechada e bitmaps reciclados -
                        // 8 quadros/s de 2400x1080 sem reciclar = pressao de
                        // memoria ate o processo morrer.
                        try { imagem.close() } catch (_: Throwable) {}
                        try { if (quadro != null && quadro !== bitmap) quadro.recycle() } catch (_: Throwable) {}
                        try { bitmap?.recycle() } catch (_: Throwable) {}
                    }
                } else {
                    // Sem quadro = sem certeza de partida: SOLTA o joystick.
                    // Arrastar no escuro era clicar no menu sem parar.
                    try { ToqueService.instancia?.soltarJoystick() } catch (_: Throwable) {}
                    recuperarCapturaSeTravou()
                    if (ultimoQuadroMs > 0 &&
                        System.currentTimeMillis() - ultimoQuadroMs > 2000) {
                        val causa = when {
                            disparosListener == 0L ->
                                "espelho nao entrega: feche o gravador de tela, " +
                                "pare o bot e inicie deitado (paisagem)"
                            quadrosPegos == 0L ->
                                "quadro chega mas nao le: pare e inicie o bot de novo"
                            else -> "captura parou no meio: pare e inicie o bot"
                        }
                        val diag = "sem quadro ha " +
                            "${(System.currentTimeMillis() - ultimoQuadroMs) / 1000}s" +
                            " | captura ${capturaLargura}x${capturaAltura} rec $recuperacoes" +
                            " listener $disparosListener pegos $quadrosPegos" +
                            " tela ${largura}x${altura}" +
                            " | toques ${if (ToqueService.instancia != null) "SIM" else "NAO"}" +
                            " gesto ${ToqueService.estadoGesto()}\n" + causa
                        RelatorioSessao.semQuadro(causa)
                        handler.post { textoDecisao?.text =
                            "TREINO aguardando partida (sem quadro) - zero cliques\n" + diag }
                    }
                }
                Thread.sleep(if (PortaoPartida.aberto) 25 else 60) // em partida: laco rapido (jogo rapido)
            } catch (e: Throwable) {
                // v7: Throwable, nao so Exception - um Error aqui (ex.: OOM
                // ou ExceptionInInitializerError) matava o processo inteiro.
                RegistroErro.registrar(this, "BotService.laco", e)
                handler.post { textoDecisao?.text =
                    "TREINO: erro de leitura (${e.javaClass.simpleName}) - zero cliques" }
                // Erro de leitura = sem certeza: solta tudo, nao age no escuro.
                try { ToqueService.instancia?.soltarJoystick() } catch (_: Throwable) {}
                Thread.sleep(300)
            }
        }
    }

    private fun mostrarOverlay() {
      try {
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
        // v6: overlay MOVEL (arrastar pela barrinha) e MINIMIZAVEL
        // (botao - vira bolinha discreta; tocar na bolinha expande).
        val minimizar = Button(this).apply {
            text = "-"; textSize = 18f
            setBackgroundColor(Color.argb(200, 60, 60, 60)); setTextColor(Color.WHITE)
            setOnClickListener { alternarMinimizado(true) }
        }
        val barrinha = TextView(this).apply {
            text = "== DunkBot (arraste) =="; textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(200, 30, 30, 30)); setPadding(24, 12, 24, 12)
        }
        botaoModo = Button(this).apply {
            text = "MODO: ${modo.name} (tocar troca)"; textSize = 14f
            setBackgroundColor(Color.argb(220, 30, 90, 160)); setTextColor(Color.WHITE)
            setOnClickListener {
                modo = if (modo == ModoBot.ASSISTIDO) ModoBot.AUTOMATICO else ModoBot.ASSISTIDO
                RelatorioSessao.trocaModo(modo)
                text = "MODO: ${modo.name} (tocar troca)"
                try {
                    getSharedPreferences("dunkbot", MODE_PRIVATE).edit()
                        .putString("modo", modo.name).apply()
                } catch (_: Throwable) {}
                if (modo == ModoBot.ASSISTIDO) {
                    try { ToqueService.instancia?.soltarJoystick() } catch (_: Throwable) {}
                }
            }
        }
        val cabecalho = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(barrinha, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(minimizar)
        }
        painelOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(cabecalho); addView(botaoModo); addView(textoDecisao); addView(parar)
        }
        bolinhaOverlay = Button(this).apply {
            text = "BOT"; textSize = 12f
            setBackgroundColor(Color.argb(200, 200, 30, 30)); setTextColor(Color.WHITE)
            visibility = View.GONE
        }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(painelOverlay); addView(bolinhaOverlay)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = largura / 3; y = 8 }
        paramsOverlay = params
        janela?.addView(overlay, params)
        tornarArrastavel(barrinha, aoTocar = null)
        tornarArrastavel(bolinhaOverlay!!, aoTocar = { alternarMinimizado(false) })
      } catch (e: Throwable) {
        // Overlay falhar (ex.: permissao revogada) nao derruba o processo.
        RegistroErro.registrar(this, "BotService.mostrarOverlay", e)
      }
    }

    private fun alternarMinimizado(minimizar: Boolean) {
        painelOverlay?.visibility = if (minimizar) View.GONE else View.VISIBLE
        bolinhaOverlay?.visibility = if (minimizar) View.VISIBLE else View.GONE
    }

    /** Arrastar o overlay pra qualquer canto; toque curto chama aoTocar. */
    private fun tornarArrastavel(alvo: View, aoTocar: (() -> Unit)?) {
        var inicioX = 0; var inicioY = 0
        var toqueX = 0f; var toqueY = 0f
        var arrastou = false
        alvo.setOnTouchListener { _, evento ->
            val params = paramsOverlay ?: return@setOnTouchListener false
            when (evento.action) {
                MotionEvent.ACTION_DOWN -> {
                    inicioX = params.x; inicioY = params.y
                    toqueX = evento.rawX; toqueY = evento.rawY
                    arrastou = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (evento.rawX - toqueX).toInt()
                    val dy = (evento.rawY - toqueY).toInt()
                    if (kotlin.math.abs(dx) > 12 || kotlin.math.abs(dy) > 12) arrastou = true
                    if (arrastou) {
                        params.x = (inicioX + dx).coerceIn(0, largura - 120)
                        params.y = (inicioY + dy).coerceIn(0, altura - 80)
                        try { overlay?.let { janela?.updateViewLayout(it, params) } } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!arrastou) aoTocar?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun pararTudo() {
        // v7: idempotente e blindado - chamar duas vezes (PARAR + onStop da
        // projecao + onDestroy) nao pode crashar.
        if (ativo) {
            RelatorioSessao.evento("SESSAO ENCERRADA (PARAR)")
            RelatorioSessao.persistirAoParar(this)
        }
        ativo = false; rodando = false
        try { ToqueService.instancia?.soltarJoystick() } catch (_: Throwable) {}
        try {
            val ov = overlay
            if (ov != null && ov.parent != null) janela?.removeView(ov)
        } catch (_: Throwable) {}
        overlay = null
        try { telaVirtual?.release() } catch (_: Throwable) {}
        telaVirtual = null
        try { projecao?.stop() } catch (_: Throwable) {}
        projecao = null
        try { leitor?.close() } catch (_: Throwable) {}
        leitor = null
        try { fioCaptura?.quitSafely() } catch (_: Throwable) {}
        fioCaptura = null; handlerCaptura = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        try { stopSelf() } catch (_: Throwable) {}
    }

    override fun onDestroy() { try { pararTudo() } catch (_: Throwable) {}; super.onDestroy() }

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
