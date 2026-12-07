package controle;

/** Estado compartilhado do Controle: sessões ativas e contador de UIDs. */
public interface EstadoControle {

    /** Abre a sessão do cliente, substituindo a anterior se houver. */
    SessionInfo abrirSessao(String uid);

    /** Retorna false se não havia sessão ativa. */
    boolean encerrarSessao(String uid);

    /** Sessão ativa do cliente ou null. */
    SessionInfo sessao(String uid);

    /** Reserva o próximo número sequencial de UID, nunca repetido. */
    long reservarNumeroUid();
}
