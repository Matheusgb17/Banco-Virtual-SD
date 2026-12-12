package borda;

import java.rmi.ConnectException;
import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;

/** Stub de um serviço do RMI Registry, guardado até a próxima falha de comunicação. */
final class ReferenciaRemota<S extends Remote> {

    private final String host;
    private final int porta;
    private final String nome;
    private final Class<S> tipo;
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

    S obter() throws RemoteException {
        S atual = stub;
        if (atual == null) {
            try {
                atual = tipo.cast(LocateRegistry.getRegistry(host, porta).lookup(nome));
            } catch (NotBoundException e) {
                throw new ConnectException("Serviço \"" + nome + "\" ainda não registrado.");
            }
            stub = atual;
        }
        return atual;
    }

    /** Descarta o stub para que o próximo uso refaça o lookup. */
    void invalidar() {
        stub = null;
    }
}
