package dados;

import common.Conta;
import common.Transacao;
import org.jgroups.JChannel;
import org.jgroups.Message;
import org.jgroups.ObjectMessage;
import org.jgroups.Receiver;
import org.jgroups.View;

public class CanalDados implements Receiver, AutoCloseable {

    private static final String NOME_CLUSTER = "DadosCluster";

    private final String caminhoXml;
    private final String nomeNo;
    private final DadosEmMemoria bancoMemoria;
    private JChannel canal;

    public CanalDados(String caminhoXml, String nomeNo) {
        this.caminhoXml = caminhoXml;
        this.nomeNo = nomeNo;
        this.bancoMemoria = new DadosEmMemoria();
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

    // ---- Recebimento Ordenado e Aplicação no CRUD Local ----

    @Override
    public void receive(Message msg) {
        Object payload = msg.getObject();
        if (!(payload instanceof OperacaoDados)) {
            return;
        }

        OperacaoDados op = (OperacaoDados) payload;
        switch (op.getTipo()) {
            case INSERIR:
                boolean inseriu = bancoMemoria.inserirConta(op.getConta());
                System.out.println("[" + nomeNo + "][REPLICADO] INSERIR conta " + op.getUid()
                        + " | Sucesso: " + inseriu + " | Total em memória: " + bancoMemoria.listarTodasContas().size());
                break;

            case ATUALIZAR:
                boolean atualizou = bancoMemoria.atualizarConta(op.getConta());
                System.out.println("[" + nomeNo + "][REPLICADO] ATUALIZAR conta " + op.getUid()
                        + " | Novo saldo: " + (op.getConta() != null ? op.getConta().getSaldo() : "N/A")
                        + " | Sucesso: " + atualizou);
                break;

            case REMOVER:
                boolean removeu = bancoMemoria.removerConta(op.getUid());
                System.out.println("[" + nomeNo + "][REPLICADO] REMOVER conta " + op.getUid()
                        + " | Sucesso: " + removeu + " | Total em memória: " + bancoMemoria.listarTodasContas().size());
                break;

            case REGISTRAR_TRANSACAO:
                bancoMemoria.registrarTransacao(op.getUid(), op.getTransacao());
                System.out.println("[" + nomeNo + "][REPLICADO] TRANSACAO na conta " + op.getUid());
                break;
        }
    }

    @Override
    public void viewAccepted(View novaView) {
        System.out.println("[View JGroups - " + nomeNo + "] ID: " + novaView.getViewId()
                + " | Total de membros: " + novaView.size()
                + " | Membros: " + novaView.getMembers()
                + " | Coordenador: " + novaView.getCoord());
    }

    public DadosEmMemoria getBancoMemoria() {
        return bancoMemoria;
    }

    @Override
    public void close() {
        if (canal != null && canal.isOpen()) {
            canal.close();
        }
    }
}