package borda;

import java.rmi.ConnectException;
import java.rmi.ConnectIOException;
import java.rmi.NoSuchObjectException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.ServerException;
import java.rmi.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import common.Conta;
import common.IBancoGateway;
import common.IControleService;
import common.IDadosService;
import common.RespostaOperacao;
import common.Transacao;
import common.util.Hash;

/**
 * Gateway: recebe as chamadas do cliente e as encaminha ao coordenador do Controle
 * (operações de escrita e sessão) ou aos Dados (consultas, após validar a sessão no Controle).
 */
public class GatewayServiceImpl implements IBancoGateway {

    static final double MONTANTE_INDISPONIVEL = -1.0;
    static final String MSG_SESSAO_INVALIDA = "Erro: Sessão inválida ou expirada. Faça login novamente.";

    private static final int TENTATIVAS = 8;
    private static final int TENTATIVAS_TRANSFERENCIA = 3;
    private static final String MSG_TRANSFERENCIA_INCERTA = "Não foi possível confirmar a transferência";

    private final ReferenciaRemota<IControleService> controle;
    private final ReferenciaRemota<IDadosService> dados;
    private volatile long esperaEntreTentativasMs = 1000;

    public GatewayServiceImpl(String hostRegistro, int portaRegistro) {
        this.controle = new ReferenciaRemota<>(hostRegistro, portaRegistro, IControleService.NOME_RMI,
                IControleService.class);
        this.dados = new ReferenciaRemota<>(hostRegistro, portaRegistro, IDadosService.NOME_RMI,
                IDadosService.class);
    }

    public void setEsperaEntreTentativasMs(long ms) {
        this.esperaEntreTentativasMs = ms;
    }

    // ---------------------------------------------------------------- operações

    @Override
    public RespostaOperacao criarConta(String nome, String senha) {
        log("criarConta nome=" + nome);
        if (emBranco(nome) || emBranco(senha)) {
            return falha("Erro: Nome e senha são obrigatórios.");
        }
        String senhaHash = Hash.sha256(senha);
        // Não é idempotente: só repete se a chamada com certeza não foi executada.
        return viaControle(false, c -> c.processarAberturaConta(nome, senhaHash));
    }

    @Override
    public RespostaOperacao login(String uid, String senha) {
        log("login uid=" + uid);
        if (emBranco(uid) || emBranco(senha)) {
            return falha("UID ou senha incorretos");
        }
        String senhaHash = Hash.sha256(senha);
        return viaControle(true, c -> c.autenticar(uid.trim(), senhaHash));
    }

    @Override
    public RespostaOperacao logout(String uid) {
        log("logout uid=" + uid);
        return viaControle(true, c -> c.encerrarSessao(uid));
    }

    @Override
    public RespostaOperacao consultarSaldo(String uid) {
        log("consultarSaldo uid=" + uid);
        RespostaOperacao semSessao = exigirSessao(uid);
        if (semSessao != null) {
            return semSessao;
        }
        try {
            double saldo = comServico(dados, true, d -> d.obterSaldo(uid));
            return sucesso("Saldo consultado.", saldo);
        } catch (RemoteException e) {
            return falha("Erro: Camada de Dados indisponível no momento. Tente novamente.");
        }
    }

    @Override
    public RespostaOperacao consultarExtrato(String uid) {
        log("consultarExtrato uid=" + uid);
        RespostaOperacao semSessao = exigirSessao(uid);
        if (semSessao != null) {
            return semSessao;
        }
        try {
            List<Transacao> extrato = comServico(dados, true, d -> d.obterExtrato(uid));
            return sucesso("Extrato consultado.", extrato == null ? new ArrayList<Transacao>() : new ArrayList<>(extrato));
        } catch (RemoteException e) {
            return falha("Erro: Camada de Dados indisponível no momento. Tente novamente.");
        }
    }

    @Override
    public RespostaOperacao pesquisarCliente(String nome) {
        log("pesquisarCliente nome=" + nome);
        if (emBranco(nome)) {
            return falha("Erro: Informe um nome para a pesquisa.");
        }
        try {
            List<Conta> encontradas = comServico(dados, true, d -> d.buscarContaPorNome(nome.trim()));
            // O cliente só precisa de UID e nome: nunca devolve hash de senha nem saldo de terceiros.
            ArrayList<Conta> publicas = new ArrayList<>();
            if (encontradas != null) {
                for (Conta c : encontradas) {
                    publicas.add(new Conta(c.getUid(), c.getNomeCliente(), null, 0.0));
                }
            }
            String msg = publicas.isEmpty() ? "Nenhum cliente encontrado." : publicas.size() + " cliente(s) encontrado(s).";
            return sucesso(msg, publicas);
        } catch (RemoteException e) {
            return falha("Erro: Camada de Dados indisponível no momento. Tente novamente.");
        }
    }

