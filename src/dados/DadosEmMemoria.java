package dados;

import common.Conta;
import common.Transacao;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class DadosEmMemoria {

    private final Map<String, Conta> contas = new ConcurrentHashMap<>();
    private final Map<String, List<Transacao>> transacoes = new ConcurrentHashMap<>();

    // CREATE
    public boolean inserirConta(Conta conta) {
        if (conta == null || conta.getUid() == null) {
            return false;
        }
        return contas.putIfAbsent(conta.getUid(), conta) == null;
    }

    public void registrarTransacao(String uidConta, Transacao transacao) {
        transacoes.computeIfAbsent(uidConta, k -> new CopyOnWriteArrayList<>()).add(transacao);
    }

    // READ
    public Conta buscarPorUid(String uid) {
        return contas.get(uid);
    }

    public List<Conta> listarTodasContas() {
        return new ArrayList<>(contas.values());
    }

    public List<Transacao> listarTransacoes(String uid) {
        return new ArrayList<>(transacoes.getOrDefault(uid, List.of()));
    }

    // UPDATE
    public boolean atualizarConta(Conta conta) {
        if (conta == null || !contas.containsKey(conta.getUid())) {
            return false;
        }
        contas.put(conta.getUid(), conta);
        return true;
    }

    // DELETE
    public boolean removerConta(String uid) {
        transacoes.remove(uid);
        return contas.remove(uid) != null;
    }
}