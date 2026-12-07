package controle;

import java.util.concurrent.TimeUnit;

import org.jgroups.JChannel;
import org.jgroups.blocks.locking.LockService;

/** Travas válidas em todo o cluster de Controle (protocolo CENTRAL_LOCK2). */
@SuppressWarnings("deprecation")
public class TravasDistribuidas implements Travas {

    private final LockService servico;

    public TravasDistribuidas(JChannel canal) {
        this.servico = new LockService(canal);
    }

    @Override
    public boolean lock(String chave, long timeoutMs) throws InterruptedException {
        return servico.getLock(chave).tryLock(timeoutMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public void unlock(String chave) {
        servico.getLock(chave).unlock();
    }
}
