package controle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Estado de um único nó, sem replicação. */
public class EstadoLocal implements EstadoControle {

    private final Map<String, SessionInfo> sessoes = new ConcurrentHashMap<>();
    private final AtomicLong contadorUid = new AtomicLong();
    private final Map<String, Requisicao> requisicoes = new ConcurrentHashMap<>();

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

    @Override
    public Requisicao requisicao(String id) {
        return requisicoes.get(id);
    }

    @Override
    public void registrarRequisicao(Requisicao requisicao) {
        requisicoes.put(requisicao.getId(), requisicao);
    }

    @Override
    public void removerRequisicao(String id) {
        requisicoes.remove(id);
    }

    @Override
    public List<Requisicao> pendentesDaOrigem(String uidOrigem) {
        List<Requisicao> pendentes = new ArrayList<>();
        for (Requisicao r : requisicoes.values()) {
            if (!r.isConcluida() && r.getUidOrigem().equals(uidOrigem)) {
                pendentes.add(r);
            }
        }
        return pendentes;
    }
}
