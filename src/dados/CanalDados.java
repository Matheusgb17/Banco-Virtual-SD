package dados;

import java.io.File;
import org.jgroups.JChannel;
import org.jgroups.Message;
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
            System.err.println("[FE01 - ERRO DE INICIALIZAÇÃO] Falha ao iniciar canal JGroups: " + e.getMessage());
            throw e;
        }
    }

    @Override
    public void viewAccepted(View novaView) {
        System.out.println("[View JGroups - " + nomeNo + "] ID: " + novaView.getViewId()
                + " | Total de membros: " + novaView.size()
                + " | Membros: " + novaView.getMembers()
                + " | Coordenador: " + novaView.getCoord());
    }

    @Override
    public void receive(Message msg) {
        System.out.println("[" + nomeNo + "] Mensagem recebida de " + msg.getSrc() + ": " + msg.getObject());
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