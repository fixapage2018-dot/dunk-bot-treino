package br.fixa.dominoestudo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Cérebro enxuto do APK assistido (Java puro, sem Android — testável fora).
 *
 * O que entrou do motor Python (workspace/domino-estudo/motor/):
 *  - regras dos dois modos (2x2 sem compra/passa; 1x1 com 7 + compra até
 *    encaixar, regra do Fixa), contagem das 28 pedras;
 *  - heurística de movimento adaptada de busca.pontuar_movimento;
 *  - simulação leve: amostra mãos alheias/monte entre as pedras não vistas
 *    (respeitando contagens e quem já passou num número) e joga o resto da
 *    mão com política heurística, como um PIMC pequeno;
 *  - inferência de passe: quem passou não tinha os números das pontas.
 *
 * O que NÃO entrou (sem fingir paridade com o Python):
 *  - determinizações exatamente consistentes com todo o histórico temporal
 *    de passes/compras (inferencia.py) — aqui a amostragem é aproximada;
 *  - solver exato de fim de mão e enumeração de mundos;
 *  - sinalização do parceiro e leitura da escolha entre pedras jogáveis.
 * Força medida é a do motor Python; este cérebro ainda não foi medido.
 */
public final class Cerebro {

    public static final class Resultado {
        public final String texto;       // recomendação ou explicação
        public final boolean recomenda;  // false = só explica, não indica jogada
        Resultado(String texto, boolean recomenda) {
            this.texto = texto;
            this.recomenda = recomenda;
        }
    }

    private final boolean doisPorDois;
    private final Random rng = new Random(20261231L);
    /** Números que cada posição já provou não ter (passou com essas pontas). */
    private final Map<String, Set<Integer>> naoTem = new HashMap<>();
    private Leitura anterior = null;

    public Cerebro(String modo) {
        this.doisPorDois = !"1x1".equals(modo);
    }

    /** Alimenta a inferência com leituras confirmadas (mudança de estado). */
    public void observar(Leitura atual) {
        if (anterior != null && doisPorDois
                && anterior.vez != null && atual.vez != null
                && !anterior.vez.equals(atual.vez)
                && anterior.mesa.size() == atual.mesa.size()
                && anterior.pontas != null && !anterior.pontas.isEmpty()) {
            // A vez andou, ninguém jogou pedra: quem estava na vez passou,
            // logo não tinha nenhum número das pontas.
            Set<Integer> conjunto = naoTem.computeIfAbsent(anterior.vez, k -> new HashSet<>());
            conjunto.addAll(anterior.pontas);
            RegistroSessao.registrar("Inferência: " + anterior.vez
                    + " passou — não tem " + anterior.pontas);
        }
        if (anterior == null || !anterior.assinatura().equals(atual.assinatura())) {
            anterior = atual;
        }
    }

    public Resultado recomendar(Leitura leitura) {
        if (!leitura.incertezas.isEmpty()) {
            return new Resultado("Não recomendo: " + leitura.incertezas.get(0), false);
        }
        if (leitura.pontas == null) {
            return new Resultado("Não recomendo: " + leitura.pontasNota
                    + ". Mostro só a leitura.", false);
        }
        if (!leitura.suaVez()) {
            return new Resultado("Aguardando: vez de " + leitura.vezPtBr() + ".", false);
        }
        if (leitura.pontas.isEmpty()) return abertura(leitura);

        List<int[]> legais = movimentosLegais(leitura.mao, leitura.pontas);
        if (legais.isEmpty()) {
            return doisPorDois
                    ? new Resultado("Sem encaixe nas pontas " + leitura.pontas
                            + ": passa a vez.", true)
                    : new Resultado("Sem encaixe nas pontas " + leitura.pontas
                            + ": compra até achar pedra que encaixa.", true);
        }
        if (legais.size() == 1) {
            int[] m = legais.get(0);
            return new Resultado("Só uma jogada: " + leitura.mao.get(m[0])
                    + " na ponta " + leitura.pontas.get(m[1]) + ".", true);
        }

        double[] valores = simular(leitura, legais);
        int melhor = 0;
        for (int i = 1; i < legais.size(); i++) {
            if (valores[i] > valores[melhor]) melhor = i;
        }
        Pedra pedra = leitura.mao.get(legais.get(melhor)[0]);
        int ponta = leitura.pontas.get(legais.get(melhor)[1]);
        List<Integer> novasPontas = aplicar(leitura.pontas, pedra, legais.get(melhor)[1]);
        return new Resultado("Joga " + pedra + " na ponta " + ponta
                + " — livra " + pedra.pontos() + " pintas"
                + (pedra.carroca() ? ", sai da carroça" : "")
                + ", pontas viram " + novasPontas
                + " (simulação leve: margem média "
                + String.format(java.util.Locale.US, "%+.1f", valores[melhor]) + ").", true);
    }

