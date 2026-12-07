package common;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * Persistência, ordenação e integridade financeira.
 * Registrado no RMI Registry como "Dados" pelo coordenador do canal Dados.
 */
public interface IDadosService extends Remote {
    String NOME_RMI = "Dados";

    boolean persistirConta(Conta conta) throws RemoteException;
    Conta buscarContaPorUid(String uid) throws RemoteException;
    List<Conta> buscarContaPorNome(String nome) throws RemoteException;
    double obterSaldo(String uid) throws RemoteException;
    List<Transacao> obterExtrato(String uid) throws RemoteException;
    boolean executarTransferenciaAtomica(String uidOrigem, String uidDestino, double valor) throws RemoteException;
    double calcularMontanteTotal() throws RemoteException;
}
