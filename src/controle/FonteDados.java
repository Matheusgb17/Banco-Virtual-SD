package controle;

import java.rmi.RemoteException;

import common.IDadosService;

/** Fornece a referência atual do serviço de Dados. */
@FunctionalInterface
public interface FonteDados {

    IDadosService obter() throws RemoteException;

    /** Descarta a referência em cache após uma falha de comunicação. */
    default void invalidar() {
    }
}
