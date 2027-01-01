package br.fixa.dominoestudo;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileWriter;

/**
 * Tela principal rolável, em pt-BR: diagnóstico, seletor de modo,
 * liberar overlay, iniciar/parar captura e gerar relatório da sessão.
 * Assistido de estudo — o app recomenda, quem toca é o Fixa.
 */
public class MainActivity extends Activity {

    private static final int PEDIDO_CAPTURA = 1001;
    private TextView diagnostico;
    private RadioButton radio2x2;
    private RadioButton radio1x1;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout coluna = new LinearLayout(this);
        coluna.setOrientation(LinearLayout.VERTICAL);
        coluna.setPadding(48, 48, 48, 48);

        TextView titulo = new TextView(this);
        titulo.setText("Dominó Estudo");
        titulo.setTextSize(26);
        coluna.addView(titulo);

        TextView explicacao = new TextView(this);
        explicacao.setText("Assistente de estudo: lê a tela da partida com a sua permissão, "
                + "mostra sua mão, as pontas, as contagens, a vez e a pedra recomendada "
                + "numa janelinha flutuante. Quem toca é você — o app não joga sozinho, "
                + "não usa acessibilidade e não mexe dentro do jogo.\n\n"
                + "Use em treino ou partida combinada com quem sabe do estudo.");
        explicacao.setTextSize(15);
        coluna.addView(explicacao);

        diagnostico = new TextView(this);
        diagnostico.setTextSize(15);
        diagnostico.setPadding(0, 32, 0, 32);
        coluna.addView(diagnostico);

        TextView rotuloModo = new TextView(this);
        rotuloModo.setText("Modo de jogo:");
        rotuloModo.setTextSize(16);
        coluna.addView(rotuloModo);

        RadioGroup grupoModo = new RadioGroup(this);
        radio2x2 = new RadioButton(this);
        radio2x2.setText("2x2 — 7 pedras cada, sem compra, passa sem encaixe");
        radio1x1 = new RadioButton(this);
        radio1x1.setText("1x1 — 7 pedras + compra até encaixar");
        grupoModo.addView(radio2x2);
        grupoModo.addView(radio1x1);
        boolean modo1x1 = preferencias().getBoolean("modo1x1", false);
        (modo1x1 ? radio1x1 : radio2x2).setChecked(true);
        grupoModo.setOnCheckedChangeListener((grupo, id) ->
                preferencias().edit().putBoolean("modo1x1", radio1x1.isChecked()).apply());
        coluna.addView(grupoModo);

        coluna.addView(botao("1. Liberar janelinha flutuante (overlay)", v -> {
            if (Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Overlay já liberado.", Toast.LENGTH_SHORT).show();
            } else {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            }
        }));

        coluna.addView(botao("2. Iniciar captura + janelinha", v -> iniciarCaptura()));

        coluna.addView(botao("Parar captura", v -> {
            Intent parar = new Intent(this, CapturaService.class)
                    .setAction(CapturaService.ACAO_PARAR);
            startService(parar);
            Toast.makeText(this, "Captura parada. O relatório continua guardado.",
                    Toast.LENGTH_SHORT).show();
            atualizarDiagnostico();
        }));

        coluna.addView(botao("Gerar relatório da sessão (.md)", v -> gerarRelatorio()));

        TextView comoTestar = new TextView(this);
        comoTestar.setText("\nComo testar:\n"
                + "1. Libere a janelinha e inicie a captura (o Android pede permissão).\n"
                + "2. Abra o dominó numa mão de treino/combinada.\n"
                + "3. A janelinha tem que mostrar sua mão lida igual às pedras da tela, "
                + "as contagens e a vez. Na sua vez, com mesa de até 2 pedras, ela recomenda "
                + "pedra + ponta; com mesa cheia ela diz que não reconstruiu e NÃO chuta.\n"
                + "4. Arraste a janelinha pelo título; Minimizar esconde o texto; PARAR encerra.\n"
                + "5. No fim da mão, gere o relatório e mande no chat.");
        comoTestar.setTextSize(14);
        coluna.addView(comoTestar);

        ScrollView rolagem = new ScrollView(this);
        rolagem.addView(coluna, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(rolagem);
    }

    private Button botao(String texto, android.view.View.OnClickListener acao) {
        Button b = new Button(this);
        b.setText(texto);
        b.setOnClickListener(acao);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = 24;
        b.setLayoutParams(params);
        return b;
    }

    private SharedPreferences preferencias() {
        return getSharedPreferences("domino-estudo", MODE_PRIVATE);
    }

    private String modoEscolhido() { return radio1x1.isChecked() ? "1x1" : "2x2"; }

    private void iniciarCaptura() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Primeiro libere a janelinha flutuante (botão 1).",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
        MediaProjectionManager gerente =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(gerente.createScreenCaptureIntent(), PEDIDO_CAPTURA);
    }

    @Override protected void onActivityResult(int pedido, int resultado, Intent dados) {
        super.onActivityResult(pedido, resultado, dados);
        if (pedido != PEDIDO_CAPTURA) return;
        if (resultado != RESULT_OK || dados == null) {
            Toast.makeText(this, "Permissão de captura negada — nada foi iniciado.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Intent servico = new Intent(this, CapturaService.class);
        servico.putExtra(CapturaService.EXTRA_RESULT_CODE, resultado);
        servico.putExtra(CapturaService.EXTRA_RESULT_DATA, dados);
        servico.putExtra(CapturaService.EXTRA_MODO, modoEscolhido());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(servico);
        } else {
            startService(servico);
        }
        Toast.makeText(this, "Captura iniciando — abra o dominó.", Toast.LENGTH_LONG).show();
    }

    private void gerarRelatorio() {
        if (!RegistroSessao.temConteudo()) {
            Toast.makeText(this, "Nenhuma sessão registrada ainda. Inicie a captura primeiro.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        String markdown = RegistroSessao.relatorioMarkdown();
        try {
            File pasta = getExternalFilesDir(null);
            File arquivo = new File(pasta, "relatorio-domino-estudo.md");
            try (FileWriter escritor = new FileWriter(arquivo)) {
                escritor.write(markdown);
            }
            Intent compartilhar = new Intent(Intent.ACTION_SEND);
            compartilhar.setType("text/plain");
            compartilhar.putExtra(Intent.EXTRA_SUBJECT, "Relatório — Dominó Estudo");
            compartilhar.putExtra(Intent.EXTRA_TEXT, markdown);
            startActivity(Intent.createChooser(compartilhar, "Mandar relatório"));
            Toast.makeText(this, "Relatório salvo em " + arquivo.getAbsolutePath(),
                    Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Falha ao gerar relatório: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        atualizarDiagnostico();
    }

    private void atualizarDiagnostico() {
        if (diagnostico == null) return;
        boolean overlay = Settings.canDrawOverlays(this);
        String quadro = CapturaService.ultimoQuadroMs == 0 ? "nenhum ainda"
                : ((System.currentTimeMillis() - CapturaService.ultimoQuadroMs) / 1000) + " s atrás";
        diagnostico.setText("Diagnóstico:\n"
                + "• Janelinha flutuante liberada: " + (overlay ? "SIM" : "NÃO") + "\n"
                + "• Captura ativa: " + (CapturaService.capturaAtiva ? "SIM" : "NÃO") + "\n"
                + "• Resolução da captura: "
                + (CapturaService.resolucao.isEmpty() ? "—" : CapturaService.resolucao) + "\n"
                + "• Último quadro: " + quadro + "\n"
                + "• Último erro: "
                + (CapturaService.ultimoErro.isEmpty() ? "nenhum" : CapturaService.ultimoErro));
    }
}
