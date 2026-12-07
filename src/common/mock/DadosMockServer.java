package common.mock;

import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

import common.IDadosService;
import common.rmi.EnderecoLocal;
import common.rmi.Publicador;

/** Publica o mock de Dados no RMI Registry para testar as outras camadas isoladamente. */
public final class DadosMockServer {

    private static DadosEmMemoria dados;

    private DadosMockServer() {
    }

    /** Uso: DadosMockServer [hostRegistro] [portaRegistro] */
    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "localhost";
        int porta = args.length > 1 ? Integer.parseInt(args[1]) : Registry.REGISTRY_PORT;

        EnderecoLocal.anunciarNoRmi(host);
        Registry registro = LocateRegistry.getRegistry(host, porta);
        try {
            registro.list();
        } catch (RemoteException e) {
            registro = LocateRegistry.createRegistry(porta);
        }
        dados = new DadosEmMemoria();
        Publicador.publicar(registro, IDadosService.NOME_RMI, UnicastRemoteObject.exportObject(dados, 0));
        System.out.println("[Dados MOCK] serviço \"" + IDadosService.NOME_RMI + "\" publicado em " + host + ":" + porta);
        Thread.currentThread().join();
    }
}
