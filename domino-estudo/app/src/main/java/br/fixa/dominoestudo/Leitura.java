package br.fixa.dominoestudo;

import java.util.ArrayList;
import java.util.List;

/** Resultado de ler um quadro da tela. Incerteza nunca vira chute. */
public final class Leitura {
    public final List<Pedra> mao = new ArrayList<>();
    public final List<Pedra> mesa = new ArrayList<>();
    /** Pontas abertas confiáveis; null = cadeia não reconstruída. */
    public List<Integer> pontas = null;
    public String pontasNota = "";
    /** Pedras dos outros pelos versos: topo, esquerda, direita (-1 = não lido). */
    public int topo = -1, esquerda = -1, direita = -1;
    /** "topo", "esquerda", "direita", "baixo_voce" ou null se ambíguo/ausente. */
    public String vez = null;
    public final List<String> incertezas = new ArrayList<>();
    public int largura, altura;
    public long msAnalise;

    public boolean suaVez() { return "baixo_voce".equals(vez); }

    public String vezPtBr() {
        if (vez == null) return "não identifiquei";
        switch (vez) {
            case "baixo_voce": return "VOCÊ";
            case "topo": return "parceiro (topo)";
            case "esquerda": return "esquerda";
            case "direita": return "direita";
            default: return vez;
        }
    }

    /** Assinatura para confirmar a mesma leitura em quadros consecutivos. */
    public String assinatura() {
        StringBuilder sb = new StringBuilder();
        sb.append("mao:");
        for (Pedra p : mao) sb.append(p).append(',');
        sb.append("|mesa:");
        for (Pedra p : mesa) sb.append(p).append(p.vertical ? 'v' : 'h').append(',');
        sb.append("|pontas:").append(pontas);
        sb.append("|cont:").append(topo).append(',').append(esquerda).append(',').append(direita);
        sb.append("|vez:").append(vez);
        return sb.toString();
    }

    public String resumo() {
        StringBuilder sb = new StringBuilder();
        sb.append("Mão: ").append(mao.isEmpty() ? "não li" : juntar(mao)).append('\n');
        sb.append("Mesa: ").append(mesa.size()).append(" pedra(s)");
        if (!mesa.isEmpty()) sb.append(" — ").append(juntar(mesa));
        sb.append('\n');
        sb.append("Pontas: ").append(pontas == null ? "não reconstruí" : pontas.toString()).append('\n');
        sb.append("Outros: topo ").append(txt(topo))
          .append(" · esq ").append(txt(esquerda))
          .append(" · dir ").append(txt(direita)).append('\n');
        sb.append("Vez: ").append(vezPtBr());
        return sb.toString();
    }

    private static String txt(int n) { return n < 0 ? "?" : String.valueOf(n); }

    static String juntar(List<Pedra> pedras) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pedras.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(pedras.get(i));
        }
        return sb.toString();
    }
}
