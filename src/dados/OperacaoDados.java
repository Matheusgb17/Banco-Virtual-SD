package dados;

import common.Conta;
import common.Transacao;
import java.io.Serializable;

public class OperacaoDados implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum TipoOperacao {
        INSERIR,
        ATUALIZAR,
        REMOVER,
        REGISTRAR_TRANSACAO,
        TRANSFERIR
    }

    private final TipoOperacao tipo;
    private final Conta conta;
    private final String uid;
    private final String uidDestino;
    private final double valor;
    private final String idTransacao;
    private final long timestamp;
    private final Transacao transacao;

    private OperacaoDados(TipoOperacao tipo, Conta conta, String uid, String uidDestino,
                          double valor, String idTransacao, long timestamp, Transacao transacao) {
        this.tipo = tipo;
        this.conta = conta;
        this.uid = uid;
        this.uidDestino = uidDestino;
        this.valor = valor;
        this.idTransacao = idTransacao;
        this.timestamp = timestamp;
        this.transacao = transacao;
    }

    public static OperacaoDados inserir(Conta conta) {
        return new OperacaoDados(TipoOperacao.INSERIR, conta, conta.getUid(), null, 0, null, 0, null);
    }

    public static OperacaoDados atualizar(Conta conta) {
        return new OperacaoDados(TipoOperacao.ATUALIZAR, conta, conta.getUid(), null, 0, null, 0, null);
    }

    public static OperacaoDados remover(String uid) {
        return new OperacaoDados(TipoOperacao.REMOVER, null, uid, null, 0, null, 0, null);
    }

    public static OperacaoDados registrarTransacao(String uid, Transacao transacao) {
        return new OperacaoDados(TipoOperacao.REGISTRAR_TRANSACAO, null, uid, null, 0, null, 0, transacao);
    }

    public static OperacaoDados transferir(String uidOrigem, String uidDestino, double valor,
                                           String idTransacao, long timestamp) {
        return new OperacaoDados(TipoOperacao.TRANSFERIR, null, uidOrigem, uidDestino, valor, idTransacao, timestamp, null);
    }

    public TipoOperacao getTipo() { return tipo; }
    public Conta getConta() { return conta; }
    public String getUid() { return uid; }
    public String getUidDestino() { return uidDestino; }
    public double getValor() { return valor; }
    public String getIdTransacao() { return idTransacao; }
    public long getTimestamp() { return timestamp; }
    public Transacao getTransacao() { return transacao; }

    @Override
    public String toString() {
        return "OperacaoDados{tipo=" + tipo + ", uid=" + uid + "}";
    }
}