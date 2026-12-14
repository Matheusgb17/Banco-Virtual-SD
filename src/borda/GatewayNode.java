package borda;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import common.IBancoGateway;
import common.rmi.EnderecoLocal;
import common.rmi.Publicador;

/**
 * Processo do Gateway: publica o serviço "Banco" no RMI Registry (UC01).
 * Não é cluster: não guarda estado (sessão fica no Controle, contas nos Dados).
 * Se cair, basta subir de novo; o cliente reconecta e continua logado.
 */
public final class GatewayNode {

    private GatewayNode() {
    }

    /** Uso: GatewayNode [hostRegistro] [portaRegistro] — padrão localhost 1099. */
    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "localhost";
        int porta = args.length > 1 ? Integer.parseInt(args[1]) : Registry.REGISTRY_PORT;

        // O stub leva o IP do servidor; garante um IP alcançável por outras máquinas.
        EnderecoLocal.anunciarNoRmi(host);
        Registry registro = localizarRegistro(host, porta);

        GatewayServiceImpl gateway = new GatewayServiceImpl(host, porta);

        // Exporta: o RMI passa a aceitar chamadas remotas e devolve o stub (porta 0 = qualquer livre).
        IBancoGateway stub = (IBancoGateway) UnicastRemoteObject.exportObject(gateway, 0);

        // Rebind no Registry; se ele estiver em outra máquina, usa o ServidorNomes.
        Publicador.publicar(registro, IBancoGateway.NOME_RMI, stub);
        System.out.println("[Gateway] serviço \"" + IBancoGateway.NOME_RMI + "\" publicado em " + host + ":" + porta);

        // Se o Registry reiniciar, perde o "Banco": confere a cada 2 s e publica de novo.
        ScheduledExecutorService republicador = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "gateway-republicador");
            t.setDaemon(true);
            return t;
        });
        republicador.scheduleWithFixedDelay(() -> republicar(host, porta, stub), 2, 2, TimeUnit.SECONDS);

        // Mantém o processo vivo; as chamadas rodam em threads do RMI.
        // (join na própria thread nunca termina: é um "esperar para sempre" sem gastar CPU.)
        Thread.currentThread().join();
    }

    private static void republicar(String host, int porta, IBancoGateway stub) {
        try {
            Registry registro = LocateRegistry.getRegistry(host, porta);
            Remote atual = null;
            try {
                atual = registro.lookup(IBancoGateway.NOME_RMI);
            } catch (NotBoundException e) {
                // não publicado: cai no rebind abaixo
            }
            // equals de stubs RMI compara o objeto remoto (ObjID), não o proxy local:
            // diferente = Registry novo (vazio) ou outro Gateway publicou por cima.
            if (!stub.equals(atual)) {
                Publicador.publicar(localizarRegistro(host, porta), IBancoGateway.NOME_RMI, stub);
                System.out.println("[Gateway] serviço \"" + IBancoGateway.NOME_RMI + "\" publicado novamente");
            }
        } catch (Exception e) {
            System.err.println("[Gateway] Registry indisponível: " + e.getMessage());
        }
    }

    /** Usa o Registry existente ou cria um, se for nesta máquina. */
    private static Registry localizarRegistro(String host, int porta) throws Exception {
        Registry existente = LocateRegistry.getRegistry(host, porta);
        try {
            existente.list(); // testa se o Registry responde
            return existente;
        } catch (RemoteException e) {
            InetAddress endereco = InetAddress.getByName(host);
            boolean ehEstaMaquina = endereco.isLoopbackAddress() || NetworkInterface.getByInetAddress(endereco) != null;
            if (!ehEstaMaquina) {
                throw new RemoteException("RMI Registry inacessível em " + host + ":" + porta
                        + ". Inicie o ServidorNomes nessa máquina.", e);
            }
            System.out.println("[Gateway] RMI Registry não encontrado; criando na porta " + porta);
            return LocateRegistry.createRegistry(porta);
        }
    }
}