    private Resultado abertura(Leitura leitura) {
        for (Pedra p : leitura.mao) {
            if (p.a == 6 && p.b == 6) {
                return new Resultado("Mesa vazia e o 6-6 é seu: abre com ele.", true);
            }
        }
        if (doisPorDois) {
            return new Resultado("Mesa vazia sem o 6-6 na sua mão: quem abre "
                    + "é quem tem o 6-6. Se a vez é sua, a leitura pode estar errada.", false);
        }
        Pedra melhor = null;
        double melhorNota = Double.NEGATIVE_INFINITY;
        for (Pedra p : leitura.mao) {
            double nota = p.pontos() + 1.2 * contarCom(leitura.mao, p.a)
                    + 1.2 * contarCom(leitura.mao, p.b) + (p.carroca() ? 2.5 : 0);
            if (nota > melhorNota) { melhorNota = nota; melhor = p; }
        }
        return new Resultado("Abre com " + melhor + " — pedra pesada e com saída na mão.", true);
    }

    private int contarCom(List<Pedra> mao, int numero) {
        int n = 0;
        for (Pedra p : mao) if (p.tem(numero)) n++;
        return n;
    }

    /** Movimentos legais: pares {índice na mão, índice da ponta}. */
    static List<int[]> movimentosLegais(List<Pedra> mao, List<Integer> pontas) {
        List<int[]> saida = new ArrayList<>();
        Set<String> vistos = new HashSet<>();
        for (int i = 0; i < mao.size(); i++) {
            for (int j = 0; j < pontas.size(); j++) {
                if (!mao.get(i).tem(pontas.get(j))) continue;
                // Pontas com o mesmo valor são a mesma jogada.
                if (!vistos.add(i + "@" + pontas.get(j))) continue;
                saida.add(new int[]{i, j});
            }
        }
        return saida;
    }

    static List<Integer> aplicar(List<Integer> pontas, Pedra pedra, int indicePonta) {
        List<Integer> novas = new ArrayList<>(pontas);
        novas.set(indicePonta, pedra.outroLado(pontas.get(indicePonta)));
        return novas;
    }

    /** Heurística adaptada de busca.pontuar_movimento do motor Python. */
    static double pontuar(List<Pedra> mao, List<Integer> pontas, int[] movimento) {
        Pedra pedra = mao.get(movimento[0]);
        List<Pedra> restante = new ArrayList<>(mao);
        restante.remove(movimento[0]);
        if (restante.isEmpty()) return 1000.0; // batida
        List<Integer> novas = aplicar(pontas, pedra, movimento[1]);
        double nota = pedra.pontos();
        if (pedra.carroca()) nota += 2.5;
        if (new HashSet<>(novas).size() == 1) nota += 3.0; // pontas iguais: controle
        int flexiveis = 0, pontosRestantes = 0;
        for (Pedra p : restante) {
            pontosRestantes += p.pontos();
            boolean encaixa = false;
            for (int ponta : novas) if (p.tem(ponta)) encaixa = true;
            if (encaixa) flexiveis++;
            if (p.carroca() && !novas.contains(p.a)) nota -= 0.35 * p.pontos();
        }
        nota += 1.2 * flexiveis - 0.15 * pontosRestantes;
        return nota;
    }

