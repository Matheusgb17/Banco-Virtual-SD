package common.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

/**
 * RMI Registry do sistema. O registro padrão recusa rebind vindo de outro host;
 * este processo faz o rebind localmente em nome dos nós remotos.
 */
public final class ServidorNomes implements IServidorNomes {

    private final Registry registro;

    private ServidorNomes(Registry registro) {
        this.registro = registro;
    }

    public static ServidorNomes iniciar(int porta) throws RemoteException {
        Registry registro = LocateRegistry.createRegistry(porta);
        ServidorNomes servidor = new ServidorNomes(registro);
        registro.rebind(NOME_RMI, UnicastRemoteObject.exportObject(servidor, 0));
        return servidor;
    }

    @Override
    public void registrar(String nome, Remote stub) throws RemoteException {
        registro.rebind(nome, stub);
        System.out.println("[ServidorNomes] \"" + nome + "\" registrado");
    }

    public void encerrar() throws RemoteException {
        UnicastRemoteObject.unexportObject(this, true);
        UnicastRemoteObject.unexportObject(registro, true);
    }

    /** Uso: ServidorNomes [porta] [hostname anunciado] */
    public static void main(String[] args) throws Exception {
        int porta = args.length > 0 ? Integer.parseInt(args[0]) : Registry.REGISTRY_PORT;
        if (args.length > 1) {
            System.setProperty("java.rmi.server.hostname", args[1]);
        }
        ServidorNomes servidor = iniciar(porta);
        System.out.println("[ServidorNomes] RMI Registry em execução na porta " + porta);
        synchronized (servidor) {
            servidor.wait();
        }
    }
}
