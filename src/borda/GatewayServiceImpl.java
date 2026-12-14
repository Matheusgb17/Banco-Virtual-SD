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
 * Gateway (serviço "Banco"): único ponto de entrada do cliente.
 *
 *   Cliente ─RMI─► Gateway ─RMI─► Controle (escritas e sessão)
 *                         └─RMI─► Dados    (consultas, após validar sessão no Controle — UC05)
 *
 * Tolerância a falhas: RemoteException → descarta stub → novo lookup → repete (UC06/UC13).
 * Nunca lança RemoteException ao cliente: falha do Controle/Dados vira resposta de erro;
 * assim o cliente só reconecta quando o problema é o próprio Gateway.
 * Sem estado por cliente: várias threads do RMI atendem em paralelo sem synchronized.
 */
public class GatewayServiceImpl implements IBancoGateway {

    static final double MONTANTE_INDISPONIVEL = -1.0; // convenção entre camadas: Dados fora do ar
    static final String MSG_SESSAO_INVALIDA = "Erro: Sessão inválida ou expirada. Faça login novamente.";

    // 8 × 1 s ≈ tempo do JGroups detectar a queda (FD_ALL3 = 6 s) e o novo coordenador fazer rebind.
    private static final int TENTATIVAS = 8;
    private static final int TENTATIVAS_TRANSFERENCIA = 3;
    private static final String MSG_TRANSFERENCIA_INCERTA = "Não foi possível confirmar a transferência";

    // Auditoria (UC06-FE01).
    static final String PREFIXO_DIVERGENCIA = "[DIVERGÊNCIA]";
    static final String VERMELHO = "\u001B[31m"; // código ANSI de cor no terminal
    static final String NORMAL = "\u001B[0m";
    private static final double DEPOSITO_INICIAL = 1000.0;
    private static final long PRIMEIRO_UID = 1001;      // Controle gera 1000 + contador
    private static final int LACUNAS_TOLERADAS = 10;
    private static final int CONFERENCIAS_AUDITORIA = 3;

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

    /** UC02: Controle gera UID, bloqueia nome duplicado e cria a conta com $1.000. */
    @Override
    public RespostaOperacao criarConta(String nome, String senha) {
        log("criarConta nome=" + nome);
        if (emBranco(nome) || emBranco(senha)) {
            return falha("Erro: Nome e senha são obrigatórios.");
        }
        // Hash no Gateway (README); Controle/Dados só guardam o hash.
        // Cliente→Gateway vai em texto: RMI não criptografa (precisaria de SSL/TLS).
        String senhaHash = Hash.sha256(senha);
        // Não idempotente: só repete se com certeza não executou.
        return viaControle(false, c -> c.processarAberturaConta(nome, senhaHash));
    }

    /** UC03: Controle confere o hash e registra a sessão (replicada no cluster). */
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

    /** UC05: valida sessão no Controle, lê nos Dados. */
    @Override
    public RespostaOperacao consultarSaldo(String uid) {
        log("consultarSaldo uid=" + uid);
        RespostaOperacao semSessao = exigirSessao(uid);
        if (semSessao != null) {
            return semSessao;
        }
        try {
            double saldo = comServico(dados, true, d -> d.obterSaldo(uid)); // leitura: pode repetir
            return sucesso("Saldo consultado.", saldo);
        } catch (RemoteException e) {
            return falha("Erro: Camada de Dados indisponível no momento. Tente novamente.");
        }
    }

    /** UC05: extrato na ordem em que as transações foram aplicadas. */
    @Override
    public RespostaOperacao consultarExtrato(String uid) {
        log("consultarExtrato uid=" + uid);
        RespostaOperacao semSessao = exigirSessao(uid);
        if (semSessao != null) {
            return semSessao;
        }
        try {
            List<Transacao> extrato = comServico(dados, true, d -> d.obterExtrato(uid));
            // ArrayList é Serializable: garante que a lista volta pelo RMI.
            return sucesso("Extrato consultado.", extrato == null ? new ArrayList<Transacao>() : new ArrayList<>(extrato));
        } catch (RemoteException e) {
            return falha("Erro: Camada de Dados indisponível no momento. Tente novamente.");
        }
    }

