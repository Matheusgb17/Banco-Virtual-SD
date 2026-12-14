package controle;

import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.MergeView;
import org.jgroups.Receiver;
import org.jgroups.StateTransferException;
import org.jgroups.View;
import org.jgroups.blocks.RequestOptions;
import org.jgroups.blocks.ResponseMode;
import org.jgroups.blocks.RpcDispatcher;
import org.jgroups.util.Rsp;
import org.jgroups.util.RspList;

/** Nó do canal JGroups de Controle: replica sessões e contador de UIDs e acompanha a eleição. */
public class ControleCluster implements EstadoControle, Receiver, AutoCloseable {

    private static final long TIMEOUT_REPLICACAO_MS = 5000;
    private static final long TIMEOUT_ESTADO_MS = 10000;
    private static final int MAX_REQUISICOES = 10000;
    private static final int TENTATIVAS_ESTADO = 3;

    private final String configuracao;
    private final String grupo;
    private final String nomeNo;
    private final int maioria;

    private final Map<String, SessionInfo> sessoes = new ConcurrentHashMap<>();
    private final AtomicLong contadorUid = new AtomicLong();
    private final Object reservaUid = new Object();
    // Guarda só as requisições mais recentes; as antigas já não são repetidas pelo Gateway.
    private final Map<String, Requisicao> requisicoes = new LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Requisicao> maisAntiga) {
            return size() > MAX_REQUISICOES;
        }
    };
    private final ExecutorService avisos = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "controle-lideranca");
        t.setDaemon(true);
        return t;
    });

    // Persistência: estado gravado periodicamente para sobreviver ao desligamento de todos os nós.
    private static final long INTERVALO_GRAVACAO_S = 5;
    private final Path arquivoEstado;
    private final ScheduledExecutorService gravador = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "controle-gravador");
        t.setDaemon(true);
        return t;
    });

    private JChannel canal;
    private RpcDispatcher despachante;
    private Travas travas;
    private volatile View visao;
    private volatile boolean lider;
    private volatile boolean sincronizado = true;
    private volatile Consumer<Boolean> ouvinteLideranca = l -> { };

    public ControleCluster(String configuracao, String grupo, String nomeNo, int tamanhoCluster) {
        this.configuracao = configuracao;
        this.grupo = grupo;
        this.nomeNo = nomeNo;
        this.maioria = tamanhoCluster / 2 + 1;
        this.arquivoEstado = Paths.get("dados_persistidos",
                "controle_" + nomeNo.replaceAll("[^a-zA-Z0-9_-]", "_") + ".dat");
    }

    /** Recebe true quando o nó passa a liderar e false quando deixa de liderar. */
    public void aoMudarLideranca(Consumer<Boolean> ouvinte) {
        this.ouvinteLideranca = ouvinte;
    }

    public void conectar() throws Exception {
        // Primeiro o disco; se houver grupo no ar, o estado dele substitui este no connect.
        carregarDoDisco();
        canal = new JChannel(configuracao);
        canal.setName(nomeNo);
        despachante = new RpcDispatcher(canal, this);
        despachante.setReceiver(this);
        travas = new TravasDistribuidas(canal);
        // Entra no grupo e já recebe o estado do coordenador, se houver um.
        try {
            canal.connect(grupo, null, TIMEOUT_ESTADO_MS);
        } catch (StateTransferException e) {
            sincronizado = false;
            ressincronizar(null);
            if (!sincronizado) {
                throw e;
            }
        }
        gravador.scheduleWithFixedDelay(this::salvarEmDisco, INTERVALO_GRAVACAO_S, INTERVALO_GRAVACAO_S,
                TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        gravador.shutdownNow();
        salvarEmDisco();
        avisos.shutdownNow();
        if (canal != null) {
            canal.close();
        }
    }

    // ---------------------------------------------------------------- persistência em disco

    /**
     * Grava o mesmo conteúdo do getState (sessões, contador de UIDs e transferências em andamento).
     * Escreve num .tmp e renomeia: uma queda no meio da gravação não corrompe o .dat.
     */
    synchronized void salvarEmDisco() {
        try {
            Files.createDirectories(arquivoEstado.getParent());
            Path temporario = arquivoEstado.resolveSibling(arquivoEstado.getFileName() + ".tmp");
            try (OutputStream saida = Files.newOutputStream(temporario)) {
                getState(saida);
            }
            try {
                Files.move(temporario, arquivoEstado, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporario, arquivoEstado, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            System.err.println("[Controle " + nomeNo + "] falha ao salvar o estado em disco: " + e);
        }
    }

    /** Restaura o último estado salvo, se existir. Arquivo ilegível é ignorado (começa vazio). */
    private void carregarDoDisco() {
        if (!Files.exists(arquivoEstado)) {
            return;
        }
        try (InputStream entrada = Files.newInputStream(arquivoEstado)) {
            setState(entrada);
            System.out.println("[Controle " + nomeNo + "] estado carregado do disco: " + sessoes.size()
                    + " sessão(ões), contador de UIDs " + contadorUid.get() + ", "
                    + requisicoes.size() + " transferência(s) registrada(s)");
        } catch (Exception e) {
            System.err.println("[Controle " + nomeNo + "] estado em disco ilegível; começando vazio: " + e);
        }
    }

    JChannel canal() {
        return canal;
    }

    public boolean conectado() {
        return canal != null && canal.isConnected();
    }

    public int membros() {
        View v = visao;
        return v == null ? 0 : v.size();
    }

    /** Coordenador da visão atual e dentro da partição majoritária. */
    public boolean lider() {
        return lider;
    }

    public Travas travas() {
        return travas;
    }

    public String descricao() {
        return nomeNo + " " + visao;
    }

    // ---- EstadoControle ----

    @Override
    public SessionInfo abrirSessao(String uid) {
        SessionInfo sessao = new SessionInfo(uid, UUID.randomUUID().toString(), System.currentTimeMillis());
        replicar("aplicarSessao", new Object[] {sessao}, new Class<?>[] {SessionInfo.class});
        return sessao;
    }

    @Override
    public boolean encerrarSessao(String uid) {
        if (!sessoes.containsKey(uid)) {
            return false;
        }
        replicar("removerSessao", new Object[] {uid}, new Class<?>[] {String.class});
        return true;
    }

    @Override
    public SessionInfo sessao(String uid) {
        return sessoes.get(uid);
    }

    @Override
    public long reservarNumeroUid() {
        // O número só é usado depois de confirmado pelos demais nós.
        synchronized (reservaUid) {
            long numero = contadorUid.get() + 1;
            replicar("aplicarContadorUid", new Object[] {numero}, new Class<?>[] {long.class});
            return numero;
        }
    }

    @Override
    public Requisicao requisicao(String id) {
        synchronized (requisicoes) {
            return requisicoes.get(id);
        }
    }

    @Override
    public void registrarRequisicao(Requisicao requisicao) {
        replicar("aplicarRequisicao", new Object[] {requisicao}, new Class<?>[] {Requisicao.class});
    }

    @Override
    public void removerRequisicao(String id) {
        replicar("apagarRequisicao", new Object[] {id}, new Class<?>[] {String.class});
    }

    @Override
    public List<Requisicao> pendentesDaOrigem(String uidOrigem) {
        List<Requisicao> pendentes = new ArrayList<>();
        synchronized (requisicoes) {
            for (Requisicao r : requisicoes.values()) {
                if (!r.isConcluida() && r.getUidOrigem().equals(uidOrigem)) {
                    pendentes.add(r);
                }
            }
        }
        return pendentes;
    }

    // ---- Métodos invocados em todos os nós pelo RpcDispatcher ----

    public void aplicarRequisicao(Requisicao requisicao) {
        synchronized (requisicoes) {
            requisicoes.put(requisicao.getId(), requisicao);
        }
    }

    public void apagarRequisicao(String id) {
        synchronized (requisicoes) {
            requisicoes.remove(id);
        }
    }

    public void aplicarSessao(SessionInfo sessao) {
        sessoes.put(sessao.getUid(), sessao);
    }

    public void removerSessao(String uid) {
        sessoes.remove(uid);
    }

    public void aplicarContadorUid(long numero) {
        contadorUid.accumulateAndGet(numero, Math::max);
    }

    private void replicar(String metodo, Object[] argumentos, Class<?>[] tipos) {
        try {
            RequestOptions opcoes = new RequestOptions(ResponseMode.GET_ALL, TIMEOUT_REPLICACAO_MS);
            RspList<Object> respostas = despachante.callRemoteMethods(null, metodo, argumentos, tipos, opcoes);
            for (Map.Entry<Address, Rsp<Object>> resposta : respostas.entrySet()) {
                if (resposta.getValue().hasException()) {
                    throw new IllegalStateException("Falha ao replicar " + metodo + " em " + resposta.getKey(),
                            resposta.getValue().getException());
                }
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Falha ao replicar " + metodo, e);
        }
    }

    // ---- Receiver ----

    @Override
    public void viewAccepted(View novaVisao) {
        this.visao = novaVisao;
        Address fonte = novaVisao instanceof MergeView ? fonteDoEstadoAposMerge((MergeView) novaVisao) : null;
        if (fonte != null) {
            sincronizado = false;
        }
        atualizarLideranca();
        System.out.println("[Controle " + nomeNo + "] visão " + novaVisao
                + (lider ? " | coordenador" : "") + (novaVisao.size() >= maioria ? "" : " | SEM MAIORIA"));
        if (fonte != null) {
            executar(() -> ressincronizar(fonte));
        }
    }

    /** Lidera quem é o primeiro da visão, enxerga a maioria e tem o estado em dia. */
    private synchronized void atualizarLideranca() {
        View atual = visao;
        boolean eraLider = lider;
        lider = atual != null && atual.getMembers().get(0).equals(canal.getAddress())
                && atual.size() >= maioria && sincronizado;
        if (lider || eraLider) {
            boolean agora = lider;
            executar(() -> ouvinteLideranca.accept(agora));
        }
    }

    /**
     * Após uma partição vale o estado do maior subgrupo, o único que pôde atender escritas.
     * Retorna de quem este nó deve copiar o estado, ou null se ele já estava nesse subgrupo.
     */
    private Address fonteDoEstadoAposMerge(MergeView merge) {
        View principal = null;
        for (View subgrupo : merge.getSubgroups()) {
            if (principal == null || subgrupo.size() > principal.size()
                    || (subgrupo.size() == principal.size()
                        && subgrupo.getCoord().compareTo(principal.getCoord()) < 0)) {
                principal = subgrupo;
            }
        }
        if (principal == null || principal.containsMember(canal.getAddress())) {
            return null;
        }
        for (Address membro : principal.getMembers()) {
            if (merge.containsMember(membro)) {
                return membro;
            }
        }
        return null;
    }

    private void ressincronizar(Address fonte) {
        for (int tentativa = 1; tentativa <= TENTATIVAS_ESTADO && !sincronizado; tentativa++) {
            try {
                canal.getState(fonte, TIMEOUT_ESTADO_MS);
                sincronizado = true;
                System.out.println("[Controle " + nomeNo + "] estado ressincronizado a partir de " + fonte);
            } catch (Exception e) {
                System.err.println("[Controle " + nomeNo + "] falha ao ressincronizar (tentativa " + tentativa
                        + "): " + e);
            }
        }
        atualizarLideranca();
    }

    private void executar(Runnable tarefa) {
        try {
            avisos.execute(tarefa);
        } catch (RejectedExecutionException e) {
            // Nó em encerramento.
        }
    }

    @Override
    public void getState(OutputStream saida) throws Exception {
        ObjectOutputStream out = new ObjectOutputStream(saida);
        out.writeObject(new HashMap<>(sessoes));
        out.writeLong(contadorUid.get());
        synchronized (requisicoes) {
            out.writeObject(new ArrayList<>(requisicoes.values()));
        }
        out.flush();
    }

    @Override
    @SuppressWarnings("unchecked")
    public void setState(InputStream entrada) throws Exception {
        ObjectInputStream in = new ObjectInputStream(entrada);
        Map<String, SessionInfo> recebidas = (Map<String, SessionInfo>) in.readObject();
        long contador = in.readLong();
        List<Requisicao> recebidasRequisicoes = (List<Requisicao>) in.readObject();
        sessoes.clear();
        sessoes.putAll(recebidas);
        contadorUid.accumulateAndGet(contador, Math::max);
        synchronized (requisicoes) {
            requisicoes.clear();
            for (Requisicao r : recebidasRequisicoes) {
                requisicoes.put(r.getId(), r);
            }
        }
    }
}
