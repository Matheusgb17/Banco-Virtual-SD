package common;

import java.io.Serializable;

/** Movimentação financeira que compõe o extrato de uma conta. */
public class Transacao implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final String ABERTURA = "ABERTURA";
    public static final String TRANSFERENCIA_ENVIADA = "TRANSFERENCIA_ENVIADA";
    public static final String TRANSFERENCIA_RECEBIDA = "TRANSFERENCIA_RECEBIDA";

    private String idTransacao;
    private String uidOrigem;
    private String uidDestino;
    private double valor;
    private long timestamp;
    private String tipo;

    public Transacao() {
    }

    public Transacao(String idTransacao, String uidOrigem, String uidDestino, double valor,
                     long timestamp, String tipo) {
        this.idTransacao = idTransacao;
        this.uidOrigem = uidOrigem;
        this.uidDestino = uidDestino;
        this.valor = valor;
        this.timestamp = timestamp;
        this.tipo = tipo;
    }

    public String getIdTransacao() { return idTransacao; }
    public void setIdTransacao(String idTransacao) { this.idTransacao = idTransacao; }
    public String getUidOrigem() { return uidOrigem; }
    public void setUidOrigem(String uidOrigem) { this.uidOrigem = uidOrigem; }
    public String getUidDestino() { return uidDestino; }
    public void setUidDestino(String uidDestino) { this.uidDestino = uidDestino; }
    public double getValor() { return valor; }
    public void setValor(double valor) { this.valor = valor; }
    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
    public String getTipo() { return tipo; }
    public void setTipo(String tipo) { this.tipo = tipo; }

    @Override
    public String toString() {
        return "Transacao{id=" + idTransacao + ", tipo=" + tipo + ", origem=" + uidOrigem
                + ", destino=" + uidDestino + ", valor=" + valor + ", timestamp=" + timestamp + "}";
    }
}