    /** UC05: busca por trecho do nome, para achar o UID de destino. */
    @Override
    public RespostaOperacao pesquisarCliente(String nome) {
        log("pesquisarCliente nome=" + nome);
        if (emBranco(nome)) {
            return falha("Erro: Informe um nome para a pesquisa.");
        }
        try {
            List<Conta> encontradas = comServico(dados, true, d -> d.buscarContaPorNome(nome.trim()));
            // Segurança: devolve só UID e nome (sem hash de senha nem saldo de terceiros).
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

    /**
     * UC07 com execução única: um UUID por pedido, o MESMO em todas as repetições.
     * O Controle reconhece o id repetido e não transfere de novo (idempotência).
     * Travas e saldo ficam no Controle.
     */
    @Override
    public RespostaOperacao requisitarTransferencia(String uidOrigem, String uidDestino, double valor) {
        log("requisitarTransferencia " + uidOrigem + " -> " + uidDestino + " valor=" + valor);
        // O UUID nasce aqui (e não no cliente) porque é o Gateway quem repete a chamada;
        // o cliente nunca repete uma transferência sozinho.
        String idRequisicao = UUID.randomUUID().toString();
        RespostaOperacao resposta = null;
        for (int tentativa = 1; tentativa <= TENTATIVAS_TRANSFERENCIA; tentativa++) {
            resposta = viaControle(true, c -> c.processarTransferencia(idRequisicao, uidOrigem, uidDestino, valor));
            String msg = resposta.getMensagem();
            // Para no sucesso ou em erro definitivo (saldo, conta...); só repete se o desfecho é incerto.
            if (resposta.isSucesso() || msg == null || !msg.contains(MSG_TRANSFERENCIA_INCERTA)) {
                return resposta;
            }
            log("transferência " + idRequisicao + " sem confirmação; repetindo (" + tentativa + ")");
            pausar();
        }
        return resposta;
    }

    /**
     * UC06: soma dos saldos; deve ser sempre nº de contas × $1.000 (transferência não cria nem some dinheiro).
     * UC06-FE01: se divergir, responde com PREFIXO_DIVERGENCIA (cliente mostra em vermelho) e loga aqui.
     */
    @Override
    public RespostaOperacao obterMontanteTotal() {
        double montante = montanteTotal();
        if (montante < 0) {
            return new RespostaOperacao(false, "Erro: Camada de Dados indisponível no momento.", null, montante);
        }
        // Uma transferência em andamento pode aparecer pela metade numa leitura:
        // só é divergência se persistir em todas as conferências.
        for (int conferencia = 1; conferencia <= CONFERENCIAS_AUDITORIA; conferencia++) {
            Integer contas = contarContas();
            if (contas == null) {
                break; // Dados oscilou: não dá para auditar agora
            }
            double esperado = contas * DEPOSITO_INICIAL;
            // double não é exato (0.1 + 0.2 != 0.3): compara com tolerância de meio centavo.
            if (Math.abs(montante - esperado) < 0.005) {
                return new RespostaOperacao(true, "Montante total consultado.", montante, montante);
            }
            if (conferencia == CONFERENCIAS_AUDITORIA) {
                String msg = PREFIXO_DIVERGENCIA + " Montante " + moeda(montante) + " difere do esperado "
                        + moeda(esperado) + " (" + contas + " contas x $1000.00).";
                log(VERMELHO + msg + NORMAL);
                return new RespostaOperacao(false, msg, esperado, montante);
            }
            pausar(300);
            montante = montanteTotal();
            if (montante < 0) {
                break;
            }
        }
        return new RespostaOperacao(true, "Montante total consultado.", montante, montante);
    }

    /**
     * Nº de contas para a auditoria. O IDadosService não tem contagem, então percorre os UIDs
     * sequenciais do Controle (1001, 1002...) e para após LACUNAS_TOLERADAS UIDs vazios seguidos
     * (lacuna = UID reservado cuja criação falhou). null = Dados indisponível.
     */
    private Integer contarContas() {
        int contas = 0;
        int vaziosSeguidos = 0;
        try {
            IDadosService d = dados.obter();
            for (long uid = PRIMEIRO_UID; vaziosSeguidos < LACUNAS_TOLERADAS; uid++) {
                if (d.buscarContaPorUid(String.valueOf(uid)) != null) {
                    contas++;
                    vaziosSeguidos = 0;
                } else {
                    vaziosSeguidos++;
                }
            }
            return contas;
        } catch (RemoteException | RuntimeException e) {
            dados.invalidar();
            return null;
        }
    }

    // ---------------------------------------------------------------- infraestrutura

    /** Operação passada como lambda. S = serviço, T = tipo do retorno. */
    @FunctionalInterface
    private interface Chamada<S, T> {
        T executar(S servico) throws RemoteException;
    }

    /** Chama o Controle; falha total vira resposta de erro. */
    private RespostaOperacao viaControle(boolean repetivel, Chamada<IControleService, RespostaOperacao> chamada) {
        try {
            RespostaOperacao resposta = comServico(controle, repetivel, chamada);
            return resposta != null ? resposta : falha("Erro: Resposta vazia do Controle.");
        } catch (RemoteException e) {
            return falha("Erro: Serviço de Controle indisponível no momento. Tente novamente.");
        }
    }

    /**
     * null = sessão ok; senão, a resposta de erro.
     * A sessão mora no Controle (replicada no cluster), não aqui: por isso o Gateway pode
     * cair e voltar sem deslogar ninguém, e qualquer Gateway atende qualquer cliente.
     */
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
     * Núcleo da tolerância a falhas: chama; se falhar, invalida o stub, espera 1 s,
     * faz lookup novo (pega o novo coordenador) e repete, até TENTATIVAS vezes.
     * repetivel = operação idempotente; se não for, só repete quando naoExecutada().
     */
    private <S extends Remote, T> T comServico(ReferenciaRemota<S> ref, boolean repetivel, Chamada<S, T> chamada)
            throws RemoteException {
        RemoteException ultima = null;
        for (int tentativa = 1; tentativa <= TENTATIVAS; tentativa++) {
            S servico;
            try {
                servico = ref.obter();
            } catch (RemoteException e) {
                ultima = e; // Registry fora ou serviço ainda não publicado
                log("lookup de \"" + ref.nome() + "\" falhou (" + tentativa + "/" + TENTATIVAS + "): " + e.getMessage());
                pausar();
                continue;
            }
            try {
                return chamada.executar(servico);
            } catch (RemoteException e) {
                ultima = e;
                ref.invalidar();
                // Log que mostra a migração para o novo coordenador (UC13).
                log("falha ao chamar \"" + ref.nome() + "\" (" + tentativa + "/" + TENTATIVAS + "): "
                        + causaRaiz(e) + "; refazendo lookup");
                if (!repetivel && !naoExecutada(e)) {
                    break; // pode ter executado: repetir é perigoso
                }
                pausar();
            }
        }
        throw ultima; // nunca null: o laço roda ao menos uma vez e toda saída sem return guarda a exceção
    }

    /**
     * Falhas em que a chamada com certeza NÃO executou:
     * Connect/ConnectIO/UnknownHost = nem conectou; NoSuchObject = objeto remoto não existe;
     * ServerException = nó do Controle que não é coordenador recusou antes de executar.
     * Timeout ou conexão cortada no meio não entram: pode ter executado.
     */
    private static boolean naoExecutada(RemoteException e) {
        return e instanceof ConnectException || e instanceof ConnectIOException
                || e instanceof NoSuchObjectException || e instanceof UnknownHostException
                || e instanceof ServerException;
    }

    /**
     * Montante para o rodapé; vai em toda resposta (UC06-b), então o cliente não precisa de
     * chamada extra. Só 2 tentativas e sem pausa: é informação de debug e não pode atrasar
     * a operação principal; se falhar, vai -1 e o rodapé mostra "indisponível".
     */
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
        pausar(esperaEntreTentativasMs);
    }

    private static void pausar(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // preserva o sinal de interrupção
        }
    }

    private static String moeda(double valor) {
        return String.format(java.util.Locale.US, "$%.2f", valor);
    }

    /** Causa mais interna da exceção, para o log. */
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
