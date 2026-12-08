package dados;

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

            Thread.currentThread().join();
        } catch (Exception e) {
            System.err.println("[" + nomeNo + "] Processo abortado devido a falha na inicialização.");
            System.exit(1);
        }
    }
}