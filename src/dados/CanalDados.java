package dados;

import common.Conta;
import common.Transacao;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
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
    private static final long TIMEOUT_ESTADO_MS = 10000;

    private final String caminhoXml;
    private final String nomeNo;
    private final int tamanhoCluster;
    private final int maioria;
    private final DadosEmMemoria bancoMemoria;
    private final PersistenciaLocal persistencia;
    private final ExecutorService avisos = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dados-lideranca");
        t.setDaemon(true);
        return t;
    });

    // Conciliação no reinício: ninguém atende até comparar versões com a maioria e copiar a mais nova.
    private final ExecutorService conciliador = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dados-conciliacao");
        t.setDaemon(true);
        return t;
    });

    private JChannel canal;
    private RpcDispatcher despachante;
    private Method metodoAplicarOperacao;
    private Method metodoInfoEstado;
    private volatile View visao;
    private volatile boolean lider;
    private volatile boolean conciliado;          // já comparou o estado com a maioria
    private volatile boolean aceitarEstadoAntigo; // força o setState a aceitar versão menor
    private volatile Consumer<Boolean> ouvinteLideranca = l -> { };

    public CanalDados(String caminhoXml, String nomeNo, int tamanhoCluster) {
        this.caminhoXml = caminhoXml;
        this.nomeNo = nomeNo;
        this.tamanhoCluster = tamanhoCluster;
        this.maioria = tamanhoCluster / 2 + 1;
        this.bancoMemoria = new DadosEmMemoria();
        this.persistencia = new PersistenciaLocal(nomeNo);
    }

    public void aoMudarLideranca(Consumer<Boolean> ouvinte) {
        this.ouvinteLideranca = ouvinte;
    }

    public void iniciar() throws Exception {
        try {
            // Restaura o último snapshot íntegro salvo em disco antes de ingressar no grupo
            EstadoDados estadoDisco = persistencia.carregar();
            if (estadoDisco != null) {
                bancoMemoria.restaurarSnapshot(estadoDisco);
            }

            metodoAplicarOperacao = CanalDados.class.getMethod("aplicarOperacao", OperacaoDados.class);
            metodoInfoEstado = CanalDados.class.getMethod("infoEstado");
            canal = new JChannel(caminhoXml);
            canal.setName(nomeNo);
            despachante = new RpcDispatcher(canal, this).setReceiver(this);
            canal.connect(NOME_CLUSTER);

            // Solicita o estado atualizado ao coordenador caso já existam membros ativos
            View visaoAtual = canal.getView();
            if (visaoAtual != null && visaoAtual.size() > 1) {
                System.out.println("[" + nomeNo + "][STATE TRANSFER] Solicitando snapshot atualizado ao coordenador...");
                canal.getState(null, TIMEOUT_ESTADO_MS);
            }

            System.out.println("[" + nomeNo + "] Conectado ao cluster '" + NOME_CLUSTER
                    + "' (Quórum exigido: " + maioria + "/" + tamanhoCluster
                    + " | Versão local: " + bancoMemoria.getVersaoEstado() + ").");
            agendarConciliacao(); // a visão pode ter chegado antes do canal estar pronto
        } catch (Exception e) {
            System.err.println("[FE01 - ERRO DE INICIALIZAÇÃO] Falha ao iniciar canal ou transferir estado: " + e.getMessage());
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

    // Serializa o snapshot atual em memória para envio a nós ingressantes
    @Override
    public void getState(OutputStream output) throws Exception {
        EstadoDados snapshot = bancoMemoria.gerarSnapshot();
        try (ObjectOutputStream oos = new ObjectOutputStream(output)) {
            oos.writeObject(snapshot);
            oos.flush();
        }
        System.out.println("[" + nomeNo + "][STATE TRANSFER] Snapshot enviado | Versão: "
                + snapshot.getVersaoEstado() + " | Contas: " + snapshot.getContas().size());
    }

    // Valida integridade (CRC32) e aplica o snapshot recebido do coordenador
    @Override
    public void setState(InputStream input) throws Exception {
        try (ObjectInputStream ois = new ObjectInputStream(input)) {
            Object obj = ois.readObject();
            if (!(obj instanceof EstadoDados)) {
                throw new IllegalStateException("Objeto de estado inválido recebido no setState.");
            }
            EstadoDados snapshotRecebido = (EstadoDados) obj;
            if (!snapshotRecebido.integro()) {
                throw new IllegalStateException("Checksum CRC32 inválido no estado transferido.");
            }

            long versaoAnterior = bancoMemoria.getVersaoEstado();
            if (snapshotRecebido.getVersaoEstado() >= versaoAnterior || aceitarEstadoAntigo) {
                bancoMemoria.restaurarSnapshot(snapshotRecebido);
                persistencia.salvar(snapshotRecebido);
                System.out.println("[" + nomeNo + "][STATE TRANSFER] Estado aplicado com sucesso | Versão: "
                        + versaoAnterior + " -> " + snapshotRecebido.getVersaoEstado()
                        + " | Contas: " + snapshotRecebido.getContas().size());
            } else {
                System.out.println("[" + nomeNo + "][STATE TRANSFER] Snapshot local já está mais recente (versão "
                        + versaoAnterior + " > " + snapshotRecebido.getVersaoEstado() + ").");
            }
        }
    }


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

    // Bloqueia até atingir confirmação de maioria (N/2 + 1) ou estourar o timeout
    private boolean replicarComQuorum(OperacaoDados operacao) throws Exception {
        if (canal == null || !canal.isConnected() || despachante == null) {
            throw new IllegalStateException("Canal JGroups não está conectado.");
        }
        if (!temMaioria()) {
            throw new IllegalStateException("Sem quórum de maioria para escrita (ativos: "
                    + (visao != null ? visao.size() : 0) + ", exigido: " + maioria + ").");
        }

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

    // Invocado via RPC pelo SEQUENCER em ordem global idêntica em todas as réplicas
    public boolean aplicarOperacao(OperacaoDados op) {
        boolean sucesso = false;
        switch (op.getTipo()) {
            case INSERIR:
                sucesso = bancoMemoria.inserirConta(op.getConta());
                System.out.println("[" + nomeNo + "][RÉPLICA] INSERIR conta " + op.getUid() + " -> " + sucesso);
                break;

            case ATUALIZAR:
                sucesso = bancoMemoria.atualizarConta(op.getConta());
                System.out.println("[" + nomeNo + "][RÉPLICA] ATUALIZAR conta " + op.getUid() + " -> " + sucesso);
                break;

            case REMOVER:
                sucesso = bancoMemoria.removerConta(op.getUid());
                System.out.println("[" + nomeNo + "][RÉPLICA] REMOVER conta " + op.getUid() + " -> " + sucesso);
                break;

            case REGISTRAR_TRANSACAO:
                bancoMemoria.registrarTransacao(op.getUid(), op.getTransacao());
                sucesso = true;
                System.out.println("[" + nomeNo + "][RÉPLICA] TRANSACAO conta " + op.getUid());
                break;

            case TRANSFERIR:
                sucesso = bancoMemoria.executarTransferenciaLocal(
                        op.getUid(), op.getUidDestino(), op.getValor(), op.getIdTransacao(), op.getTimestamp());
                System.out.println("[" + nomeNo + "][RÉPLICA] TRANSFERIR " + op.getUid()
                        + " -> " + op.getUidDestino() + " (R$ " + op.getValor() + ") -> " + sucesso);
                break;
        }

        if (sucesso) {
            persistencia.salvar(bancoMemoria.gerarSnapshot());
        }
        return sucesso;
    }

    // Define o coordenador como o primeiro membro da visão, desde que haja maioria ativa
    // e o estado já tenha sido conciliado com a maioria
    @Override
    public void viewAccepted(View novaView) {
        this.visao = novaView;
        atualizarLideranca();

        System.out.println("[View JGroups - " + nomeNo + "] ID: " + novaView.getViewId()
                + " | Membros (" + novaView.size() + "/" + tamanhoCluster + "): " + novaView.getMembers()
                + (lider ? " | COORDENADOR" : "")
                + (novaView.size() >= maioria ? "" : " | SEM MAIORIA")
                + (conciliado ? "" : " | AGUARDANDO CONCILIAÇÃO"));

        agendarConciliacao();
    }

    private synchronized void atualizarLideranca() {
        View v = visao;
        boolean eraLider = lider;
        lider = conciliado
                && canal != null
                && v != null
                && !v.getMembers().isEmpty()
                && v.getMembers().get(0).equals(canal.getAddress())
                && v.size() >= maioria;
        if (lider || eraLider) {
            boolean agora = lider;
            try {
                avisos.execute(() -> ouvinteLideranca.accept(agora));
            } catch (RejectedExecutionException ignored) { }
        }
    }

    // ---------------------------------------------------------------- conciliação no reinício

    /** RPC: [versão do estado local, 1 se este nó já está conciliado]. */
    public long[] infoEstado() {
        return new long[] {bancoMemoria.getVersaoEstado(), conciliado ? 1 : 0};
    }

    private void agendarConciliacao() {
        if (conciliado || metodoInfoEstado == null || !temMaioria()) {
            return;
        }
        try {
            conciliador.execute(this::conciliar);
        } catch (RejectedExecutionException ignored) { }
    }

    /**
     * Religamento após queda total: cada nó carregou o próprio disco e eles podem estar em versões
     * diferentes. Com a maioria online, pergunta a versão de todos e copia o estado:
     *   - de um nó já conciliado (grupo já em operação): adota o do coordenador, mesmo se menor;
     *   - senão, do nó com a maior versão. Escrita confirmada por quórum está em pelo menos
     *     um nó de qualquer maioria, então a maior versão da maioria não perde nada confirmado.
     * Só depois disso o nó pode ser coordenador e atender (exigirLider).
     */
    private void conciliar() {
        if (conciliado || !temMaioria()) {
            return;
        }
        try {
            RspList<long[]> respostas = despachante.callRemoteMethods(null,
                    new MethodCall(metodoInfoEstado), new RequestOptions(ResponseMode.GET_ALL, TIMEOUT_QUORUM_MS));

            Address fonte = null;
            long maiorVersao = bancoMemoria.getVersaoEstado();
            boolean grupoEmOperacao = false;
            View v = visao;
            for (Address membro : v.getMembers()) { // ordem da visão: desempate pelo mais antigo
                Rsp<long[]> rsp = respostas.get(membro);
                if (rsp == null || !rsp.wasReceived() || rsp.hasException() || rsp.getValue() == null) {
                    continue;
                }
                if (rsp.getValue()[1] == 1 && !membro.equals(canal.getAddress())) {
                    grupoEmOperacao = true;
                }
            }
            if (grupoEmOperacao) {
                fonte = v.getMembers().get(0);
            } else {
                for (Address membro : v.getMembers()) {
                    Rsp<long[]> rsp = respostas.get(membro);
                    if (rsp != null && rsp.wasReceived() && !rsp.hasException() && rsp.getValue() != null
                            && rsp.getValue()[0] > maiorVersao) {
                        maiorVersao = rsp.getValue()[0];
                        fonte = membro;
                    }
                }
            }

            if (fonte != null && !fonte.equals(canal.getAddress())) {
                System.out.println("[" + nomeNo + "][CONCILIAÇÃO] copiando estado de " + fonte
                        + (grupoEmOperacao ? " (grupo já em operação)" : " (versão " + maiorVersao + ")"));
                aceitarEstadoAntigo = grupoEmOperacao;
                try {
                    canal.getState(fonte, TIMEOUT_ESTADO_MS);
                } finally {
                    aceitarEstadoAntigo = false;
                }
            }
            conciliado = true;
            System.out.println("[" + nomeNo + "][CONCILIAÇÃO] concluída | Versão: " + bancoMemoria.getVersaoEstado()
                    + " | Contas: " + bancoMemoria.listarTodasContas().size());
            atualizarLideranca();
        } catch (Exception e) {
            System.err.println("[" + nomeNo + "][CONCILIAÇÃO] falhou; nova tentativa na próxima visão: " + e);
        }
    }

    public DadosEmMemoria getBancoMemoria() {
        return bancoMemoria;
    }

    @Override
    public void close() {
        persistencia.salvar(bancoMemoria.gerarSnapshot());
        conciliador.shutdownNow();
        avisos.shutdownNow();
        if (despachante != null) {
            despachante.stop();
        }
        if (canal != null && canal.isOpen()) {
            canal.close();
        }
    }
}