    // ---------------------------------------------------------- simulação leve
    /**
     * Amostra mundos entre as pedras não vistas e joga o resto da mão.
     * Jogadores: 0 = você, 1 = direita, 2 = topo (parceiro), 3 = esquerda.
     * No 1x1: 0 = você, 1 = oponente (topo), resto é monte de compra.
     */
    private double[] simular(Leitura leitura, List<int[]> legais) {
        Set<Integer> vistas = new HashSet<>();
        for (Pedra p : leitura.mao) vistas.add(p.chave());
        for (Pedra p : leitura.mesa) vistas.add(p.chave());
        List<Pedra> naoVistas = new ArrayList<>();
        for (int chave = 0; chave < 28; chave++) {
            if (!vistas.contains(chave)) naoVistas.add(Pedra.daChave(chave));
        }

        int[] tamanhos;
        if (doisPorDois) {
            tamanhos = new int[]{0, Math.max(0, leitura.direita),
                    Math.max(0, leitura.topo), Math.max(0, leitura.esquerda)};
        } else {
            tamanhos = new int[]{0, Math.max(0, leitura.topo)};
        }
        int somaAlheia = 0;
        for (int t : tamanhos) somaAlheia += t;
        boolean contagensBatem = doisPorDois
                ? somaAlheia == naoVistas.size()
                : somaAlheia <= naoVistas.size();

        double[] somas = new double[legais.size()];
        if (!contagensBatem) {
            // Contagem não fecha: cai para a heurística pura, sem inventar mundo.
            for (int i = 0; i < legais.size(); i++) {
                somas[i] = pontuar(leitura.mao, leitura.pontas, legais.get(i));
            }
            return somas;
        }

        String[] posicoes = {"baixo_voce", "direita", "topo", "esquerda"};
        long limite = System.nanoTime() + 300_000_000L; // teto de 300 ms
        int mundos = 0;
        while (mundos < 160) {
            List<List<Pedra>> maosAlheias = amostrar(naoVistas, tamanhos, posicoes);
            if (maosAlheias == null) break;
            List<Pedra> monte = new ArrayList<>(maosAlheias.remove(maosAlheias.size() - 1));
            for (int i = 0; i < legais.size(); i++) {
                List<List<Pedra>> maos = new ArrayList<>();
                maos.add(new ArrayList<>(leitura.mao));
                for (int j = 1; j < tamanhos.length; j++) {
                    maos.add(new ArrayList<>(maosAlheias.get(j)));
                }
                int[] m = legais.get(i);
                Pedra pedra = maos.get(0).remove(m[0]);
                List<Integer> pontas = aplicar(leitura.pontas, pedra, m[1]);
                somas[i] += maos.get(0).isEmpty()
                        ? margemBatida(maos, 0)
                        : playout(maos, new ArrayList<>(monte), pontas, 1 % maos.size());
            }
            mundos++;
            if (mundos >= 24 && System.nanoTime() > limite) break;
        }
        if (mundos == 0) {
            for (int i = 0; i < legais.size(); i++) {
                somas[i] = pontuar(leitura.mao, leitura.pontas, legais.get(i));
            }
            return somas;
        }
        for (int i = 0; i < somas.length; i++) somas[i] /= mundos;
        return somas;
    }

