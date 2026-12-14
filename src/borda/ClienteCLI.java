package borda;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.rmi.Naming;
import java.rmi.RemoteException;
import java.rmi.registry.Registry;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import common.Conta;
import common.IBancoGateway;
import common.RespostaOperacao;
import common.Transacao;

/**
 * Cliente CLI (UC01). Só conhece o Gateway: transparência de localização.
 * Lookup via Naming.lookup("//host:porta/Banco"); cada opção = uma chamada RPC síncrona.
 * Reconexão: 5 tentativas a cada 3 s (UC01-FE01). Rodapé de auditoria atualizado a cada
 * resposta e por uma thread a cada 5 s; divergência aparece em vermelho (UC06).
 * Estado local: só UID logado e último montante; a sessão real fica no Controle.
 */
public class ClienteCLI {

    private static final int TENTATIVAS_RECONEXAO = 5;   // UC01-FE01
    private static final long ESPERA_RECONEXAO_MS = 3000; // UC01-FE01
    private static final String LINHA = "------------------------------------------------------------";

    private static final long INTERVALO_AUDITORIA_S = 5;  // UC06-a: thread em segundo plano

    private final String url;            // //host:porta/Banco
    private final BufferedReader entrada;
    // volatile: lidos também pela thread de auditoria.
    private volatile IBancoGateway gateway;   // stub; trocado a cada reconexão
    private volatile String uidLogado;        // null = deslogado
    private volatile Double ultimoMontante;   // null = ainda sem resposta
    private volatile String alertaAuditoria;  // null = sem divergência (UC06-FE01)

    public ClienteCLI(String host, int porta) {
        this.url = "//" + host + ":" + porta + "/" + IBancoGateway.NOME_RMI;
        // Um único leitor para todo o programa: criar vários sobre System.in perde texto no buffer.
        this.entrada = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    }

