package common.mock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import common.Conta;
import common.IDadosService;
import common.Transacao;

/** Mock da camada de Dados: um único nó, em memória, sem replicação. */
public class DadosEmMemoria implements IDadosService {

    private final Map<String, Conta> contas = new HashMap<>();
    private final Map<String, List<Transacao>> extratos = new HashMap<>();

    @Override
    public synchronized boolean persistirConta(Conta conta) {
        if (conta == null || conta.getUid() == null) {
            return false;
        }
        boolean nova = !contas.containsKey(conta.getUid());
        contas.put(conta.getUid(), copia(conta));
        if (nova) {
            registrar(conta.getUid(), null, conta.getUid(), conta.getSaldo(), Transacao.ABERTURA);
        }
        return true;
    }

    @Override
    public synchronized Conta buscarContaPorUid(String uid) {
        Conta conta = contas.get(uid);
        return conta == null ? null : copia(conta);
    }

    @Override
    public synchronized List<Conta> buscarContaPorNome(String nome) {
        String trecho = nome == null ? "" : nome.trim().toLowerCase(Locale.ROOT);
        List<Conta> encontradas = new ArrayList<>();
        for (Conta conta : contas.values()) {
            if (conta.getNomeCliente().toLowerCase(Locale.ROOT).contains(trecho)) {
                encontradas.add(copia(conta));
            }
        }
        return encontradas;
    }

    @Override
    public synchronized double obterSaldo(String uid) {
        Conta conta = contas.get(uid);
        return conta == null ? 0.0 : conta.getSaldo();
    }

    @Override
    public synchronized List<Transacao> obterExtrato(String uid) {
        return new ArrayList<>(extratos.getOrDefault(uid, List.of()));
    }

    @Override
    public synchronized boolean executarTransferenciaAtomica(String uidOrigem, String uidDestino, double valor) {
        Conta origem = contas.get(uidOrigem);
        Conta destino = contas.get(uidDestino);
        if (origem == null || destino == null || origem == destino || valor <= 0 || origem.getSaldo() < valor) {
            return false;
        }
        origem.setSaldo(centavos(origem.getSaldo() - valor));
        destino.setSaldo(centavos(destino.getSaldo() + valor));
        registrar(uidOrigem, uidOrigem, uidDestino, valor, Transacao.TRANSFERENCIA_ENVIADA);
        registrar(uidDestino, uidOrigem, uidDestino, valor, Transacao.TRANSFERENCIA_RECEBIDA);
        return true;
    }

    @Override
    public synchronized double calcularMontanteTotal() {
        double total = 0.0;
        for (Conta conta : contas.values()) {
            total += conta.getSaldo();
        }
        return centavos(total);
    }

    private void registrar(String dono, String origem, String destino, double valor, String tipo) {
        Transacao transacao = new Transacao(UUID.randomUUID().toString(), origem, destino, valor,
                System.currentTimeMillis(), tipo);
        extratos.computeIfAbsent(dono, k -> new ArrayList<>()).add(transacao);
    }

    private static double centavos(double valor) {
        return Math.round(valor * 100.0) / 100.0;
    }

    private static Conta copia(Conta c) {
        return new Conta(c.getUid(), c.getNomeCliente(), c.getSenhaHash(), c.getSaldo());
    }
}
