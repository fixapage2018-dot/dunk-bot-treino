package br.fixa.dominoestudo;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Leitor clássico da tela, portado de visao/ler_print.py (provado sem erro
 * nos 2 prints 1080x2400 do Fixa). Mesmos limiares e zonas normalizadas:
 * pedra quase branca sobre fundo verde escuro; valor = pontos escuros
 * grandes de cada metade; vez = anel/barra verde-vivo junto ao avatar.
 *
 * Limite honesto (igual ao Python): pontas só nos casos simples provados
 * (mesa vazia, 1 pedra, dupla + 1 ramo). Mesa cheia = pontas null e o
 * cérebro NÃO recomenda. Pedra suspeita (valor > 6 ou proporção estranha,
 * ex.: pedras fundidas) também bloqueia a recomendação.
 */
public final class LeitorTela {

    private static final class Comp {
        int x0, y0, x1, y1, area;
        double cx, cy;
        int w() { return x1 - x0; }
        int h() { return y1 - y0; }
    }

    /** Componentes conexos 8-vizinhos via runs por linha + union-find. */
    private static List<Comp> componentes(boolean[] mask, int w, int h) {
        List<int[]> runs = new ArrayList<>(); // y, x0, x1
        List<Integer> pai = new ArrayList<>();
        List<Integer> anterior = new ArrayList<>();
        for (int y = 0; y < h; y++) {
            List<Integer> atuais = new ArrayList<>();
            int x = 0;
            while (x < w) {
                if (!mask[y * w + x]) { x++; continue; }
                int x0 = x;
                while (x < w && mask[y * w + x]) x++;
                int idx = runs.size();
                runs.add(new int[]{y, x0, x});
                pai.add(idx);
                atuais.add(idx);
                for (int j : anterior) {
                    int[] r = runs.get(j);
                    if (r[1] <= x && x0 <= r[2]) unir(pai, idx, j);
                }
            }
            anterior = atuais;
        }
        Map<Integer, Comp> grupos = new HashMap<>();
        for (int i = 0; i < runs.size(); i++) {
            int[] r = runs.get(i);
            Comp c = grupos.computeIfAbsent(raiz(pai, i), k -> {
                Comp novo = new Comp();
                novo.x0 = Integer.MAX_VALUE; novo.y0 = Integer.MAX_VALUE;
                novo.x1 = Integer.MIN_VALUE; novo.y1 = Integer.MIN_VALUE;
                return novo;
            });
            int larguraRun = r[2] - r[1];
            c.area += larguraRun;
            c.cx += (r[1] + r[2] - 1) * larguraRun / 2.0;
            c.cy += (double) r[0] * larguraRun;
            c.x0 = Math.min(c.x0, r[1]); c.x1 = Math.max(c.x1, r[2]);
            c.y0 = Math.min(c.y0, r[0]); c.y1 = Math.max(c.y1, r[0] + 1);
        }
        List<Comp> saida = new ArrayList<>(grupos.values());
        for (Comp c : saida) { c.cx /= c.area; c.cy /= c.area; }
        return saida;
    }

    private static int raiz(List<Integer> pai, int i) {
        int r = i;
        while (pai.get(r) != r) r = pai.get(r);
        while (pai.get(i) != r) { int prox = pai.get(i); pai.set(i, r); i = prox; }
        return r;
    }

    private static void unir(List<Integer> pai, int a, int b) {
        int ra = raiz(pai, a), rb = raiz(pai, b);
        if (ra != rb) pai.set(rb, ra);
    }

