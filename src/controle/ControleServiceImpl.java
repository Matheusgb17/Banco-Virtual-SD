package controle;

import java.rmi.ConnectException;
import java.rmi.ConnectIOException;
import java.rmi.NoSuchObjectException;
import java.rmi.RemoteException;
import java.rmi.UnknownHostException;
import java.util.List;
import java.util.Locale;

import common.Conta;
import common.IControleService;
import common.IDadosService;
import common.RespostaOperacao;

public class ControleServiceImpl implements IControleService {

    static final String PREFIXO_TRAVA_CONTA = "conta:";
    static final String PREFIXO_TRAVA_NOME = "nome:";
    static final double SALDO_INICIAL = 1000.0;
    static final long BASE_UID = 1000;
    static final double MONTANTE_INDISPONIVEL = -1.0;

    private static final int TENTATIVAS_DADOS = 5;
    private static final long TIMEOUT_TRAVA_MS = 15000;

    private final FonteDados fonteDados;
    private final EstadoControle estado;
    private final Travas travas;
    private volatile long esperaEntreTentativasMs = 1000;

    public ControleServiceImpl(FonteDados fonteDados, EstadoControle estado, Travas travas) {
        this.fonteDados = fonteDados;
        this.estado = estado;
        this.travas = travas;
    }

    public void setEsperaEntreTentativasMs(long ms) {
        this.esperaEntreTentativasMs = ms;
    }

    @Override
    public RespostaOperacao processarAberturaConta(String nome, String senhaHash) throws RemoteException {
        if (emBranco(nome) || emBranco(senhaHash)) {
            return falha("Erro: Nome e senha são obrigatórios.");
        }
        String nomeLimpo = nome.trim();
        String travaNome = PREFIXO_TRAVA_NOME + nomeLimpo.toLowerCase(Locale.ROOT);
        boolean travado = false;
        try {
            // A trava por nome impede dois cadastros simultâneos do mesmo cliente.
            travado = travas.lock(travaNome, TIMEOUT_TRAVA_MS);
            if (!travado) {
                return falha("Erro: Sistema ocupado. Tente novamente.");
            }
            if (nomeJaCadastrado(nomeLimpo)) {
                return falha("Erro: Nome de cliente já cadastrado no sistema.");
            }
            String uid = novoUid();
            Conta conta = new Conta(uid, nomeLimpo, senhaHash, SALDO_INICIAL);
            boolean gravada = comDados(true, dados -> dados.persistirConta(conta));
            if (!gravada) {
                return falha("Erro: Não foi possível gravar a conta.");
            }
            return sucesso("Conta criada com sucesso. UID: " + uid, uid);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return falha("Erro: Operação interrompida.");
        } catch (RemoteException | RuntimeException e) {
            return falha("Erro: Serviço indisponível no momento. Tente novamente.");
        } finally {
            if (travado) {
                travas.unlock(travaNome);
            }
        }
    }

    @Override
    public RespostaOperacao autenticar(String uid, String senhaHash) throws RemoteException {
        if (emBranco(uid) || emBranco(senhaHash)) {
            return falha("UID ou senha incorretos");
        }
        try {
            Conta conta = comDados(true, dados -> dados.buscarContaPorUid(uid));
            if (conta == null || !senhaHash.equals(conta.getSenhaHash())) {
                return falha("UID ou senha incorretos");
            }
            // Uma sessão anterior do mesmo UID é substituída pela nova.
            SessionInfo sessao = estado.abrirSessao(uid);
            return sucesso("Login realizado com sucesso.", sessao.getToken());
        } catch (RemoteException | RuntimeException e) {
            return falha("Erro: Serviço indisponível no momento. Tente novamente.");
        }
    }

    @Override
    public RespostaOperacao encerrarSessao(String uid) throws RemoteException {
        try {
            if (uid == null || !estado.encerrarSessao(uid)) {
                return falha("Erro: Não há sessão ativa para este UID.");
            }
            return sucesso("Sessão encerrada.", null);
        } catch (RuntimeException e) {
            return falha("Erro: Serviço indisponível no momento. Tente novamente.");
        }
    }

    @Override
    public boolean validarSessaoAtiva(String uid) throws RemoteException {
        return uid != null && estado.sessao(uid) != null;
    }

