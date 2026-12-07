package controle;

import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.MergeView;
import org.jgroups.Receiver;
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

    private final String configuracao;
    private final String grupo;
    private final String nomeNo;
    private final int maioria;

    private final Map<String, SessionInfo> sessoes = new ConcurrentHashMap<>();
    private final AtomicLong contadorUid = new AtomicLong();
    private final Object reservaUid = new Object();
    private final ExecutorService avisos = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "controle-lideranca");
        t.setDaemon(true);
        return t;
    });

    private JChannel canal;
    private RpcDispatcher despachante;
    private Travas travas;
    private volatile View visao;
    private volatile boolean lider;
    private volatile Consumer<Boolean> ouvinteLideranca = l -> { };

    public ControleCluster(String configuracao, String grupo, String nomeNo, int tamanhoCluster) {
        this.configuracao = configuracao;
        this.grupo = grupo;
        this.nomeNo = nomeNo;
        this.maioria = tamanhoCluster / 2 + 1;
    }

    /** Recebe true quando o nó passa a liderar e false quando deixa de liderar. */
    public void aoMudarLideranca(Consumer<Boolean> ouvinte) {
        this.ouvinteLideranca = ouvinte;
    }

    public void conectar() throws Exception {
        canal = new JChannel(configuracao);
        canal.setName(nomeNo);
        despachante = new RpcDispatcher(canal, this);
        despachante.setReceiver(this);
        travas = new TravasDistribuidas(canal);
        // Entra no grupo e já recebe o estado do coordenador, se houver um.
        canal.connect(grupo, null, TIMEOUT_ESTADO_MS);
    }

    @Override
    public void close() {
        avisos.shutdownNow();
        if (canal != null) {
            canal.close();
        }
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

    // ---- Métodos invocados em todos os nós pelo RpcDispatcher ----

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
        Address eu = canal.getAddress();
        boolean souCoordenador = novaVisao.getMembers().get(0).equals(eu);
        boolean temMaioria = novaVisao.size() >= maioria;
        boolean eraLider = lider;
        lider = souCoordenador && temMaioria;
        System.out.println("[Controle " + nomeNo + "] visão " + novaVisao
                + (lider ? " | coordenador" : "") + (temMaioria ? "" : " | SEM MAIORIA"));

        if (novaVisao instanceof MergeView) {
            ressincronizarAposMerge((MergeView) novaVisao, eu);
        }
        if (lider || eraLider) {
            boolean agora = lider;
            avisos.execute(() -> ouvinteLideranca.accept(agora));
        }
    }

    /** Após uma partição, quem estava fora do subgrupo do coordenador adota o estado dele. */
    private void ressincronizarAposMerge(MergeView merge, Address eu) {
        Address coordenador = merge.getMembers().get(0);
        List<View> subgrupos = merge.getSubgroups();
        for (View subgrupo : subgrupos) {
            if (subgrupo.containsMember(coordenador) && subgrupo.containsMember(eu)) {
                return;
            }
        }
        avisos.execute(() -> {
            try {
                canal.getState(coordenador, TIMEOUT_ESTADO_MS);
            } catch (Exception e) {
                System.err.println("[Controle " + nomeNo + "] falha ao ressincronizar após merge: " + e);
            }
        });
    }

    @Override
    public void getState(OutputStream saida) throws Exception {
        ObjectOutputStream out = new ObjectOutputStream(saida);
        out.writeObject(new HashMap<>(sessoes));
        out.writeLong(contadorUid.get());
        out.flush();
    }

    @Override
    @SuppressWarnings("unchecked")
    public void setState(InputStream entrada) throws Exception {
        ObjectInputStream in = new ObjectInputStream(entrada);
        Map<String, SessionInfo> recebidas = (Map<String, SessionInfo>) in.readObject();
        long contador = in.readLong();
        sessoes.clear();
        sessoes.putAll(recebidas);
        contadorUid.accumulateAndGet(contador, Math::max);
    }
}
