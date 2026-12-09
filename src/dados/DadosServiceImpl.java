package dados;

import common.Conta;
import common.IDadosService;
import common.Transacao;
import java.rmi.RemoteException;
import java.util.List;
import java.util.UUID;

public class DadosServiceImpl implements IDadosService {

    private final CanalDados canal;
    private final DadosEmMemoria memoria;

    public DadosServiceImpl(CanalDados canal) {
        this.canal = canal;
        this.memoria = canal.getBancoMemoria();
    }

    private void exigirLider() throws RemoteException {
        if (!canal.lider()) {
            throw new RemoteException("Este nó de Dados não é o coordenador atual ou está sem quórum de maioria.");
        }
    }

    // ---- Consultas locais ----

    @Override
    public Conta buscarContaPorUid(String uid) throws RemoteException {
        exigirLider();
        return memoria.buscarPorUid(uid);
    }

    @Override
    public List<Conta> buscarContaPorNome(String nome) throws RemoteException {
        exigirLider();
        return memoria.buscarPorNome(nome);
    }

    @Override
    public double obterSaldo(String uid) throws RemoteException {
        exigirLider();
        return memoria.obterSaldo(uid);
    }

    @Override
    public List<Transacao> obterExtrato(String uid) throws RemoteException {
        exigirLider();
        return memoria.obterExtrato(uid);
    }

    @Override
    public double calcularMontanteTotal() throws RemoteException {
        exigirLider();
        return memoria.calcularMontanteTotal();
    }

    // ---- Escritas (serão aprimoradas com quórum/ACK no UC09) ----

    @Override
    public boolean persistirConta(Conta conta) throws RemoteException {
        exigirLider();
        if (conta == null || memoria.buscarPorUid(conta.getUid()) != null) {
            return false;
        }
        try {
            canal.replicarInsercao(conta);
            return true;
        } catch (Exception e) {
            throw new RemoteException("Falha ao replicar criação de conta", e);
        }
    }

    @Override
    public boolean executarTransferenciaAtomica(String uidOrigem, String uidDestino, double valor) throws RemoteException {
        exigirLider();
        Conta origem = memoria.buscarPorUid(uidOrigem);
        Conta destino = memoria.buscarPorUid(uidDestino);
        if (origem == null || destino == null || valor <= 0 || origem.getSaldo() < valor) {
            return false;
        }
        try {
            String idTx = UUID.randomUUID().toString();
            long agora = System.currentTimeMillis();

            Conta origemAtualizada = new Conta(origem.getUid(), origem.getNomeCliente(), origem.getSenhaHash(), origem.getSaldo() - valor);
            Conta destinoAtualizada = new Conta(destino.getUid(), destino.getNomeCliente(), destino.getSenhaHash(), destino.getSaldo() + valor);

            canal.replicarAtualizacao(origemAtualizada);
            canal.replicarAtualizacao(destinoAtualizada);
            canal.replicarTransacao(uidOrigem, new Transacao(idTx, uidOrigem, uidDestino, valor, agora, "TRANSFERENCIA_ENVIADA"));
            canal.replicarTransacao(uidDestino, new Transacao(idTx, uidOrigem, uidDestino, valor, agora, "TRANSFERENCIA_RECEBIDA"));
            return true;
        } catch (Exception e) {
            throw new RemoteException("Falha ao replicar transferência", e);
        }
    }
}