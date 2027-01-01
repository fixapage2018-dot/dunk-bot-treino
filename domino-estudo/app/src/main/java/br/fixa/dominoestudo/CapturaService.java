package br.fixa.dominoestudo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;

/**
 * Serviço em primeiro plano: captura a tela (MediaProjection, retrato,
 * tela inteira, VirtualDisplay criado uma vez), lê o dominó ~3x/s e mostra
 * leitura + recomendação num overlay móvel/minimizável.
 *
 * Assistido de estudo: NENHUM toque automático, nenhuma acessibilidade.
 * Quadro parado ou leitura incerta = para de recomendar e diz o motivo.
 */
public class CapturaService extends Service {

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_MODO = "modo";
    public static final String ACAO_PARAR = "br.fixa.dominoestudo.PARAR";

    // Estado para o diagnóstico da MainActivity.
    public static volatile boolean capturaAtiva = false;
    public static volatile String ultimoErro = "";
    public static volatile long ultimoQuadroMs = 0;
    public static volatile String resolucao = "";

    private static final long INTERVALO_MS = 350;
    private static final long QUADRO_PARADO_MS = 2500;

    private MediaProjection projecao;
    private VirtualDisplay telaVirtual;
    private ImageReader leitorImagens;
    private HandlerThread threadAnalise;
    private Handler handlerAnalise;
    private Handler handlerUi;
    private WindowManager janela;
    private LinearLayout overlay;
    private TextView textoOverlay;
    private Button botaoMinimizar;
    private boolean minimizado = false;
    private WindowManager.LayoutParams paramsOverlay;