    @Override
    public RespostaOperacao processarTransferencia(String uidOrigem, String uidDestino, double valor)
            throws RemoteException {
        if (emBranco(uidOrigem) || emBranco(uidDestino)) {
            return falha("Erro: Contas de origem e destino são obrigatórias.");
        }
        if (uidOrigem.equals(uidDestino)) {
            return falha("Erro: Conta de origem e destino não podem ser a mesma.");
        }
        double quantia = Math.round(valor * 100.0) / 100.0;
        if (Double.isNaN(valor) || Double.isInfinite(valor) || quantia <= 0) {
            return falha("Erro: Valor de transferência inválido.");
        }
        if (!validarSessaoAtiva(uidOrigem)) {
            return falha("Erro: É necessário estar autenticado para transferir.");
        }

        // Ordem canônica: todas as transferências travam primeiro o menor UID.
        boolean origemMenor = uidOrigem.compareTo(uidDestino) < 0;
        String primeiroLock = PREFIXO_TRAVA_CONTA + (origemMenor ? uidOrigem : uidDestino);
        String segundoLock = PREFIXO_TRAVA_CONTA + (origemMenor ? uidDestino : uidOrigem);
        boolean primeiroTravado = false;
        boolean segundoTravado = false;
        try {
            primeiroTravado = travas.lock(primeiroLock, TIMEOUT_TRAVA_MS);
            segundoTravado = primeiroTravado && travas.lock(segundoLock, TIMEOUT_TRAVA_MS);
            if (!segundoTravado) {
                return falha("Erro: Contas ocupadas por outra operação. Tente novamente.");
            }
            Conta origem = comDados(true, dados -> dados.buscarContaPorUid(uidOrigem));
            Conta destino = comDados(true, dados -> dados.buscarContaPorUid(uidDestino));
            if (origem == null) {
                return falha("Erro: Conta de origem não encontrada.");
            }
            if (destino == null) {
                return falha("Erro: Conta de destino não encontrada.");
            }
            if (origem.getSaldo() < quantia) {
                return falha("Saldo insuficiente para a operação");
            }
            // Escrita não idempotente: só é repetida se a chamada não chegou aos Dados.
            boolean executada = comDados(false,
                    dados -> dados.executarTransferenciaAtomica(uidOrigem, uidDestino, quantia));
            if (!executada) {
                return falha("Erro: Transferência recusada pela camada de Dados.");
            }
            return sucesso("Transferência realizada com sucesso.", null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return falha("Erro: Operação interrompida.");
        } catch (RemoteException | RuntimeException e) {
            return falha("Erro: Falha ao executar a transferência. Consulte o extrato antes de repetir.");
        } finally {
            if (segundoTravado) {
                travas.unlock(segundoLock);
            }
            if (primeiroTravado) {
                travas.unlock(primeiroLock);
            }
        }
    }

    private boolean nomeJaCadastrado(String nome) throws RemoteException {
        // A busca dos Dados é por trecho; aqui só interessa o nome exato.
        List<Conta> candidatas = comDados(true, dados -> dados.buscarContaPorNome(nome));
        if (candidatas == null) {
            return false;
        }
        for (Conta conta : candidatas) {
            if (conta.getNomeCliente() != null && conta.getNomeCliente().trim().equalsIgnoreCase(nome)) {
                return true;
            }
        }
        return false;
    }

    private String novoUid() throws RemoteException {
        // A conferência nos Dados cobre o reinício total do Controle, quando o contador recomeça.
        while (true) {
            String uid = String.valueOf(BASE_UID + estado.reservarNumeroUid());
            if (comDados(true, dados -> dados.buscarContaPorUid(uid)) == null) {
                return uid;
            }
        }
    }

    @FunctionalInterface
    private interface OperacaoDados<T> {
        T executar(IDadosService dados) throws RemoteException;
    }

    /** Executa a operação nos Dados, refazendo o lookup quando o coordenador muda. */
    private <T> T comDados(boolean idempotente, OperacaoDados<T> operacao) throws RemoteException {
        RemoteException ultima = null;
        for (int tentativa = 1; tentativa <= TENTATIVAS_DADOS; tentativa++) {
            IDadosService dados;
            try {
                dados = fonteDados.obter();
            } catch (RemoteException e) {
                ultima = e;
                pausar();
                continue;
            }
            try {
                return operacao.executar(dados);
            } catch (RemoteException e) {
                ultima = e;
                fonteDados.invalidar();
                if (!idempotente && !chamadaNaoEntregue(e)) {
                    break;
                }
                pausar();
            }
        }
        throw ultima;
    }

    private static boolean chamadaNaoEntregue(RemoteException e) {
        return e instanceof ConnectException || e instanceof ConnectIOException
                || e instanceof NoSuchObjectException || e instanceof UnknownHostException;
    }

    private void pausar() {
        try {
            Thread.sleep(esperaEntreTentativasMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private RespostaOperacao sucesso(String mensagem, Object dados) {
        return new RespostaOperacao(true, mensagem, dados, montanteTotal());
    }

    private RespostaOperacao falha(String mensagem) {
        return new RespostaOperacao(false, mensagem, null, montanteTotal());
    }

    private double montanteTotal() {
        try {
            return fonteDados.obter().calcularMontanteTotal();
        } catch (RemoteException | RuntimeException e) {
            fonteDados.invalidar();
            return MONTANTE_INDISPONIVEL;
        }
    }

    private static boolean emBranco(String texto) {
        return texto == null || texto.trim().isEmpty();
    }
}
