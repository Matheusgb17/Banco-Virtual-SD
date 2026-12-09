package dados;

import common.Conta;
import java.util.List;
import java.util.Scanner;

public class DadosMain {

    public static void main(String[] args) {
        String nomeNo = args.length > 0 ? args[0] : "Dados-1";
        String caminhoXml = args.length > 1 ? args[1] : "jgroups-dados.xml";

        CanalDados canalDados = new CanalDados(caminhoXml, nomeNo);
        try {
            canalDados.iniciar();

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("[" + nomeNo + "] Encerrando canal...");
                canalDados.close();
            }));

            executarMenuTeste(nomeNo, canalDados);
        } catch (Exception e) {
            System.err.println("[" + nomeNo + "] Processo abortado devido a falha na inicialização.");
            System.exit(1);
        }
    }

    private static void executarMenuTeste(String nomeNo, CanalDados canalDados) {
        try (Scanner scanner = new Scanner(System.in)) {
            while (true) {
                System.out.println("\n--- [" + nomeNo + "] Teste CRUD Replicado ---");
                System.out.println("1 - Inserir Conta (Replicado)");
                System.out.println("2 - Listar Contas (Leitura Local)");
                System.out.println("3 - Atualizar Saldo (Replicado)");
                System.out.println("4 - Remover Conta (Replicado)");
                System.out.println("0 - Sair");
                System.out.print("Opção: ");

                if (!scanner.hasNextLine()) break;
                String opcao = scanner.nextLine().trim();

                try {
                    switch (opcao) {
                        case "1":
                            System.out.print("UID: ");
                            String uid = scanner.nextLine().trim();
                            System.out.print("Nome: ");
                            String nome = scanner.nextLine().trim();
                            canalDados.replicarInsercao(new Conta(uid, nome, "hash123", 1000.0));
                            break;
                        case "2":
                            List<Conta> contas = canalDados.getBancoMemoria().listarTodasContas();
                            System.out.println("[" + nomeNo + "] Contas em memória (" + contas.size() + "):");
                            for (Conta c : contas) {
                                System.out.println("  -> " + c);
                            }
                            break;
                        case "3":
                            System.out.print("UID da conta para atualizar saldo: ");
                            String uidAt = scanner.nextLine().trim();
                            Conta existente = canalDados.getBancoMemoria().buscarPorUid(uidAt);
                            if (existente == null) {
                                System.out.println("Conta não encontrada localmente.");
                            } else {
                                System.out.print("Novo saldo: ");
                                double novoSaldo = Double.parseDouble(scanner.nextLine().trim());
                                canalDados.replicarAtualizacao(
                                    new Conta(existente.getUid(), existente.getNomeCliente(), existente.getSenhaHash(), novoSaldo)
                                );
                            }
                            break;
                        case "4":
                            System.out.print("UID para remover: ");
                            String uidRem = scanner.nextLine().trim();
                            canalDados.replicarRemocao(uidRem);
                            break;
                        case "0":
                            canalDados.close();
                            System.exit(0);
                            break;
                        default:
                            System.out.println("Opção inválida.");
                    }
                } catch (Exception e) {
                    System.err.println("Erro na operação: " + e.getMessage());
                }
            }
        }
    }
}