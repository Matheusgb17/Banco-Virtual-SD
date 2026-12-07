package common.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

/** Permite registrar serviços no RMI Registry a partir de outras máquinas. */
public interface IServidorNomes extends Remote {
    String NOME_RMI = "ServidorNomes";

    void registrar(String nome, Remote stub) throws RemoteException;
}
