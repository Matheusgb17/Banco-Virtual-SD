package common;

import java.io.Serializable;

/** Conta bancária de um cliente. Trafega via RMI e pelo barramento JGroups. */
public class Conta implements Serializable {
    private static final long serialVersionUID = 1L;

    private String uid;
    private String nomeCliente;
    private String senhaHash;
    private double saldo;

    public Conta() {
    }

    public Conta(String uid, String nomeCliente, String senhaHash, double saldo) {
        this.uid = uid;
        this.nomeCliente = nomeCliente;
        this.senhaHash = senhaHash;
        this.saldo = saldo;
    }

    public String getUid() { return uid; }
    public void setUid(String uid) { this.uid = uid; }
    public String getNomeCliente() { return nomeCliente; }
    public void setNomeCliente(String nomeCliente) { this.nomeCliente = nomeCliente; }
    public String getSenhaHash() { return senhaHash; }
    public void setSenhaHash(String senhaHash) { this.senhaHash = senhaHash; }
    public double getSaldo() { return saldo; }
    public void setSaldo(double saldo) { this.saldo = saldo; }

    @Override
    public String toString() {
        return "Conta{uid=" + uid + ", nomeCliente=" + nomeCliente + ", saldo=" + saldo + "}";
    }
}
