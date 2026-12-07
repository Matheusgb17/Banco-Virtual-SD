package controle;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Travas válidas apenas dentro do processo. */
public class TravasLocais implements Travas {

    private final Map<String, ReentrantLock> travas = new ConcurrentHashMap<>();

    @Override
    public boolean lock(String chave, long timeoutMs) throws InterruptedException {
        return travas.computeIfAbsent(chave, k -> new ReentrantLock()).tryLock(timeoutMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public void unlock(String chave) {
        travas.get(chave).unlock();
    }
}