    /** Distribui as não vistas; último elemento devolvido é o monte. */
    private List<List<Pedra>> amostrar(List<Pedra> naoVistas, int[] tamanhos,
                                       String[] posicoes) {
        for (int tentativa = 0; tentativa < 40; tentativa++) {
            List<Pedra> embaralhadas = new ArrayList<>(naoVistas);
            for (int i = embaralhadas.size() - 1; i > 0; i--) {
                int j = rng.nextInt(i + 1);
                Pedra tmp = embaralhadas.get(i);
                embaralhadas.set(i, embaralhadas.get(j));
                embaralhadas.set(j, tmp);
            }
            List<List<Pedra>> maos = new ArrayList<>();
            maos.add(new ArrayList<>());
            int pos = 0;
            boolean ok = true;
            for (int jogador = 1; jogador < tamanhos.length; jogador++) {
                List<Pedra> mao = new ArrayList<>(
                        embaralhadas.subList(pos, pos + tamanhos[jogador]));
                pos += tamanhos[jogador];
                Set<Integer> proibidos = naoTem.get(posicoes[jogador]);
                if (proibidos != null) {
                    for (Pedra p : mao) {
                        if (proibidos.contains(p.a) || proibidos.contains(p.b)) ok = false;
                    }
                }
                maos.add(mao);
            }
            if (!ok) continue;
            maos.add(new ArrayList<>(embaralhadas.subList(pos, embaralhadas.size())));
            return maos;
        }
        return null;
    }

    private double playout(List<List<Pedra>> maos, List<Pedra> monte,
                           List<Integer> pontas, int vez) {
        int n = maos.size();
        int passes = 0;
        for (int passo = 0; passo < 200; passo++) {
            List<int[]> legais = movimentosLegais(maos.get(vez), pontas);
            if (legais.isEmpty()) {
                if (!doisPorDois && !monte.isEmpty()) {
                    boolean achou = false;
                    while (!monte.isEmpty()) {
                        Pedra comprada = monte.remove(0);
                        maos.get(vez).add(comprada);
                        boolean encaixa = false;
                        for (int ponta : pontas) if (comprada.tem(ponta)) encaixa = true;
                        if (encaixa) { achou = true; break; }
                    }
                    if (achou) continue;
                }
                passes++;
                if (passes >= n) return margemTrancamento(maos);
                vez = (vez + 1) % n;
                continue;
            }
            int[] escolhido = legais.get(0);
            if (legais.size() > 1 && rng.nextDouble() >= 0.12) {
                double melhorNota = Double.NEGATIVE_INFINITY;
                for (int[] m : legais) {
                    double nota = pontuar(maos.get(vez), pontas, m) + rng.nextDouble() * 1.5;
                    if (nota > melhorNota) { melhorNota = nota; escolhido = m; }
                }
            } else if (legais.size() > 1) {
                escolhido = legais.get(rng.nextInt(legais.size()));
            }
            Pedra pedra = maos.get(vez).remove(escolhido[0]);
            pontas = aplicar(pontas, pedra, escolhido[1]);
            if (maos.get(vez).isEmpty()) return margemBatida(maos, vez);
            passes = 0;
            vez = (vez + 1) % n;
        }
        return margemTrancamento(maos);
    }

    /** Margem da sua dupla quando {@code batedor} esvazia a mão. */
    private double margemBatida(List<List<Pedra>> maos, int batedor) {
        int adversarios = 0, parceiroEeu = 0;
        for (int j = 0; j < maos.size(); j++) {
            int pontos = 0;
            for (Pedra p : maos.get(j)) pontos += p.pontos();
            if (doisPorDois ? (j % 2 != batedor % 2) : j != batedor) adversarios += pontos;
            else if (j != batedor) parceiroEeu += pontos;
        }
        double margem = adversarios;
        if (doisPorDois ? batedor % 2 != 0 : batedor != 0) margem = -adversarios;
        // Bônus pequeno por vencer a mão (desempate), como no motor Python.
        return margem + (margem >= 0 ? 3 : -3);
    }

    private double margemTrancamento(List<List<Pedra>> maos) {
        int minhaDupla = 0, outraDupla = 0;
        for (int j = 0; j < maos.size(); j++) {
            int pontos = 0;
            for (Pedra p : maos.get(j)) pontos += p.pontos();
            if (doisPorDois ? j % 2 == 0 : j == 0) minhaDupla += pontos;
            else outraDupla += pontos;
        }
        if (minhaDupla == outraDupla) return 0;
        // Quem tem menos pintas vence e marca a diferença.
        return minhaDupla < outraDupla
                ? (outraDupla - minhaDupla) + 3
                : -((minhaDupla - outraDupla) + 3);
    }
}
