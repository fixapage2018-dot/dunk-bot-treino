package br.fixa.dominoestudo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Diário da sessão em memória; vira o relatório .md que o Fixa manda no chat. */
public final class RegistroSessao {
    private static final List<String> LINHAS = new ArrayList<>();
    private static final int MAX_LINHAS = 3000;
    private static long inicioMs = 0;
    private static String modo = "2x2";

    private RegistroSessao() {}

    public static synchronized void comecar(String modoEscolhido) {
        LINHAS.clear();
        inicioMs = System.currentTimeMillis();
        modo = modoEscolhido;
        registrar("Sessão iniciada — modo " + modo);
    }

    public static synchronized void registrar(String texto) {
        if (inicioMs == 0) inicioMs = System.currentTimeMillis();
        long s = (System.currentTimeMillis() - inicioMs) / 1000;
        LINHAS.add(String.format(Locale.US, "[%02d:%02d] %s", s / 60, s % 60, texto));
        while (LINHAS.size() > MAX_LINHAS) LINHAS.remove(0);
    }

    public static synchronized boolean temConteudo() { return !LINHAS.isEmpty(); }

    public static synchronized String relatorioMarkdown() {
        String data = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        StringBuilder sb = new StringBuilder();
        sb.append("# Relatório de sessão — Dominó Estudo\n\n");
        sb.append("- Data: ").append(data).append('\n');
        sb.append("- Modo: ").append(modo).append('\n');
        sb.append("- App assistido de estudo: lê a tela e recomenda; quem toca é o Fixa.\n\n");
        sb.append("## Eventos\n\n");
        if (LINHAS.isEmpty()) sb.append("(nenhum evento registrado)\n");
        for (String linha : LINHAS) sb.append("- ").append(linha).append('\n');
        return sb.toString();
    }
}
