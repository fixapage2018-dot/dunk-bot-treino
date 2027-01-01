import br.fixa.dominoestudo.Cerebro;
import br.fixa.dominoestudo.Leitura;
import br.fixa.dominoestudo.Pedra;

import java.util.Arrays;

/**
 * Testes da lógica pura (Pedra/Leitura/Cerebro), sem Android.
 * Rodar onde houver JDK:
 *   javac -d /tmp/classes app/src/main/java/br/fixa/dominoestudo/Pedra.java \
 *     app/src/main/java/br/fixa/dominoestudo/Leitura.java \
 *     app/src/main/java/br/fixa/dominoestudo/RegistroSessao.java \
 *     app/src/main/java/br/fixa/dominoestudo/Cerebro.java testes/TesteCerebro.java
 *   java -cp /tmp/classes TesteCerebro
 */
public class TesteCerebro {
    private static int falhas = 0;

    private static void confere(String nome, boolean condicao) {
        System.out.println((condicao ? "OK   " : "FALHA") + " " + nome);
        if (!condicao) falhas++;
    }

    private static Leitura leituraBase() {
        Leitura l = new Leitura();
        // Mão dos prints do Fixa.
        int[][] mao = {{1,2},{2,5},{0,3},{3,5},{2,2},{3,4},{0,4}};
        for (int[] p : mao) l.mao.add(new Pedra(p[0], p[1], true, false));
        l.mesa.add(new Pedra(6, 6, false, false));
        l.mesa.add(new Pedra(0, 6, true, false));
        l.pontas = Arrays.asList(6, 6, 0);
        l.topo = 6; l.esquerda = 7; l.direita = 6;
        l.vez = "baixo_voce";
        return l;
    }

    public static void main(String[] args) {
        // Chaves 0..27 únicas e reversíveis.
        boolean[] vistas = new boolean[28];
        boolean chavesOk = true;
        for (int chave = 0; chave < 28; chave++) {
            Pedra p = Pedra.daChave(chave);
            if (p.chave() != chave || vistas[chave]) chavesOk = false;
            vistas[chave] = true;
        }
        confere("28 pedras com chave única e reversível", chavesOk);

        Cerebro cerebro = new Cerebro("2x2");

        // Print 2: pontas 6/6/0, mão tem 0-3 e 0-4 -> recomenda uma delas na ponta 0.
        Cerebro.Resultado r = cerebro.recomendar(leituraBase());
        System.out.println("  -> " + r.texto);
        confere("recomenda jogada legal na ponta 0",
                r.recomenda && r.texto.contains("ponta 0"));

        // Vez de outro: não recomenda.
        Leitura vezOutro = leituraBase();
        vezOutro.vez = "esquerda";
        r = cerebro.recomendar(vezOutro);
        confere("vez de outro não recomenda", !r.recomenda);

        // Mesa cheia sem pontas reconstruídas: não chuta.
        Leitura mesaCheia = leituraBase();
        mesaCheia.pontas = null;
        mesaCheia.pontasNota = "mesa com 9 pedras: cadeia ainda não reconstruída";
        r = cerebro.recomendar(mesaCheia);
        confere("mesa cheia sem pontas não recomenda", !r.recomenda);

        // Incerteza de leitura: não recomenda.
        Leitura incerta = leituraBase();
        incerta.incertezas.add("pedra repetida na leitura: 0-4");
        r = cerebro.recomendar(incerta);
        confere("leitura incerta não recomenda", !r.recomenda);

        // Sem encaixe no 2x2: passa. No 1x1: compra.
        Leitura semEncaixe = leituraBase();
        semEncaixe.pontas = Arrays.asList(6, 6);
        r = cerebro.recomendar(semEncaixe);
        confere("2x2 sem encaixe passa", r.recomenda && r.texto.contains("passa"));
        r = new Cerebro("1x1").recomendar(semEncaixe);
        confere("1x1 sem encaixe compra", r.recomenda && r.texto.contains("compra"));

        // Abertura com 6-6 na mão.
        Leitura abertura = leituraBase();
        abertura.mao.clear();
        abertura.mao.add(new Pedra(6, 6, true, false));
        abertura.mao.add(new Pedra(1, 2, true, false));
        abertura.mesa.clear();
        abertura.pontas = Arrays.asList();
        r = cerebro.recomendar(abertura);
        confere("abertura recomenda o 6-6", r.recomenda && r.texto.contains("6-6"));

        // Batida: última pedra encaixa.
        Leitura batida = leituraBase();
        batida.mao.clear();
        batida.mao.add(new Pedra(0, 4, true, false));
        r = cerebro.recomendar(batida);
        confere("última pedra é a jogada", r.recomenda && r.texto.contains("0-4"));

        System.out.println(falhas == 0 ? "TODOS OS TESTES PASSARAM"
                : falhas + " FALHA(S)");
        if (falhas > 0) System.exit(1);
    }
}