    /** Uso: ClienteCLI [hostRegistro] [portaRegistro] — padrão localhost 1099. */
    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "localhost";
        int porta = args.length > 1 ? Integer.parseInt(args[1]) : Registry.REGISTRY_PORT;
        new ClienteCLI(host, porta).executar();
    }

    public void executar() throws IOException {
        System.out.println("=== Banco Virtual SD ===");
        System.out.println("Conectando ao Gateway em " + url + " ...");
        if (!conectar() && !reconectar()) { // primeira falha já usa o laço do FE01
            System.out.println("Não foi possível conectar ao Gateway. Encerrando.");
            return;
        }
        System.out.println("Conectado ao Gateway.");
        iniciarAuditoriaEmSegundoPlano();

        // Deslogado → menu inicial; logado → menu da conta.
        boolean continuar = true;
        while (continuar) {
            continuar = uidLogado == null ? menuInicial() : menuConta();
        }
        System.out.println("Até logo!");
    }

    // ---------------------------------------------------------------- menus (UC01 c/d)

    private boolean menuInicial() throws IOException {
        System.out.println();
        System.out.println(LINHA);
        System.out.println(" 1) Criar conta");
        System.out.println(" 2) Login");
        System.out.println(" 0) Sair");
        String opcao = ler("Opção: ");
        if (opcao == null) { // fim da entrada
            return false;
        }
        switch (opcao.trim()) {
            case "1":
                criarConta();
                return true;
            case "2":
                login();
                return true;
            case "0":
                return false;
            default:
                System.out.println("Opção inválida.");
                return true;
        }
    }

    private boolean menuConta() throws IOException {
        System.out.println();
        System.out.println(LINHA);
        System.out.println(" Conta " + uidLogado);
        System.out.println(" 1) Consultar saldo");
        System.out.println(" 2) Consultar extrato");
        System.out.println(" 3) Pesquisar cliente por nome");
        System.out.println(" 4) Transferir");
        System.out.println(" 5) Atualizar auditoria");
        System.out.println(" 0) Logout");
        rodape();
        String opcao = ler("Opção: ");
        if (opcao == null) {
            logout();
            return false;
        }
        switch (opcao.trim()) {
            case "1":
                consultarSaldo();
                break;
            case "2":
                consultarExtrato();
                break;
            case "3":
                pesquisarCliente();
                break;
            case "4":
                transferir();
                break;
            case "5": // auditoria imediata, sem esperar a thread
                RespostaOperacao r = chamar(g -> g.obterMontanteTotal(), true);
                exibir(r);
                if (r != null && (r.isSucesso() || ehDivergencia(r))) {
                    alertaAuditoria = ehDivergencia(r) ? r.getMensagem() : null;
                }
                break;
            case "0":
                logout();
                break;
            default:
                System.out.println("Opção inválida.");
        }
        return true;
    }

    // ---------------------------------------------------------------- operações

    private void criarConta() throws IOException {
        String nome = ler("Nome completo: ");
        String senha = lerSenha("Senha: ");
        if (nome == null || senha == null) {
            return;
        }
        // Não repete após reconexão: a conta pode já ter sido criada.
        RespostaOperacao r = chamar(g -> g.criarConta(nome, senha), false);
        exibir(r);
        if (r != null && r.isSucesso() && r.getDados() != null) {
            System.out.println("Guarde seu UID para fazer login: " + r.getDados()); // dados = UID gerado
        }
    }

    private void login() throws IOException {
        String uid = ler("UID: ");
        String senha = lerSenha("Senha: ");
        if (uid == null || senha == null) {
            return;
        }
        RespostaOperacao r = chamar(g -> g.login(uid.trim(), senha), true); // hash é feito no Gateway
        exibir(r);
        if (r != null && r.isSucesso()) {
            uidLogado = uid.trim();
        }
    }

    private void logout() {
        RespostaOperacao r = chamar(g -> g.logout(uidLogado), true);
        exibir(r);
        uidLogado = null;
    }

    private void consultarSaldo() {
        RespostaOperacao r = chamar(g -> g.consultarSaldo(uidLogado), true);
        if (r != null && r.isSucesso() && r.getDados() instanceof Number) { // dados vem como Object
            System.out.println("Saldo atual: " + moeda(((Number) r.getDados()).doubleValue()));
            atualizarMontante(r);
        } else {
            exibir(r);
        }
    }

    private void consultarExtrato() {
        RespostaOperacao r = chamar(g -> g.consultarExtrato(uidLogado), true);
        if (r == null || !r.isSucesso() || !(r.getDados() instanceof List)) {
            exibir(r);
            return;
        }
        List<?> extrato = (List<?>) r.getDados(); // List<?> = tipo desconhecido; itens são Transacao
        SimpleDateFormat formato = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss");
        System.out.println("Extrato da conta " + uidLogado + ":");
        if (extrato.isEmpty()) {
            System.out.println("  (sem movimentações)");
        }
        for (Object item : extrato) {
            Transacao t = (Transacao) item;
            System.out.println("  " + formato.format(new Date(t.getTimestamp())) + "  " + descrever(t));
        }
        atualizarMontante(r);
    }

    private void pesquisarCliente() throws IOException {
        String nome = ler("Nome (ou parte dele): ");
        if (nome == null) {
            return;
        }
        RespostaOperacao r = chamar(g -> g.pesquisarCliente(nome), true);
        exibir(r);
        if (r != null && r.isSucesso() && r.getDados() instanceof List) {
            for (Object item : (List<?>) r.getDados()) {
                Conta c = (Conta) item; // só UID e nome
                System.out.println("  UID " + c.getUid() + "  " + c.getNomeCliente());
            }
        }
    }

    private void transferir() throws IOException {
        String destino = ler("UID de destino: ");
        String textoValor = ler("Valor: ");
        if (destino == null || textoValor == null) {
            return;
        }
        double valor;
        try {
            valor = lerValor(textoValor);
        } catch (NumberFormatException e) {
            System.out.println("Valor inválido.");
            return;
        }
        String confirmacao = ler("Confirmar transferência de " + moeda(valor) + " para " + destino.trim() + "? (s/n): ");
        if (confirmacao == null || !confirmacao.trim().equalsIgnoreCase("s")) {
            System.out.println("Transferência cancelada.");
            return;
        }
        // Não repete após reconexão: o Gateway geraria um novo UUID e poderia transferir 2×.
        // As repetições seguras (mesmo UUID) já acontecem dentro do Gateway.
        exibir(chamar(g -> g.requisitarTransferencia(uidLogado, destino.trim(), valor), false));
    }

    // ---------------------------------------------------------------- RPC e reconexão

    @FunctionalInterface
    private interface Chamada {
        RespostaOperacao executar(IBancoGateway gateway) throws RemoteException;
    }

    /**
     * RemoteException aqui = o próprio Gateway caiu (ele não repassa falhas do Controle/Dados).
     * Reconecta e repete só se a operação for segura (leitura, login, logout).
     */
    private RespostaOperacao chamar(Chamada chamada, boolean repetivel) {
        try {
            return chamada.executar(gateway);
        } catch (RemoteException e) {
            if (!reconectar()) {
                System.out.println("Não foi possível restabelecer a conexão com o Gateway. Tente novamente mais tarde.");
                return null;
            }
            if (!repetivel) {
                System.out.println("Conexão restabelecida, mas a operação pode ou não ter sido concluída. "
                        + "Confira (saldo/extrato) antes de repetir.");
                return null;
            }
            try {
                return chamada.executar(gateway);
            } catch (RemoteException e2) {
                System.out.println("Falha na comunicação com o Gateway. Tente novamente.");
                return null;
            }
        }
    }

    /**
     * Lookup + chamada de teste. Necessário porque, após a queda, o Registry ainda guarda
     * o stub do Gateway morto até o novo fazer rebind (problema visto nos testes).
     */
    private boolean conectar() {
        try {
            IBancoGateway candidato = (IBancoGateway) Naming.lookup(url);
            atualizarMontante(candidato.obterMontanteTotal());
            gateway = candidato;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** UC01-FE01 (mensagem do documento) e UC06-d (stub reobtido após reinício do Gateway). */
    private boolean reconectar() {
        for (int tentativa = 1; tentativa <= TENTATIVAS_RECONEXAO; tentativa++) {
            System.out.println("Conexão perdida com o Gateway. Tentando reconectar em 3s... (tentativa "
                    + tentativa + "/" + TENTATIVAS_RECONEXAO + ")");
            try {
                Thread.sleep(ESPERA_RECONEXAO_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            if (conectar()) {
                System.out.println("Reconectado ao Gateway.");
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- exibição e auditoria (UC06)

    private void exibir(RespostaOperacao r) {
        if (r == null) {
            return;
        }
        if (ehDivergencia(r)) {
            System.out.println(GatewayServiceImpl.VERMELHO + r.getMensagem() + GatewayServiceImpl.NORMAL);
        } else if (r.getMensagem() != null) {
            System.out.println((r.isSucesso() ? "[OK] " : "[FALHA] ") + r.getMensagem());
        }
        atualizarMontante(r);
        if (!r.isSucesso() && GatewayServiceImpl.MSG_SESSAO_INVALIDA.equals(r.getMensagem())) {
            uidLogado = null; // sessão perdida no servidor: volta ao menu inicial
        }
    }

    /** UC06-b: toda resposta traz montanteTotalBanco; o rodapé atualiza sem chamada extra. */
    private void atualizarMontante(RespostaOperacao r) {
        if (r != null) {
            ultimoMontante = r.getMontanteTotalBanco();
        }
    }

    /**
     * UC06-a/FE01: thread daemon que consulta o montante a cada 5 s, sem bloquear o menu.
     * Só o obterMontanteTotal faz a conferência de divergência no Gateway.
     * Não reconecta: se o Gateway cair, quem reconecta é a próxima opção do menu.
     */
    private void iniciarAuditoriaEmSegundoPlano() {
        ScheduledExecutorService auditor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "auditoria");
            t.setDaemon(true); // não impede o programa de encerrar
            return t;
        });
        auditor.scheduleWithFixedDelay(this::auditar, INTERVALO_AUDITORIA_S, INTERVALO_AUDITORIA_S, TimeUnit.SECONDS);
    }

    private void auditar() {
        try {
            // Roda em paralelo com o menu: lê o stub atual (volatile) e só grava campos volatile,
            // então não precisa de synchronized.
            RespostaOperacao r = gateway.obterMontanteTotal();
            atualizarMontante(r);
            String anterior = alertaAuditoria;
            if (ehDivergencia(r)) {
                alertaAuditoria = r.getMensagem();
                if (!r.getMensagem().equals(anterior)) { // avisa na hora, uma vez por alerta
                    // Linha em branco: o usuário pode estar no meio do "Opção: ", e o alerta
                    // sairia colado no prompt. O rodapé repete o alerta no próximo menu.
                    System.out.println();
                    System.out.println(GatewayServiceImpl.VERMELHO + "[AUDITORIA] ALERTA: " + r.getMensagem()
                            + GatewayServiceImpl.NORMAL);
                }
            } else if (r.isSucesso()) {
                alertaAuditoria = null;
            }
        } catch (Exception e) {
            // Gateway fora: ignora; o rodapé fica com o último valor conhecido.
        }
    }

    private static boolean ehDivergencia(RespostaOperacao r) {
        return r != null && r.getMensagem() != null
                && r.getMensagem().startsWith(GatewayServiceImpl.PREFIXO_DIVERGENCIA);
    }

    /** UC06-c: formato exigido. Deve ser nº de contas × $1.000; -1 = Dados fora do ar. */
    private void rodape() {
        System.out.println(LINHA);
        String valor;
        if (ultimoMontante == null) {
            valor = "(aguardando primeira resposta)";
        } else if (ultimoMontante < 0) {
            valor = "indisponível";
        } else {
            valor = moeda(ultimoMontante);
        }
        System.out.println("[AUDITORIA] Montante Total Circulante no Banco: " + valor);
        String alerta = alertaAuditoria;
        if (alerta != null) { // UC06-FE01: alerta em vermelho
            System.out.println(GatewayServiceImpl.VERMELHO + "[AUDITORIA] ALERTA: " + alerta + GatewayServiceImpl.NORMAL);
        }
        System.out.println(LINHA);
    }

    private String descrever(Transacao t) {
        switch (String.valueOf(t.getTipo())) {
            case Transacao.ABERTURA:
                return "+" + moeda(t.getValor()) + "  Abertura de conta";
            case Transacao.TRANSFERENCIA_ENVIADA:
                return "-" + moeda(t.getValor()) + "  Transferência enviada para " + t.getUidDestino();
            case Transacao.TRANSFERENCIA_RECEBIDA:
                return "+" + moeda(t.getValor()) + "  Transferência recebida de " + t.getUidOrigem();
            default:
                return moeda(t.getValor()) + "  " + t.getTipo();
        }
    }

    /** $1000.00, como no exemplo do UC06. Locale.US fixa o ponto decimal (pt-BR usaria vírgula). */
    private static String moeda(double valor) {
        return String.format(Locale.US, "$%.2f", valor);
    }

    /**
     * Aceita "1500", "1500.50", "1500,50" e "1.500,50".
     * Regra: se tem vírgula, ela é o decimal (padrão brasileiro) e os pontos são milhar, então
     * os pontos somem e a vírgula vira ponto. Sem vírgula, o ponto já é o decimal.
     */
    static double lerValor(String texto) {
        String limpo = texto.trim().replace("$", "").replace(" ", "");
        if (limpo.contains(",")) {
            limpo = limpo.replace(".", "").replace(',', '.');
        }
        return Double.parseDouble(limpo);
    }

    // ---------------------------------------------------------------- entrada

    private String ler(String rotulo) throws IOException {
        System.out.print(rotulo);
        System.out.flush();
        return entrada.readLine();
    }

    /** Esconde a senha em console real; no IntelliJ (console null) lê normal. */
    private String lerSenha(String rotulo) throws IOException {
        Console console = System.console();
        if (console != null) {
            char[] senha = console.readPassword(rotulo);
            return senha == null ? null : new String(senha);
        }
        return ler(rotulo);
    }
}
