package controle;

/** Travas nomeadas usadas para isolar operações sobre contas. */
public interface Travas {

    /** Retorna false se a trava não foi obtida dentro do tempo limite. */
    boolean lock(String chave, long timeoutMs) throws InterruptedException;

    void unlock(String chave);
}
