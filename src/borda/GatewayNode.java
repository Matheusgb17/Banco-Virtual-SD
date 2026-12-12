package borda;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

import common.IBancoGateway;
import common.rmi.EnderecoLocal;
import common.rmi.Publicador;

/** Processo do Gateway: publica o serviço "Banco" no RMI Registry. */
public final class GatewayNode {

    private GatewayNode() {
    }

    /** Uso: GatewayNode [hostRegistro] [portaRegistro] */
    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "localhost";
        int porta = args.length > 1 ? Integer.parseInt(args[1]) : Registry.REGISTRY_PORT;

        EnderecoLocal.anunciarNoRmi(host);
        Registry registro = localizarRegistro(host, porta);

        GatewayServiceImpl gateway = new GatewayServiceImpl(host, porta);
        IBancoGateway stub = (IBancoGateway) UnicastRemoteObject.exportObject(gateway, 0);
        Publicador.publicar(registro, IBancoGateway.NOME_RMI, stub);
        System.out.println("[Gateway] serviço \"" + IBancoGateway.NOME_RMI + "\" publicado em " + host + ":" + porta);

        Thread.currentThread().join();
    }

    private static Registry localizarRegistro(String host, int porta) throws Exception {
        Registry existente = LocateRegistry.getRegistry(host, porta);
        try {
            existente.list();
            return existente;
        } catch (RemoteException e) {
            InetAddress endereco = InetAddress.getByName(host);
            if (!endereco.isLoopbackAddress() && NetworkInterface.getByInetAddress(endereco) == null) {
                throw new RemoteException("RMI Registry inacessível em " + host + ":" + porta
                        + ". Inicie o ServidorNomes nessa máquina.", e);
            }
            System.out.println("[Gateway] RMI Registry não encontrado; criando na porta " + porta);
            return LocateRegistry.createRegistry(porta);
        }
    }
}
