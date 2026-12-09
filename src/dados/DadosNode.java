package dados;

import common.IDadosService;
import common.rmi.EnderecoLocal;
import common.rmi.Publicador;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class DadosNode implements AutoCloseable {

    private static final long INTERVALO_PUBLICACAO_MS = 2000;

    private final String nome;
    private final String hostRegistro;
    private final int portaRegistro;
    private final CanalDados canal;
    private final ScheduledExecutorService publicador = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "dados-publicador");
        t.setDaemon(true);
        return t;
    });

    private Registry registro;
    private DadosServiceImpl servico;
    private IDadosService stub;

    public DadosNode(String configuracao, String nome, int tamanhoCluster,
                     String hostRegistro, int portaRegistro) {
        this.nome = nome;
        this.hostRegistro = hostRegistro;
        this.portaRegistro = portaRegistro;
        this.canal = new CanalDados(configuracao, nome, tamanhoCluster);
    }

    public void iniciar() throws Exception {
        registro = localizarOuCriarRegistro();
        canal.aoMudarLideranca(lider -> publicarSeLider());
        canal.iniciar();

        servico = new DadosServiceImpl(canal);
        stub = (IDadosService) UnicastRemoteObject.exportObject(servico, 0);

        publicarSeLider();
        publicador.scheduleWithFixedDelay(this::publicarSeLider, INTERVALO_PUBLICACAO_MS,
                INTERVALO_PUBLICACAO_MS, TimeUnit.MILLISECONDS);
    }

    private Registry localizarOuCriarRegistro() throws Exception {
        Registry existente = LocateRegistry.getRegistry(hostRegistro, portaRegistro);
        try {
            existente.list();
            return existente;
        } catch (RemoteException e) {
            InetAddress endereco = InetAddress.getByName(hostRegistro);
            if (!endereco.isLoopbackAddress() && NetworkInterface.getByInetAddress(endereco) == null) {
                throw new RemoteException("RMI Registry inacessível em " + hostRegistro + ":" + portaRegistro, e);
            }
            System.out.println("[Dados " + nome + "] RMI Registry não encontrado; criando na porta " + portaRegistro);
            return LocateRegistry.createRegistry(portaRegistro);
        }
    }

    private synchronized void publicarSeLider() {
        if (stub == null || !canal.lider()) {
            return;
        }
        try {
            // Se o nó que hospedava o Registry caiu, recria ou reconecta ao Registry ativo
            if (registro == null) {
                registro = localizarOuCriarRegistro();
            }
            String nomeServico = obterNomeRmi();
            boolean jaPublicado = false;
            try {
                jaPublicado = stub.equals(registro.lookup(nomeServico));
            } catch (Exception e) {
                registro = localizarOuCriarRegistro();
            }
            if (!jaPublicado) {
                Publicador.publicar(registro, nomeServico, stub);
                System.out.println("[Dados " + nome + "] coordenador: serviço \"" + nomeServico
                        + "\" publicado no RMI Registry");
            }
        } catch (Exception e) {
            registro = null;
            System.err.println("[Dados " + nome + "] falha ao publicar no RMI Registry: " + e.getMessage());
        }
    }

    private String obterNomeRmi() {
        try {
            return (String) IDadosService.class.getField("NOME_RMI").get(null);
        } catch (Exception e) {
            return "Dados";
        }
    }

    @Override
    public void close() {
        publicador.shutdownNow();
        canal.close();
        if (servico != null) {
            try {
                UnicastRemoteObject.unexportObject(servico, true);
            } catch (RemoteException ignored) { }
        }
    }

    /** Uso: DadosNode [nome] [tamanhoCluster] [hostRegistro] [portaRegistro] [configXml] */
    public static void main(String[] args) throws Exception {
        String nome = args.length > 0 ? args[0] : "Dados-" + ProcessHandle.current().pid();
        int tamanho = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        String host = args.length > 2 ? args[2] : "localhost";
        int porta = args.length > 3 ? Integer.parseInt(args[3]) : Registry.REGISTRY_PORT;
        String config = args.length > 4 ? args[4] : "jgroups-dados.xml";

        EnderecoLocal.anunciarNoRmi(host);

        DadosNode no = new DadosNode(config, nome, tamanho, host, porta);
        Runtime.getRuntime().addShutdownHook(new Thread(no::close));
        no.iniciar();
        System.out.println("[Dados " + nome + "] em execução (cluster de " + tamanho + " nós, registry "
                + host + ":" + porta + ")");
        Thread.currentThread().join();
    }
}