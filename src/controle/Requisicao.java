package controle;

import java.io.Serializable;

/** Registro de uma transferência em andamento ou concluída, usado para não executá-la duas vezes. */
public class Requisicao implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String id;
    private final String uidOrigem;
    private final String uidDestino;
    private final double valor;
    private final int posicaoExtrato;
    private final boolean concluida;

    /** posicaoExtrato é o tamanho do extrato da origem no momento em que a intenção foi registrada. */
    public Requisicao(String id, String uidOrigem, String uidDestino, double valor, int posicaoExtrato,
                      boolean concluida) {
        this.id = id;
        this.uidOrigem = uidOrigem;
        this.uidDestino = uidDestino;
        this.valor = valor;
        this.posicaoExtrato = posicaoExtrato;
        this.concluida = concluida;
    }

    public Requisicao comoConcluida() {
        return new Requisicao(id, uidOrigem, uidDestino, valor, posicaoExtrato, true);
    }

    public boolean mesmaOperacao(String origem, String destino, double quantia) {
        return uidOrigem.equals(origem) && uidDestino.equals(destino) && Math.abs(valor - quantia) < 0.005;
    }

    public String getId() { return id; }
    public String getUidOrigem() { return uidOrigem; }
    public String getUidDestino() { return uidDestino; }
    public double getValor() { return valor; }
    public int getPosicaoExtrato() { return posicaoExtrato; }
    public boolean isConcluida() { return concluida; }
}