    /** Conta os pontos escuros grandes de cada metade da pedra. */
    private static Pedra lerPedra(int[] px, int larguraTela, Comp c) {
        int w = c.w(), h = c.h();
        boolean[] escuro = new boolean[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int cor = px[(c.y0 + y) * larguraTela + (c.x0 + x)];
                int r = (cor >> 16) & 0xFF, g = (cor >> 8) & 0xFF, b = cor & 0xFF;
                escuro[y * w + x] = Math.max(r, Math.max(g, b)) < 110;
            }
        }
        // Limiar medido nos prints: pontos 143-210 px, centro 41-62 px (1080).
        double limiar = 90.0 * Math.pow(larguraTela / 1080.0, 2);
        boolean vertical = h >= w;
        int[] valores = {0, 0};
        for (Comp ponto : componentes(escuro, w, h)) {
            if (ponto.area < limiar) continue;
            int metade = vertical ? (ponto.cy < h / 2.0 ? 0 : 1)
                                  : (ponto.cx < w / 2.0 ? 0 : 1);
            valores[metade]++;
        }
        double razao = (double) Math.max(w, h) / Math.max(1, Math.min(w, h));
        boolean suspeita = Math.max(valores[0], valores[1]) > 6
                || razao < 1.6 || razao > 2.6;
        return new Pedra(valores[0], valores[1], vertical, suspeita);
    }

    public Leitura ler(Bitmap bmp) {
        long inicio = System.nanoTime();
        int W = bmp.getWidth(), H = bmp.getHeight();
        int[] px = new int[W * H];
        bmp.getPixels(px, 0, W, 0, 0, W, H);

        boolean[] branco = new boolean[W * H];
        boolean[] verdeVivo = new boolean[W * H];
        for (int i = 0; i < px.length; i++) {
            int cor = px[i];
            int r = (cor >> 16) & 0xFF, g = (cor >> 8) & 0xFF, b = cor & 0xFF;
            int maior = Math.max(r, Math.max(g, b));
            int menor = Math.min(r, Math.min(g, b));
            branco[i] = menor > 175 && (maior - menor) < 45;
            verdeVivo[i] = g > 110 && g > r + 45 && g > b + 30;
        }

        Leitura leitura = new Leitura();
        leitura.largura = W;
        leitura.altura = H;

        List<Comp> mao = new ArrayList<>(), mesa = new ArrayList<>();
        List<Comp> versosTopo = new ArrayList<>(), versosEsq = new ArrayList<>(),
                versosDir = new ArrayList<>();
        double areaTotal = (double) W * H;
        for (Comp c : componentes(branco, W, H)) {
            if (c.area < 0.0004 * areaTotal) continue;
            double cx = (c.x0 + c.x1) / 2.0 / W;
            double cy = (c.y0 + c.y1) / 2.0 / H;
            double razao = (double) Math.max(c.w(), c.h()) / Math.max(1, Math.min(c.w(), c.h()));
            if (cy >= 0.68 && cy <= 0.85 && c.h() > c.w() && razao >= 1.6 && razao <= 2.6) {
                mao.add(c);
            } else if (cy < 0.16 && cx >= 0.28 && cx <= 0.78 && c.h() > c.w()) {
                versosTopo.add(c);
            } else if (cx < 0.06 && cy >= 0.25 && cy <= 0.50) {
                versosEsq.add(c);
            } else if (cx > 0.94 && cy >= 0.25 && cy <= 0.50) {
                versosDir.add(c);
            } else if (cy >= 0.20 && cy <= 0.68 && cx >= 0.08 && cx <= 0.92
                    && c.area >= 0.002 * areaTotal) {
                mesa.add(c);
            }
        }
        mao.sort(Comparator.comparingInt(c -> c.x0));
        mesa.sort(Comparator.comparingInt((Comp c) -> c.y0).thenComparingInt(c -> c.x0));

        for (Comp c : mao) leitura.mao.add(lerPedra(px, W, c));
        for (Comp c : mesa) leitura.mesa.add(lerPedra(px, W, c));
        leitura.topo = versosTopo.size();
        leitura.esquerda = versosEsq.size();
        leitura.direita = versosDir.size();

        // Vez: barra fina e larga sob o avatar e/ou anel oco ao redor dele.
        Map<String, double[]> ancoras = new HashMap<>();
        ancoras.put("topo", new double[]{0.23, 0.10});
        ancoras.put("esquerda", new double[]{0.074, 0.218});
        ancoras.put("direita", new double[]{0.915, 0.218});
        ancoras.put("baixo_voce", new double[]{0.085, 0.68});
        Set<String> posicoesVez = new HashSet<>();
        for (Comp c : componentes(verdeVivo, W, H)) {
            boolean barra = c.w() > 0.08 * W && c.h() < 0.01 * H;
            boolean anel = c.w() > 0.08 * W && c.h() > 0.03 * H
                    && (double) c.area / (c.w() * c.h()) < 0.35;
            if (!barra && !anel) continue;
            double cx = (c.x0 + c.x1) / 2.0 / W;
            double cy = (c.y0 + c.y1) / 2.0 / H;
            String melhor = null;
            double melhorDist = Double.MAX_VALUE;
            for (Map.Entry<String, double[]> e : ancoras.entrySet()) {
                double d = Math.pow(e.getValue()[0] - cx, 2) + Math.pow(e.getValue()[1] - cy, 2);
                if (d < melhorDist) { melhorDist = d; melhor = e.getKey(); }
            }
            if (melhor != null) posicoesVez.add(melhor);
        }
        leitura.vez = posicoesVez.size() == 1 ? posicoesVez.iterator().next() : null;

        inferirPontas(leitura);
        validar(leitura);
        leitura.msAnalise = (System.nanoTime() - inicio) / 1_000_000;
        return leitura;
    }

    /** Pontas só nos casos simples provados; o resto volta null com o motivo. */
    private void inferirPontas(Leitura leitura) {
        List<Pedra> mesa = leitura.mesa;
        if (mesa.isEmpty()) {
            leitura.pontas = new ArrayList<>();
            leitura.pontasNota = "mesa vazia";
        } else if (mesa.size() == 1) {
            leitura.pontas = new ArrayList<>();
            leitura.pontas.add(mesa.get(0).a);
            leitura.pontas.add(mesa.get(0).b);
            leitura.pontasNota = "uma pedra na mesa";
        } else if (mesa.size() == 2) {
            Pedra p = mesa.get(0), q = mesa.get(1);
            Pedra dupla = p.carroca() ? p : (q.carroca() ? q : null);
            Pedra outra = dupla == p ? q : p;
            if (dupla != null && dupla.vertical != outra.vertical
                    && outra.tem(dupla.a)) {
                leitura.pontas = new ArrayList<>();
                leitura.pontas.add(dupla.a);
                leitura.pontas.add(dupla.a);
                leitura.pontas.add(outra.outroLado(dupla.a));
                leitura.pontasNota = "dupla com um ramo (4º lado da dupla não provado)";
            }
        }
        if (leitura.pontas == null) {
            leitura.pontasNota = "mesa com " + mesa.size()
                    + " pedras: cadeia ainda não reconstruída nesta versão";
        }
    }

    private void validar(Leitura leitura) {
        if (leitura.mao.isEmpty()) {
            leitura.incertezas.add("não li nenhuma pedra da sua mão (fora da partida?)");
        }
        for (Pedra p : leitura.mao) {
            if (p.suspeita) leitura.incertezas.add("pedra da mão suspeita: " + p.a + "-" + p.b);
        }
        for (Pedra p : leitura.mesa) {
            if (p.suspeita) leitura.incertezas.add(
                    "pedra da mesa suspeita (fundida?): " + p.a + "-" + p.b);
        }
        // Nenhuma pedra se repete no conjunto das 28: repetiu = leitura errada.
        Set<Integer> vistas = new HashSet<>();
        List<Pedra> todas = new ArrayList<>(leitura.mao);
        todas.addAll(leitura.mesa);
        for (Pedra p : todas) {
            if (!p.suspeita && !vistas.add(p.chave())) {
                leitura.incertezas.add("pedra repetida na leitura: " + p);
            }
        }
        if (leitura.vez == null) {
            leitura.incertezas.add("não identifiquei de quem é a vez");
        }
    }
}
