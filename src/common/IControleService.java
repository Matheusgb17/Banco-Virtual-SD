package common;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Regras de negócio, sessões e coordenação concorrente.
 * Registrado no RMI Registry como "Controle" pelo coordenador do canal Controle.
 */
public interface IControleService extends Remote {
    String NOME_RMI = "Controle";

    RespostaOperacao processarAberturaConta(String nome, String senhaHash) throws RemoteException;
    RespostaOperacao autenticar(String uid, String senhaHash) throws RemoteException;
    RespostaOperacao encerrarSessao(String uid) throws RemoteException;
    RespostaOperacao processarTransferencia(String uidOrigem, String uidDestino, double valor) throws RemoteException;
    boolean validarSessaoAtiva(String uid) throws RemoteException;
}
