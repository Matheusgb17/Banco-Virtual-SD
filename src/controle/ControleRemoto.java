package controle;

import java.rmi.RemoteException;
import java.util.function.BooleanSupplier;

import common.IControleService;
import common.RespostaOperacao;

/** Só atende chamadas RPC enquanto o nó for o coordenador; os demais forçam o Gateway a refazer o lookup. */
public class ControleRemoto implements IControleService {

    private final IControleService servico;
    private final BooleanSupplier lider;

    public ControleRemoto(IControleService servico, BooleanSupplier lider) {
        this.servico = servico;
        this.lider = lider;
    }

    private void exigirLideranca() throws RemoteException {
        if (!lider.getAsBoolean()) {
            throw new RemoteException("Este nó não é o coordenador do Controle.");
        }
    }

    @Override
    public RespostaOperacao processarAberturaConta(String nome, String senhaHash) throws RemoteException {
        exigirLideranca();
        return servico.processarAberturaConta(nome, senhaHash);
    }

    @Override
    public RespostaOperacao autenticar(String uid, String senhaHash) throws RemoteException {
        exigirLideranca();
        return servico.autenticar(uid, senhaHash);
    }

    @Override
    public RespostaOperacao encerrarSessao(String uid) throws RemoteException {
        exigirLideranca();
        return servico.encerrarSessao(uid);
    }

    @Override
    public RespostaOperacao processarTransferencia(String uidOrigem, String uidDestino, double valor)
            throws RemoteException {
        exigirLideranca();
        return servico.processarTransferencia(uidOrigem, uidDestino, valor);
    }

    @Override
    public RespostaOperacao processarTransferencia(String idRequisicao, String uidOrigem, String uidDestino,
                                                   double valor) throws RemoteException {
        exigirLideranca();
        return servico.processarTransferencia(idRequisicao, uidOrigem, uidDestino, valor);
    }

    @Override
    public boolean validarSessaoAtiva(String uid) throws RemoteException {
        exigirLideranca();
        return servico.validarSessaoAtiva(uid);
    }
}
