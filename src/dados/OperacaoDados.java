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
        REGISTRAR_TRANSACAO
    }

    private final TipoOperacao tipo;
    private final Conta conta;
    private final String uid;
    private final Transacao transacao;

    private OperacaoDados(TipoOperacao tipo, Conta conta, String uid, Transacao transacao) {
        this.tipo = tipo;
        this.conta = conta;
        this.uid = uid;
        this.transacao = transacao;
    }

    public static OperacaoDados inserir(Conta conta) {
        return new OperacaoDados(TipoOperacao.INSERIR, conta, conta.getUid(), null);
    }

    public static OperacaoDados atualizar(Conta conta) {
        return new OperacaoDados(TipoOperacao.ATUALIZAR, conta, conta.getUid(), null);
    }

    public static OperacaoDados remover(String uid) {
        return new OperacaoDados(TipoOperacao.REMOVER, null, uid, null);
    }

    public static OperacaoDados registrarTransacao(String uid, Transacao transacao) {
        return new OperacaoDados(TipoOperacao.REGISTRAR_TRANSACAO, null, uid, transacao);
    }

    public TipoOperacao getTipo() { return tipo; }
    public Conta getConta() { return conta; }
    public String getUid() { return uid; }
    public Transacao getTransacao() { return transacao; }

    @Override
    public String toString() {
        return "OperacaoDados{tipo=" + tipo + ", uid=" + uid + "}";
    }
}