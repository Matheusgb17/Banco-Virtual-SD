package borda;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.Arrays;

/**
 * Auxiliar do build_and_run.sh (UC12-FE01). Sai com código 0 se o RMI Registry responde
 * (e, se nomes forem dados, se todos estão publicados); senão sai com 1.
 * Uso: VerificarRegistro host porta [nome...]
 */
public final class VerificarRegistro {

    private VerificarRegistro() {
    }

    public static void main(String[] args) {
        String host = args.length > 0 ? args[0] : "localhost";
        int porta = args.length > 1 ? Integer.parseInt(args[1]) : Registry.REGISTRY_PORT;
        try {
            Registry registro = LocateRegistry.getRegistry(host, porta);
            String[] publicados = registro.list();
            for (int i = 2; i < args.length; i++) {
                if (!Arrays.asList(publicados).contains(args[i])) {
                    System.exit(1);
                }
            }
            System.exit(0);
        } catch (Exception e) {
            System.exit(1);
        }
    }
}
