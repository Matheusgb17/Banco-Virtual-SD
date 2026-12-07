package common.rmi;

import java.rmi.AccessException;
import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.Registry;

public final class Publicador {

    private Publicador() {
    }

    /** Faz o rebind direto no registro ou, se ele recusar por ser outro host, via ServidorNomes. */
    public static void publicar(Registry registro, String nome, Remote stub) throws RemoteException {
        try {
            registro.rebind(nome, stub);
        } catch (RemoteException e) {
            if (!recusadoPorHostRemoto(e)) {
                throw e;
            }
            try {
                ((IServidorNomes) registro.lookup(IServidorNomes.NOME_RMI)).registrar(nome, stub);
            } catch (NotBoundException semServidor) {
                throw new RemoteException("O RMI Registry está em outra máquina e o ServidorNomes não está ativo.", e);
            }
        }
    }

    private static boolean recusadoPorHostRemoto(Throwable e) {
        for (Throwable causa = e; causa != null; causa = causa.getCause()) {
            if (causa instanceof AccessException) {
                return true;
            }
        }
        return false;
    }
}
