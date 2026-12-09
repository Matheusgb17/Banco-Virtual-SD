package dados;

import common.Conta;
import common.Transacao;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.Receiver;
import org.jgroups.View;
import org.jgroups.blocks.MethodCall;
import org.jgroups.blocks.RequestOptions;
import org.jgroups.blocks.ResponseMode;
import org.jgroups.blocks.RpcDispatcher;
import org.jgroups.blocks.RspFilter;
import org.jgroups.util.Rsp;
import org.jgroups.util.RspList;

public class CanalDados implements Receiver, AutoCloseable {

    private static final String NOME_CLUSTER = "DadosCluster";
    private static final long TIMEOUT_QUORUM_MS = 5000;

    private final String caminhoXml;
    private final String nomeNo;
    private final int tamanhoCluster;
    private final int maioria;
    private final DadosEmMemoria bancoMemoria;
    private final ExecutorService avisos = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dados-lideranca");
        t.setDaemon(true);
        return t;
    });

    private JChannel canal;
    private RpcDispatcher despachante;
    private Method metodoAplicarOperacao;
    private volatile View visao;
    private volatile boolean lider;
    private volatile Consumer<Boolean> ouvinteLideranca = l -> { };

    public CanalDados(String caminhoXml, String nomeNo, int tamanhoCluster) {
        this.caminhoXml = caminhoXml;
        this.nomeNo = nomeNo;
        this.tamanhoCluster = tamanhoCluster;
        this.maioria = tamanhoCluster / 2 + 1;
        this.bancoMemoria = new DadosEmMemoria();
    }

    public void aoMudarLideranca(Consumer<Boolean> ouvinte) {
        this.ouvinteLideranca = ouvinte;
    }

    public void iniciar() throws Exception {
        try {
            metodoAplicarOperacao = CanalDados.class.getMethod("aplicarOperacao", OperacaoDados.class);
            canal = new JChannel(caminhoXml);
            canal.setName(nomeNo);
            despachante = new RpcDispatcher(canal, this).setReceiver(this);
            canal.connect(NOME_CLUSTER);
            System.out.println("[" + nomeNo + "] Conectado ao cluster '" + NOME_CLUSTER
                    + "' (Quórum exigido: " + maioria + "/" + tamanhoCluster + ").");
        } catch (Exception e) {
            System.err.println("[FE01 - ERRO DE INICIALIZAÇÃO] Falha ao carregar XML ou iniciar canal JGroups: " + e.getMessage());
            throw e;
        }
    }

    public boolean lider() {
        return lider;
    }

    public boolean temMaioria() {
        View v = visao;
        return v != null && v.size() >= maioria;
    }

    // ---- métodos de escrita com quórum de maioria  ----

    public boolean replicarInsercao(Conta conta) throws Exception {
        return replicarComQuorum(OperacaoDados.inserir(conta));
    }

    public boolean replicarAtualizacao(Conta conta) throws Exception {
        return replicarComQuorum(OperacaoDados.atualizar(conta));
    }

    public boolean replicarRemocao(String uid) throws Exception {
        return replicarComQuorum(OperacaoDados.remover(uid));
    }

    public boolean replicarTransacao(String uid, Transacao transacao) throws Exception {
        return replicarComQuorum(OperacaoDados.registrarTransacao(uid, transacao));
    }

    public boolean replicarTransferenciaAtomica(String uidOrigem, String uidDestino, double valor,
                                                String idTransacao, long timestamp) throws Exception {
        return replicarComQuorum(
                OperacaoDados.transferir(uidOrigem, uidDestino, valor, idTransacao, timestamp));
    }

    private boolean replicarComQuorum(OperacaoDados operacao) throws Exception {
        if (canal == null || !canal.isConnected() || despachante == null) {
            throw new IllegalStateException("Canal JGroups não está conectado.");
        }
        if (!temMaioria()) {
            throw new IllegalStateException("Sem quórum de maioria para escrita (ativos: "
                    + (visao != null ? visao.size() : 0) + ", exigido: " + maioria + ").");
        }

        // Filtro de quórum: libera a chamada assim que o número de ACKs positivos atingir a maioria
        AtomicInteger confirmacoes = new AtomicInteger(0);
        RspFilter filtroMaioria = new RspFilter() {
            @Override
            public boolean isAcceptable(Object response, Address sender) {
                if (Boolean.TRUE.equals(response)) {
                    confirmacoes.incrementAndGet();
                    return true;
                }
                return false;
            }

            @Override
            public boolean needMoreResponses() {
                return confirmacoes.get() < maioria;
            }
        };

        RequestOptions opcoes = new RequestOptions(ResponseMode.GET_ALL, TIMEOUT_QUORUM_MS)
                .rspFilter(filtroMaioria);
        MethodCall chamada = new MethodCall(metodoAplicarOperacao, operacao);

        RspList<Boolean> respostas = despachante.callRemoteMethods(null, chamada, opcoes);

        int totalConfirmado = 0;
        for (Rsp<Boolean> rsp : respostas.values()) {
            if (rsp.wasReceived() && !rsp.hasException() && Boolean.TRUE.equals(rsp.getValue())) {
                totalConfirmado++;
            }
        }

        boolean quorumAtingido = totalConfirmado >= maioria;
        System.out.println("[" + nomeNo + "][QUÓRUM " + operacao.getTipo() + "] Confirmações: "
                + totalConfirmado + "/" + tamanhoCluster + " (mínimo: " + maioria + ") -> "
                + (quorumAtingido ? "COMMITADO" : "FALHA DE QUÓRUM"));

        return quorumAtingido;
    }

    // ---- Método invocado remotamente pelo RpcDispatcher em TODAS as réplicas ----

    public boolean aplicarOperacao(OperacaoDados op) {
        switch (op.getTipo()) {
            case INSERIR:
                boolean inseriu = bancoMemoria.inserirConta(op.getConta());
                System.out.println("[" + nomeNo + "][RÉPLICA] INSERIR conta " + op.getUid() + " -> " + inseriu);
                return inseriu;

            case ATUALIZAR:
                boolean atualizou = bancoMemoria.atualizarConta(op.getConta());
                System.out.println("[" + nomeNo + "][RÉPLICA] ATUALIZAR conta " + op.getUid() + " -> " + atualizou);
                return atualizou;

            case REMOVER:
                boolean removeu = bancoMemoria.removerConta(op.getUid());
                System.out.println("[" + nomeNo + "][RÉPLICA] REMOVER conta " + op.getUid() + " -> " + removeu);
                return removeu;

            case REGISTRAR_TRANSACAO:
                bancoMemoria.registrarTransacao(op.getUid(), op.getTransacao());
                System.out.println("[" + nomeNo + "][RÉPLICA] TRANSACAO conta " + op.getUid());
                return true;

            case TRANSFERIR:
                boolean transferiu = bancoMemoria.executarTransferenciaLocal(
                        op.getUid(), op.getUidDestino(), op.getValor(), op.getIdTransacao(), op.getTimestamp());
                System.out.println("[" + nomeNo + "][RÉPLICA] TRANSFERIR " + op.getUid()
                        + " -> " + op.getUidDestino() + " (R$ " + op.getValor() + ") -> " + transferiu);
                return transferiu;

            default:
                return false;
        }
    }

    // ---- Receiver (View) ----

    @Override
    public void viewAccepted(View novaView) {
        this.visao = novaView;
        boolean eraLider = lider;
        lider = novaView != null
                && !novaView.getMembers().isEmpty()
                && novaView.getMembers().get(0).equals(canal.getAddress())
                && novaView.size() >= maioria;

        System.out.println("[View JGroups - " + nomeNo + "] ID: " + novaView.getViewId()
                + " | Membros (" + novaView.size() + "/" + tamanhoCluster + "): " + novaView.getMembers()
                + (lider ? " | COORDENADOR" : "")
                + (novaView.size() >= maioria ? "" : " | SEM MAIORIA"));

        if (lider || eraLider) {
            boolean agora = lider;
            try {
                avisos.execute(() -> ouvinteLideranca.accept(agora));
            } catch (RejectedExecutionException ignored) { }
        }
    }

    public DadosEmMemoria getBancoMemoria() {
        return bancoMemoria;
    }

    @Override
    public void close() {
        avisos.shutdownNow();
        if (despachante != null) {
            despachante.stop();
        }
        if (canal != null && canal.isOpen()) {
            canal.close();
        }
    }
}