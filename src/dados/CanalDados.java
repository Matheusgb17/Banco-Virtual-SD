package dados;

import common.Conta;
import common.Transacao;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.jgroups.JChannel;
import org.jgroups.Message;
import org.jgroups.ObjectMessage;
import org.jgroups.Receiver;
import org.jgroups.View;

public class CanalDados implements Receiver, AutoCloseable {

    private static final String NOME_CLUSTER = "DadosCluster";

    private final String caminhoXml;
    private final String nomeNo;
    private final int maioria;
    private final DadosEmMemoria bancoMemoria;
    private final ExecutorService avisos = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dados-lideranca");
        t.setDaemon(true);
        return t;
    });

    private JChannel canal;
    private volatile View visao;
    private volatile boolean lider;
    private volatile Consumer<Boolean> ouvinteLideranca = l -> {};

    public CanalDados(String caminhoXml, String nomeNo, int tamanhoCluster) {
        this.caminhoXml = caminhoXml;
        this.nomeNo = nomeNo;
        this.maioria = tamanhoCluster/ 2 + 1;
        this.bancoMemoria = new DadosEmMemoria();
    }

    public void aoMudarLideranca(Consumer<Boolean> ouvinte) {
        this.ouvinteLideranca = ouvinte;
    }

    public void iniciar() throws Exception {
        try {
            canal = new JChannel(caminhoXml);
            canal.setName(nomeNo);
            canal.setReceiver(this);
            canal.connect(NOME_CLUSTER);
            System.out.println("[" + nomeNo + "] Conectado ao cluster '" + NOME_CLUSTER + "'.");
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
    
    // ---- Métodos de Escrita Replicada (enviam via multicast ordenado pelo SEQUENCER) ----

    public void replicarInsercao(Conta conta) throws Exception {
        enviarOperacao(OperacaoDados.inserir(conta));
    }

    public void replicarAtualizacao(Conta conta) throws Exception {
        enviarOperacao(OperacaoDados.atualizar(conta));
    }

    public void replicarRemocao(String uid) throws Exception {
        enviarOperacao(OperacaoDados.remover(uid));
    }

    public void replicarTransacao(String uid, Transacao transacao) throws Exception {
        enviarOperacao(OperacaoDados.registrarTransacao(uid, transacao));
    }

    private void enviarOperacao(OperacaoDados operacao) throws Exception {
        if (canal == null || !canal.isConnected()) {
            throw new IllegalStateException("Canal JGroups não está conectado.");
        }
        // Destino null = multicast para todo o cluster passando pelo SEQUENCER
        canal.send(new ObjectMessage(null, operacao));
    }

    // ---- Recebimento e view ----

    @Override
    public void receive(Message msg) {
        Object payload = msg.getObject();
        if (!(payload instanceof OperacaoDados)) {
            return;
        }

        OperacaoDados op = (OperacaoDados) payload;
        switch (op.getTipo()) {
            case INSERIR:
                bancoMemoria.inserirConta(op.getConta());
                System.out.println("[" + nomeNo + "][REPLICADO] INSERIR conta " + op.getUid());
                break;
            case ATUALIZAR:
                bancoMemoria.atualizarConta(op.getConta());
                System.out.println("[" + nomeNo + "][REPLICADO] ATUALIZAR conta " + op.getUid());
                break;
            case REMOVER:
                bancoMemoria.removerConta(op.getUid());
                System.out.println("[" + nomeNo + "][REPLICADO] REMOVER conta " + op.getUid());
                break;
            case REGISTRAR_TRANSACAO:
                bancoMemoria.registrarTransacao(op.getUid(), op.getTransacao());
                System.out.println("[" + nomeNo + "][REPLICADO] TRANSACAO na conta " + op.getUid());
                break;
        }
    }

    @Override
    public void viewAccepted(View novaView) {
        this.visao = novaView;
        boolean eraLider = lider;
        lider = novaView != null
                && !novaView.getMembers().isEmpty()
                && novaView.getMembers().get(0).equals(canal.getAddress())
                && novaView.size() >= maioria;

        System.out.println("[View JGroups - " + nomeNo + "] ID: " + novaView.getViewId()
                + " | Membros (" + novaView.size() + "): " + novaView.getMembers()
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
        if (canal != null && canal.isOpen()) {
            canal.close();
        }
    }
}