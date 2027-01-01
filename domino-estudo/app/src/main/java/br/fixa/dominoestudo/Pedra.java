package br.fixa.dominoestudo;

/** Uma pedra do dominó duplo-seis. a/b na ordem física lida da tela. */
public final class Pedra {
    public final int a;
    public final int b;
    public final boolean vertical;
    public final boolean suspeita;

    public Pedra(int a, int b, boolean vertical, boolean suspeita) {
        this.a = a;
        this.b = b;
        this.vertical = vertical;
        this.suspeita = suspeita;
    }

    public int menor() { return Math.min(a, b); }
    public int maior() { return Math.max(a, b); }
    public int pontos() { return a + b; }
    public boolean carroca() { return a == b; }
    public boolean tem(int numero) { return a == numero || b == numero; }

    /** O número que fica na ponta depois de encaixar esta pedra em {@code ponta}. */
    public int outroLado(int ponta) { return a == ponta ? b : a; }

    /** Chave única 0..27 no conjunto das 28 pedras (ordem não importa). */
    public int chave() {
        int x = menor(), y = maior();
        int chave = 0;
        for (int i = 0; i < 7; i++) {
            for (int j = i; j < 7; j++) {
                if (i == x && j == y) return chave;
                chave++;
            }
        }
        return -1;
    }

    public static Pedra daChave(int chave) {
        int atual = 0;
        for (int i = 0; i < 7; i++) {
            for (int j = i; j < 7; j++) {
                if (atual == chave) return new Pedra(i, j, true, false);
                atual++;
            }
        }
        throw new IllegalArgumentException("chave fora de 0..27: " + chave);
    }

    @Override public String toString() { return menor() + "-" + maior(); }

    @Override public boolean equals(Object o) {
        if (!(o instanceof Pedra)) return false;
        Pedra p = (Pedra) o;
        return menor() == p.menor() && maior() == p.maior();
    }

    @Override public int hashCode() { return menor() * 7 + maior(); }
}
