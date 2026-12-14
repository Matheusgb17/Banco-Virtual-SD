package borda;

import java.rmi.ConnectException;
import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;

/**
 * Stub de um serviço remoto (Controle ou Dados) em cache.
 * Em falha: invalidar() → próximo obter() faz lookup novo → pega o stub do novo coordenador.
 * Generics <S extends Remote>: a mesma classe serve para qualquer interface RMI.
 */
final class ReferenciaRemota<S extends Remote> {

    private final String host;      // máquina do RMI Registry
    private final int porta;        // porta do Registry (padrão 1099)
    private final String nome;      // "Controle" ou "Dados"
    private final Class<S> tipo;    // para converter o resultado do lookup com segurança

    // volatile: várias threads do RMI usam o Gateway; todas precisam ver o stub invalidado.
    private volatile S stub;

    ReferenciaRemota(String host, int porta, String nome, Class<S> tipo) {
        this.host = host;
        this.porta = porta;
        this.nome = nome;
        this.tipo = tipo;
    }

    String nome() {
        return nome;
    }

    /**
     * Usa o stub em cache ou faz lookup no Registry.
     * Sem synchronized: se duas threads fizerem lookup ao mesmo tempo, ambas recebem o mesmo
     * stub do Registry; o pior caso é um lookup a mais, nunca um stub errado.
     */
    S obter() throws RemoteException {
        S atual = stub;
        if (atual == null) {
            try {
                atual = tipo.cast(LocateRegistry.getRegistry(host, porta).lookup(nome));
            } catch (NotBoundException e) {
                // Ninguém publicou ainda (eleição em andamento). ConnectException = "não executou, pode repetir".
                throw new ConnectException("Serviço \"" + nome + "\" ainda não registrado.");
            }
            stub = atual;
        }
        return atual;
    }

    /** Descarta o stub após falha: o nó pode ter caído ou deixado de ser coordenador. */
    void invalidar() {
        stub = null;
    }
}