    @Override
    public RespostaOperacao requisitarTransferencia(String uidOrigem, String uidDestino, double valor) {
        log("requisitarTransferencia " + uidOrigem + " -> " + uidDestino + " valor=" + valor);
        // Um id por pedido do cliente: repetir com o mesmo id nunca transfere duas vezes.
        String idRequisicao = UUID.randomUUID().toString();
        RespostaOperacao resposta = null;
        for (int tentativa = 1; tentativa <= TENTATIVAS_TRANSFERENCIA; tentativa++) {
            resposta = viaControle(true, c -> c.processarTransferencia(idRequisicao, uidOrigem, uidDestino, valor));
            String msg = resposta.getMensagem();
            if (resposta.isSucesso() || msg == null || !msg.contains(MSG_TRANSFERENCIA_INCERTA)) {
                return resposta;
            }
            log("transferência " + idRequisicao + " sem confirmação; repetindo (" + tentativa + ")");
            pausar();
        }
        return resposta;
    }

    @Override
    public RespostaOperacao obterMontanteTotal() {
        double montante = montanteTotal();
        if (montante < 0) {
            return new RespostaOperacao(false, "Erro: Camada de Dados indisponível no momento.", null, montante);
        }
        return new RespostaOperacao(true, "Montante total consultado.", montante, montante);
    }

    // ---------------------------------------------------------------- infraestrutura

    @FunctionalInterface
    private interface Chamada<S, T> {
        T executar(S servico) throws RemoteException;
    }

    private RespostaOperacao viaControle(boolean repetivel, Chamada<IControleService, RespostaOperacao> chamada) {
        try {
            RespostaOperacao resposta = comServico(controle, repetivel, chamada);
            return resposta != null ? resposta : falha("Erro: Resposta vazia do Controle.");
        } catch (RemoteException e) {
            return falha("Erro: Serviço de Controle indisponível no momento. Tente novamente.");
        }
    }

    private RespostaOperacao exigirSessao(String uid) {
        if (emBranco(uid)) {
            return falha(MSG_SESSAO_INVALIDA);
        }
        try {
            if (!comServico(controle, true, c -> c.validarSessaoAtiva(uid))) {
                return falha(MSG_SESSAO_INVALIDA);
            }
            return null;
        } catch (RemoteException e) {
            return falha("Erro: Serviço de Controle indisponível no momento. Tente novamente.");
        }
    }

    /**
     * Executa a chamada no serviço; em falha descarta o stub, refaz o lookup e repete.
     * Chamadas não repetíveis só são repetidas quando com certeza não chegaram a executar.
     */
    private <S extends Remote, T> T comServico(ReferenciaRemota<S> ref, boolean repetivel, Chamada<S, T> chamada)
            throws RemoteException {
        RemoteException ultima = null;
        for (int tentativa = 1; tentativa <= TENTATIVAS; tentativa++) {
            S servico;
            try {
                servico = ref.obter();
            } catch (RemoteException e) {
                ultima = e;
                log("lookup de \"" + ref.nome() + "\" falhou (" + tentativa + "/" + TENTATIVAS + "): " + e.getMessage());
                pausar();
                continue;
            }
            try {
                return chamada.executar(servico);
            } catch (RemoteException e) {
                ultima = e;
                ref.invalidar();
                log("falha ao chamar \"" + ref.nome() + "\" (" + tentativa + "/" + TENTATIVAS + "): "
                        + causaRaiz(e) + "; refazendo lookup");
                if (!repetivel && !naoExecutada(e)) {
                    break;
                }
                pausar();
            }
        }
        throw ultima;
    }

    /**
     * Falhas em que o método remoto não chegou a ser executado: conexão recusada ou
     * nó de Controle que não é coordenador (lança RemoteException, que chega como ServerException).
     */
    private static boolean naoExecutada(RemoteException e) {
        return e instanceof ConnectException || e instanceof ConnectIOException
                || e instanceof NoSuchObjectException || e instanceof UnknownHostException
                || e instanceof ServerException;
    }

    private double montanteTotal() {
        for (int tentativa = 1; tentativa <= 2; tentativa++) {
            try {
                return dados.obter().calcularMontanteTotal();
            } catch (RemoteException | RuntimeException e) {
                dados.invalidar();
            }
        }
        return MONTANTE_INDISPONIVEL;
    }

    private RespostaOperacao sucesso(String mensagem, Object conteudo) {
        return new RespostaOperacao(true, mensagem, conteudo, montanteTotal());
    }

    private RespostaOperacao falha(String mensagem) {
        return new RespostaOperacao(false, mensagem, null, montanteTotal());
    }

    private void pausar() {
        try {
            Thread.sleep(esperaEntreTentativasMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String causaRaiz(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    private static boolean emBranco(String texto) {
        return texto == null || texto.trim().isEmpty();
    }

    private static void log(String texto) {
        System.out.println("[Gateway] " + texto);
    }
}
