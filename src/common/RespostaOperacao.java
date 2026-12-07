package common;

import java.io.Serializable;

/** Envelope padrão de resposta das chamadas RPC. */
public class RespostaOperacao implements Serializable {
    private static final long serialVersionUID = 1L;

    private boolean sucesso;
    private String mensagem;
    private Object dados;
    private double montanteTotalBanco;

    public RespostaOperacao() {
    }

    public RespostaOperacao(boolean sucesso, String mensagem) {
        this(sucesso, mensagem, null, 0.0);
    }

    public RespostaOperacao(boolean sucesso, String mensagem, Object dados, double montanteTotalBanco) {
        this.sucesso = sucesso;
        this.mensagem = mensagem;
        this.dados = dados;
        this.montanteTotalBanco = montanteTotalBanco;
    }

    public boolean isSucesso() { return sucesso; }
    public void setSucesso(boolean sucesso) { this.sucesso = sucesso; }
    public String getMensagem() { return mensagem; }
    public void setMensagem(String mensagem) { this.mensagem = mensagem; }
    public Object getDados() { return dados; }
    public void setDados(Object dados) { this.dados = dados; }
    public double getMontanteTotalBanco() { return montanteTotalBanco; }
    public void setMontanteTotalBanco(double montanteTotalBanco) { this.montanteTotalBanco = montanteTotalBanco; }

    @Override
    public String toString() {
        return "RespostaOperacao{sucesso=" + sucesso + ", mensagem=" + mensagem + ", dados=" + dados
                + ", montanteTotalBanco=" + montanteTotalBanco + "}";
    }
}
