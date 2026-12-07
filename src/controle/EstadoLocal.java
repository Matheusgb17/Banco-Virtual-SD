package controle;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Estado de um único nó, sem replicação. */
public class EstadoLocal implements EstadoControle {

    private final Map<String, SessionInfo> sessoes = new ConcurrentHashMap<>();
    private final AtomicLong contadorUid = new AtomicLong();

    @Override
    public SessionInfo abrirSessao(String uid) {
        SessionInfo sessao = new SessionInfo(uid, UUID.randomUUID().toString(), System.currentTimeMillis());
        sessoes.put(uid, sessao);
        return sessao;
    }

    @Override
    public boolean encerrarSessao(String uid) {
        return sessoes.remove(uid) != null;
    }

    @Override
    public SessionInfo sessao(String uid) {
        return sessoes.get(uid);
    }

    @Override
    public long reservarNumeroUid() {
        return contadorUid.incrementAndGet();
    }
}
