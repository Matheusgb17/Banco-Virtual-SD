package dados;

import common.Conta;
import common.Transacao;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
        if (contas.putIfAbsent(conta.getUid(), conta) != null){
            return false;
        }  
        List<Transacao> extratoInicial = new CopyOnWriteArrayList<>();
        extratoInicial.add(new Transacao(
                UUID.randomUUID().toString(),
                null,
                conta.getUid(),
                conta.getSaldo(),
                System.currentTimeMillis(),
                "ABERTURA"
        ));
        transacoes.put(conta.getUid(), extratoInicial);
        return true;  
    }

    public void registrarTransacao(String uidConta, Transacao transacao) {
        transacoes.computeIfAbsent(uidConta, k -> new CopyOnWriteArrayList<>()).add(transacao);
    }

    // READ
    public Conta buscarPorUid(String uid) {
        if (uid == null) return null;
        return contas.get(uid);
    }

    public List<Conta> buscarPorNome(String nome) {
        List<Conta> encontrados = new ArrayList<>();
        if (nome == null || nome.isBlank()){
            return encontrados;
        }
        String termo = nome.trim().toLowerCase();
        for (Conta c : contas.values()) {
            if (c.getNomeCliente() != null && c.getNomeCliente().toLowerCase().contains(termo)) {
                encontrados.add(c);
            }
        }
        return encontrados;
    }

    public double obterSaldo(String uid) {
        Conta c = buscarPorUid(uid);
        return (c != null) ? c.getSaldo() : -1.0;

    }

    public List<Transacao> obterExtrato(String uid) {
        if (uid == null) return new ArrayList<>();
        List<Transacao> lista = transacoes.get(uid);
        return (lista != null) ? new ArrayList<>(lista) : new ArrayList<>();
    }

    public double calcularMontanteTotal() {
        double soma = 0.0;
        for (Conta c : contas.values()) {
            soma += c.getSaldo();
        }
        return soma;
    }

    public List<Conta> listarTodasContas() {
        return new ArrayList<>(contas.values());
    }

    // UPDATE
    public boolean atualizarConta(Conta conta) {
        if (conta == null || !contas.containsKey(conta.getUid())) {
            return false;
        }
        contas.put(conta.getUid(), conta);
        return true;
    }

    public synchronized boolean executarTransferenciaLocal(String uidOrigem, String uidDestino, double valor,
                                                           String idTransacao, long timestamp) {
        if (uidOrigem == null || uidDestino == null || uidOrigem.equals(uidDestino) || valor <= 0) {
            return false;
        }
        Conta origem = contas.get(uidOrigem);
        Conta destino = contas.get(uidDestino);
        if (origem == null || destino == null || origem.getSaldo() < valor) {
            return false;
        }

        // Snapshot para rollback em caso de exceção inesperada
        double saldoAnteriorOrigem = origem.getSaldo();
        double saldoAnteriorDestino = destino.getSaldo();

        try {
            Conta origemAtualizada = new Conta(
                    origem.getUid(), origem.getNomeCliente(), origem.getSenhaHash(), saldoAnteriorOrigem - valor);
            Conta destinoAtualizada = new Conta(
                    destino.getUid(), destino.getNomeCliente(), destino.getSenhaHash(), saldoAnteriorDestino + valor);

            contas.put(uidOrigem, origemAtualizada);
            contas.put(uidDestino, destinoAtualizada);

            registrarTransacao(uidOrigem, new Transacao(
                    idTransacao, uidOrigem, uidDestino, valor, timestamp, "TRANSFERENCIA_ENVIADA"));
            registrarTransacao(uidDestino, new Transacao(
                    idTransacao, uidOrigem, uidDestino, valor, timestamp, "TRANSFERENCIA_RECEBIDA"));
            return true;
        } catch (Exception e) {
            // Rollback local 
            contas.put(uidOrigem, new Conta(
                    origem.getUid(), origem.getNomeCliente(), origem.getSenhaHash(), saldoAnteriorOrigem));
            contas.put(uidDestino, new Conta(
                    destino.getUid(), destino.getNomeCliente(), destino.getSenhaHash(), saldoAnteriorDestino));
            return false;
        }
    }

    // DELETE
    public boolean removerConta(String uid) {
        transacoes.remove(uid);
        return contas.remove(uid) != null;
    }
}