    private Cerebro cerebro;
    private String modo = "2x2";
    private String ultimaAssinatura = "";
    private int quadrosIguais = 0;
    private String ultimoTextoRegistrado = "";

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACAO_PARAR.equals(intent.getAction())) {
            pararTudo("parado pelo botão PARAR");
            return START_NOT_STICKY;
        }
        if (capturaAtiva) return START_NOT_STICKY;
        try {
            modo = intent != null && intent.hasExtra(EXTRA_MODO)
                    ? intent.getStringExtra(EXTRA_MODO) : "2x2";
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            iniciar(resultCode, resultData);
        } catch (Exception e) {
            ultimoErro = "Falha ao iniciar captura: " + e.getMessage();
            RegistroSessao.registrar(ultimoErro);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void iniciar(int resultCode, Intent resultData) {
        criarCanalNotificacao();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notificacao(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, notificacao());
        }

        MediaProjectionManager gerente =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projecao = gerente.getMediaProjection(resultCode, resultData);
        projecao.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { pararTudo("captura encerrada pelo sistema"); }
        }, new Handler(getMainLooper()));

        DisplayMetrics metricas = new DisplayMetrics();
        janela = (WindowManager) getSystemService(WINDOW_SERVICE);
        janela.getDefaultDisplay().getRealMetrics(metricas);
        int largura = metricas.widthPixels;
        int altura = metricas.heightPixels;
        resolucao = largura + "x" + altura;

        leitorImagens = ImageReader.newInstance(largura, altura, PixelFormat.RGBA_8888, 2);
        telaVirtual = projecao.createVirtualDisplay(
                "DominoEstudo", largura, altura, metricas.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                leitorImagens.getSurface(), null, null);

        cerebro = new Cerebro(modo);
        RegistroSessao.comecar(modo);
        montarOverlay();
        capturaAtiva = true;
        ultimoQuadroMs = System.currentTimeMillis();
        ultimoErro = "";

        threadAnalise = new HandlerThread("analise-domino");
        threadAnalise.start();
        handlerAnalise = new Handler(threadAnalise.getLooper());
        handlerUi = new Handler(getMainLooper());
        handlerAnalise.post(this::analisarQuadro);
        handlerUi.post(this::vigiarQuadroParado);
        RegistroSessao.registrar("Captura ativa em " + resolucao + " (modo " + modo + ")");
    }

    // ------------------------------------------------------------ análise
    private void analisarQuadro() {
        if (!capturaAtiva) return;
        try {
            Image imagem = leitorImagens.acquireLatestImage();
            if (imagem != null) {
                Bitmap bmp = bitmapDaImagem(imagem);
                imagem.close();
                if (bmp != null) {
                    ultimoQuadroMs = System.currentTimeMillis();
                    Leitura leitura = new LeitorTela().ler(bmp);
                    bmp.recycle();
                    processar(leitura);
                }
            }
        } catch (Exception e) {
            ultimoErro = "Erro de análise: " + e.getMessage();
        }
        if (capturaAtiva && handlerAnalise != null) {
            handlerAnalise.postDelayed(this::analisarQuadro, INTERVALO_MS);
        }
    }

    private Bitmap bitmapDaImagem(Image imagem) {
        Image.Plane plano = imagem.getPlanes()[0];
        ByteBuffer buffer = plano.getBuffer();
        int pixelStride = plano.getPixelStride();
        int rowStride = plano.getRowStride();
        int largura = imagem.getWidth(), altura = imagem.getHeight();
        int larguraComPadding = largura + (rowStride - pixelStride * largura) / pixelStride;
        Bitmap bmp = Bitmap.createBitmap(larguraComPadding, altura, Bitmap.Config.ARGB_8888);
        bmp.copyPixelsFromBuffer(buffer);
        if (larguraComPadding == largura) return bmp;
        Bitmap cortado = Bitmap.createBitmap(bmp, 0, 0, largura, altura);
        bmp.recycle();
        return cortado;
    }

    private void processar(Leitura leitura) {
        String assinatura = leitura.assinatura();
        if (assinatura.equals(ultimaAssinatura)) {
            quadrosIguais++;
        } else {
            ultimaAssinatura = assinatura;
            quadrosIguais = 1;
        }
        // Só alimenta inferência/recomendação com leitura confirmada em
        // 2 quadros consecutivos (animação de jogada não vira decisão).
        boolean confirmada = quadrosIguais >= 2;
        String recomendacao;
        if (confirmada) {
            cerebro.observar(leitura);
            recomendacao = cerebro.recomendar(leitura).texto;
        } else {
            recomendacao = "Confirmando leitura…";
        }

        long idadeMs = System.currentTimeMillis() - ultimoQuadroMs;
        String texto = "Dominó Estudo (" + modo + ") · " + resolucao
                + " · quadro há " + idadeMs + " ms · análise " + leitura.msAnalise + " ms\n"
                + leitura.resumo() + "\n"
                + "➜ " + recomendacao;
        if (confirmada && !texto.equals(ultimoTextoRegistrado)) {
            ultimoTextoRegistrado = texto;
            RegistroSessao.registrar(leitura.resumo().replace('\n', ' ')
                    + " | " + recomendacao);
        }
        handlerUi.post(() -> {
            if (textoOverlay != null && !minimizado) textoOverlay.setText(texto);
        });
    }

    private void vigiarQuadroParado() {
        if (!capturaAtiva) return;
        long idade = System.currentTimeMillis() - ultimoQuadroMs;
        if (idade > QUADRO_PARADO_MS && textoOverlay != null && !minimizado) {
            textoOverlay.setText("Dominó Estudo (" + modo + ")\n"
                    + "⚠ Quadro parado há " + (idade / 1000) + " s — sem recomendação.\n"
                    + "Se a tela não mudou, mexa no jogo; se travou, toque PARAR e inicie de novo.");
        }
        handlerUi.postDelayed(this::vigiarQuadroParado, 1000);
    }

    // ------------------------------------------------------------ overlay
    private void montarOverlay() {
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        // Fundo escuro e texto laranja: não vira "pedra branca" nem
        // "verde-vivo" na própria captura.
        overlay.setBackgroundColor(0xE61A1A1A);
        overlay.setPadding(24, 16, 24, 16);

        LinearLayout cabecalho = new LinearLayout(this);
        cabecalho.setOrientation(LinearLayout.HORIZONTAL);
        TextView titulo = new TextView(this);
        titulo.setText("⠿ Dominó Estudo");
        titulo.setTextColor(0xFFFFB74D);
        titulo.setTextSize(15);
        titulo.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        botaoMinimizar = new Button(this);
        botaoMinimizar.setText("Minimizar");
        botaoMinimizar.setOnClickListener(v -> alternarMinimizado());
        Button botaoParar = new Button(this);
        botaoParar.setText("PARAR");
        botaoParar.setOnClickListener(v -> pararTudo("parado pelo botão PARAR do overlay"));
        cabecalho.addView(titulo);
        cabecalho.addView(botaoMinimizar);
        cabecalho.addView(botaoParar);
        overlay.addView(cabecalho);

        textoOverlay = new TextView(this);
        textoOverlay.setText("Lendo a tela… abra a partida de dominó.");
        textoOverlay.setTextColor(0xFFFFCC80);
        textoOverlay.setTextSize(14);
        overlay.addView(textoOverlay);

        paramsOverlay = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        paramsOverlay.gravity = Gravity.TOP | Gravity.START;
        // Posição inicial segura: meio da tela, longe da mão (embaixo)
        // e dos avatares/contadores (topo e laterais altas).
        DisplayMetrics metricas = getResources().getDisplayMetrics();
        paramsOverlay.x = 16;
        paramsOverlay.y = (int) (metricas.heightPixels * 0.42);
        paramsOverlay.width = (int) (metricas.widthPixels * 0.72);

        // Arrastar pelo cabeçalho.
        cabecalho.setOnTouchListener(new View.OnTouchListener() {
            private int inicialX, inicialY;
            private float toqueX, toqueY;
            @Override public boolean onTouch(View v, MotionEvent evento) {
                switch (evento.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        inicialX = paramsOverlay.x;
                        inicialY = paramsOverlay.y;
                        toqueX = evento.getRawX();
                        toqueY = evento.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        paramsOverlay.x = inicialX + (int) (evento.getRawX() - toqueX);
                        paramsOverlay.y = inicialY + (int) (evento.getRawY() - toqueY);
                        janela.updateViewLayout(overlay, paramsOverlay);
                        return true;
                    default:
                        return false;
                }
            }
        });

        janela.addView(overlay, paramsOverlay);
    }

    private void alternarMinimizado() {
        minimizado = !minimizado;
        textoOverlay.setVisibility(minimizado ? View.GONE : View.VISIBLE);
        botaoMinimizar.setText(minimizado ? "Maximizar" : "Minimizar");
    }

    // ------------------------------------------------------------ parada
    private void pararTudo(String motivo) {
        if (!capturaAtiva && overlay == null) { stopSelf(); return; }
        capturaAtiva = false;
        RegistroSessao.registrar("Sessão encerrada: " + motivo);
        try { if (overlay != null) janela.removeView(overlay); } catch (Exception ignored) {}
        overlay = null;
        try { if (telaVirtual != null) telaVirtual.release(); } catch (Exception ignored) {}
        try { if (leitorImagens != null) leitorImagens.close(); } catch (Exception ignored) {}
        try { if (projecao != null) projecao.stop(); } catch (Exception ignored) {}
        if (threadAnalise != null) threadAnalise.quitSafely();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        capturaAtiva = false;
        super.onDestroy();
    }

    // ------------------------------------------------------------ notificação
    private void criarCanalNotificacao() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel canal = new NotificationChannel(
                    "captura", "Captura do Dominó Estudo",
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager gerente = getSystemService(NotificationManager.class);
            if (gerente != null) gerente.createNotificationChannel(canal);
        }
    }

    private Notification notificacao() {
        Intent parar = new Intent(this, CapturaService.class).setAction(ACAO_PARAR);
        PendingIntent pararPendente = PendingIntent.getService(
                this, 0, parar,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder construtor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, "captura")
                : new Notification.Builder(this);
        return construtor
                .setContentTitle("Dominó Estudo lendo a tela")
                .setContentText("Assistido de estudo — quem toca é você.")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "PARAR", pararPendente)
                .setOngoing(true)
                .build();
    }
}
