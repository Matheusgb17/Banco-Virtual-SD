package common;

import java.rmi.Remote;
import java.rmi.RemoteException;

/** Ponto de entrada do cliente. Registrado no RMI Registry como "Banco". */
public interface IBancoGateway extends Remote {
    String NOME_RMI = "Banco";

    RespostaOperacao criarConta(String nome, String senha) throws RemoteException;
    RespostaOperacao login(String uid, String senha) throws RemoteException;
    RespostaOperacao logout(String uid) throws RemoteException;
    RespostaOperacao consultarSaldo(String uid) throws RemoteException;
    RespostaOperacao consultarExtrato(String uid) throws RemoteException;
    RespostaOperacao pesquisarCliente(String nome) throws RemoteException;
    RespostaOperacao requisitarTransferencia(String uidOrigem, String uidDestino, double valor) throws RemoteException;
    RespostaOperacao obterMontanteTotal() throws RemoteException;
}
