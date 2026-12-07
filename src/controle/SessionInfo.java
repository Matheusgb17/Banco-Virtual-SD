package controle;

import java.io.Serializable;

/** Sessão de um cliente online, replicada entre os nós de Controle. */
public class SessionInfo implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String uid;
    private final String token;
    private final long inicio;

    public SessionInfo(String uid, String token, long inicio) {
        this.uid = uid;
        this.token = token;
        this.inicio = inicio;
    }

    public String getUid() { return uid; }
    public String getToken() { return token; }
    public long getInicio() { return inicio; }

    @Override
    public String toString() {
        return "SessionInfo{uid=" + uid + ", inicio=" + inicio + "}";
    }
}
