package controle;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import common.IControleService;
import common.rmi.EnderecoLocal;
import common.rmi.Publicador;

/** Processo de um nó da camada de Controle. */
public class ControleNode implements AutoCloseable {

    public static final String GRUPO = "ControleCluster";
    private static final long INTERVALO_PUBLICACAO_MS = 2000;

    private final String nome;
    private final String hostRegistro;
    private final int portaRegistro;
    private final ControleCluster cluster;
    private final ScheduledExecutorService publicador = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "controle-publicador");
        t.setDaemon(true);
        return t;
    });

    private Registry registro;
    private ControleRemoto servico;
    private IControleService stub;

    public ControleNode(String configuracao, String grupo, String nome, int tamanhoCluster,
                        String hostRegistro, int portaRegistro) {
        this.nome = nome;
        this.hostRegistro = hostRegistro;
        this.portaRegistro = portaRegistro;
        this.cluster = new ControleCluster(configuracao, grupo, nome, tamanhoCluster);
    }

    public void iniciar() throws Exception {
        registro = localizarRegistro();
        cluster.aoMudarLideranca(lider -> publicarSeLider());
        cluster.conectar();

        ControleServiceImpl regras = new ControleServiceImpl(new DadosViaRegistro(registro), cluster, cluster.travas());
        servico = new ControleRemoto(regras, cluster::lider);
        stub = (IControleService) UnicastRemoteObject.exportObject(servico, 0);

        // Além da troca de visão, republica periodicamente para cobrir reinício do Registry.
        publicarSeLider();
        publicador.scheduleWithFixedDelay(this::publicarSeLider, INTERVALO_PUBLICACAO_MS,
                INTERVALO_PUBLICACAO_MS, TimeUnit.MILLISECONDS);
    }

    private Registry localizarRegistro() throws Exception {
        Registry existente = LocateRegistry.getRegistry(hostRegistro, portaRegistro);
        try {
            existente.list();
            return existente;
        } catch (RemoteException e) {
            // Só é possível criar o registro quando ele deveria estar nesta máquina.
            InetAddress endereco = InetAddress.getByName(hostRegistro);
            if (!endereco.isLoopbackAddress() && NetworkInterface.getByInetAddress(endereco) == null) {
                throw new RemoteException("RMI Registry inacessível em " + hostRegistro + ":" + portaRegistro
                        + ". Inicie o ServidorNomes nessa máquina.", e);
            }
            System.out.println("[Controle " + nome + "] RMI Registry não encontrado; criando na porta " + portaRegistro);
            return LocateRegistry.createRegistry(portaRegistro);
        }
    }

    private synchronized void publicarSeLider() {
        if (stub == null || !cluster.lider()) {
            return;
        }
        try {
            boolean jaPublicado = false;
            try {
                jaPublicado = stub.equals(registro.lookup(IControleService.NOME_RMI));
            } catch (Exception e) {
                // Sem bind válido: publica abaixo.
            }
            if (!jaPublicado) {
                Publicador.publicar(registro, IControleService.NOME_RMI, stub);
                System.out.println("[Controle " + nome + "] coordenador: serviço \"" + IControleService.NOME_RMI
                        + "\" publicado no RMI Registry");
            }
        } catch (Exception e) {
            System.err.println("[Controle " + nome + "] falha ao publicar no RMI Registry: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        publicador.shutdownNow();
        cluster.close();
        if (servico != null) {
            try {
                UnicastRemoteObject.unexportObject(servico, true);
            } catch (RemoteException e) {
                // Já não estava exportado.
            }
        }
    }

    /** Uso: ControleNode [nome] [tamanhoCluster] [hostRegistro] [portaRegistro] [configXml] */
    public static void main(String[] args) throws Exception {
        String nome = args.length > 0 ? args[0] : "Controle-" + ProcessHandle.current().pid();
        int tamanho = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        String host = args.length > 2 ? args[2] : "localhost";
        int porta = args.length > 3 ? Integer.parseInt(args[3]) : Registry.REGISTRY_PORT;
        String config = args.length > 4 ? args[4] : "config/jgroups-controle.xml";

        // Sem limite de resposta, um nó de Dados travado prenderia o Controle com as contas bloqueadas.
        if (System.getProperty("sun.rmi.transport.tcp.responseTimeout") == null) {
            System.setProperty("sun.rmi.transport.tcp.responseTimeout", "10000");
        }
        EnderecoLocal.anunciarNoRmi(host);

        ControleNode no = new ControleNode(config, GRUPO, nome, tamanho, host, porta);
        Runtime.getRuntime().addShutdownHook(new Thread(no::close));
        no.iniciar();
        System.out.println("[Controle " + nome + "] em execução (cluster de " + tamanho + " nós, registry "
                + host + ":" + porta + ")");
        Thread.currentThread().join();
    }
}
