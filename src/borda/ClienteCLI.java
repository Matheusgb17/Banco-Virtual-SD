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

import common.Conta;
import common.IBancoGateway;
import common.RespostaOperacao;
import common.Transacao;

/** Interface de linha de comando do cliente do banco. Fala apenas com o Gateway ("Banco"). */
public class ClienteCLI {

    private static final int TENTATIVAS_RECONEXAO = 5;
    private static final long ESPERA_RECONEXAO_MS = 3000;
    private static final String LINHA = "------------------------------------------------------------";

    private final String url;
    private final BufferedReader entrada;
    private IBancoGateway gateway;
    private String uidLogado;
    private Double ultimoMontante;

    public ClienteCLI(String host, int porta) {
        this.url = "//" + host + ":" + porta + "/" + IBancoGateway.NOME_RMI;
        this.entrada = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    }

    /** Uso: ClienteCLI [hostRegistro] [portaRegistro] */
    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "localhost";
        int porta = args.length > 1 ? Integer.parseInt(args[1]) : Registry.REGISTRY_PORT;
        new ClienteCLI(host, porta).executar();
    }

    public void executar() throws IOException {
        System.out.println("=== Banco Virtual SD ===");
        System.out.println("Conectando ao Gateway em " + url + " ...");
        if (!conectar() && !reconectar()) {
            System.out.println("Não foi possível conectar ao Gateway. Encerrando.");
            return;
        }
        System.out.println("Conectado ao Gateway.");

        boolean continuar = true;
        while (continuar) {
            continuar = uidLogado == null ? menuInicial() : menuConta();
        }
        System.out.println("Até logo!");
    }

    // ---------------------------------------------------------------- menus

    private boolean menuInicial() throws IOException {
        System.out.println();
        System.out.println(LINHA);
        System.out.println(" 1) Criar conta");
        System.out.println(" 2) Login");
        System.out.println(" 0) Sair");
        String opcao = ler("Opção: ");
        if (opcao == null) {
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
            case "5":
                exibir(chamar(g -> g.obterMontanteTotal(), true));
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
        // Não repete automaticamente após reconexão: a conta pode já ter sido criada.
        RespostaOperacao r = chamar(g -> g.criarConta(nome, senha), false);
        exibir(r);
        if (r != null && r.isSucesso() && r.getDados() != null) {
            System.out.println("Guarde seu UID para fazer login: " + r.getDados());
        }
    }

    private void login() throws IOException {
        String uid = ler("UID: ");
        String senha = lerSenha("Senha: ");
        if (uid == null || senha == null) {
            return;
        }
        RespostaOperacao r = chamar(g -> g.login(uid.trim(), senha), true);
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
        if (r != null && r.isSucesso() && r.getDados() instanceof Number) {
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
        List<?> extrato = (List<?>) r.getDados();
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
                Conta c = (Conta) item;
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
        // Não repete após reconexão: o Gateway geraria um novo id e poderia transferir duas vezes.
        exibir(chamar(g -> g.requisitarTransferencia(uidLogado, destino.trim(), valor), false));
    }

    // ---------------------------------------------------------------- RPC e reconexão

    @FunctionalInterface
    private interface Chamada {
        RespostaOperacao executar(IBancoGateway gateway) throws RemoteException;
    }

    /**
     * Executa a chamada no Gateway. Se a conexão cair, tenta reconectar (FE01) e,
     * quando a operação é segura de repetir, refaz a chamada.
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
     * Faz o lookup e confirma que o stub responde: após uma queda, o registro pode
     * ainda guardar o stub do Gateway antigo até que o novo faça o rebind.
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

    // ---------------------------------------------------------------- exibição

    private void exibir(RespostaOperacao r) {
        if (r == null) {
            return;
        }
        if (r.getMensagem() != null) {
            System.out.println((r.isSucesso() ? "[OK] " : "[FALHA] ") + r.getMensagem());
        }
        atualizarMontante(r);
        if (!r.isSucesso() && GatewayServiceImpl.MSG_SESSAO_INVALIDA.equals(r.getMensagem())) {
            uidLogado = null;
        }
    }

    private void atualizarMontante(RespostaOperacao r) {
        if (r != null) {
            ultimoMontante = r.getMontanteTotalBanco();
        }
    }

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

    private static String moeda(double valor) {
        return String.format(Locale.US, "$%.2f", valor);
    }

    /** Aceita "1500", "1500.50", "1500,50" e "1.500,50". */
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

    private String lerSenha(String rotulo) throws IOException {
        Console console = System.console();
        if (console != null) {
            char[] senha = console.readPassword(rotulo);
            return senha == null ? null : new String(senha);
        }
        return ler(rotulo);
    }
}
