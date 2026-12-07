package common.rmi;

import java.net.DatagramSocket;
import java.net.InetAddress;

public final class EnderecoLocal {

    private EnderecoLocal() {
    }

    /** Endereço desta máquina na interface de rede que alcança o host informado. */
    public static InetAddress para(String host) throws Exception {
        try (DatagramSocket sonda = new DatagramSocket()) {
            sonda.connect(InetAddress.getByName(host), 9);
            return sonda.getLocalAddress();
        }
    }

    /**
     * Faz os stubs RMI anunciarem um endereço alcançável pelas outras máquinas.
     * Deve ser chamado antes de exportar qualquer objeto remoto.
     */
    public static void anunciarNoRmi(String hostRegistro) {
        if (System.getProperty("java.rmi.server.hostname") != null) {
            return;
        }
        try {
            InetAddress local = para(hostRegistro);
            if (!local.isAnyLocalAddress()) {
                System.setProperty("java.rmi.server.hostname", local.getHostAddress());
            }
        } catch (Exception e) {
            // Mantém o padrão do RMI.
        }
    }
}
