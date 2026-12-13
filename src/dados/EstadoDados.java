package dados;

import common.Conta;
import common.Transacao;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

public class EstadoDados implements Serializable {
    private static final long serialVersionUID = 1L;

    private final long versaoEstado;
    private final long timestampGravacao;
    private final Map<String, Conta> contas;
    private final Map<String, List<Transacao>> transacoes;
    private final long checksum;

    public EstadoDados(long versaoEstado, Map<String, Conta> contas, Map<String, List<Transacao>> transacoes) {
        this.versaoEstado = versaoEstado;
        this.timestampGravacao = System.currentTimeMillis();
        this.contas = new HashMap<>(contas);

        Map<String, List<Transacao>> copiaTx = new HashMap<>();
        for (Map.Entry<String, List<Transacao>> entry : transacoes.entrySet()) {
            copiaTx.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        this.transacoes = copiaTx;
        this.checksum = calcularChecksum();
    }

    private long calcularChecksum() {
        try {
            CRC32 crc = new CRC32();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);

            dos.writeLong(versaoEstado);
            dos.writeInt(contas.size());

            List<String> uidsOrdenados = new ArrayList<>(contas.keySet());
            Collections.sort(uidsOrdenados);

            for (String uid : uidsOrdenados) {
                Conta c = contas.get(uid);
                dos.write(c.getUid().getBytes(StandardCharsets.UTF_8));
                dos.write(c.getNomeCliente().getBytes(StandardCharsets.UTF_8));
                dos.writeDouble(c.getSaldo());

                List<Transacao> txs = transacoes.get(uid);
                dos.writeInt(txs != null ? txs.size() : 0);
                if (txs != null) {
                    for (Transacao t : txs) {
                        dos.write(t.getIdTransacao().getBytes(StandardCharsets.UTF_8));
                        dos.writeDouble(t.getValor());
                        dos.writeLong(t.getTimestamp());
                    }
                }
            }
            dos.flush();
            crc.update(baos.toByteArray());
            return crc.getValue();
        } catch (Exception e) {
            return -1L;
        }
    }

    public boolean integro() {
        return checksum != -1L && checksum == calcularChecksum();
    }

    public long getVersaoEstado() { return versaoEstado; }
    public long getTimestampGravacao() { return timestampGravacao; }
    public Map<String, Conta> getContas() { return contas; }
    public Map<String, List<Transacao>> getTransacoes() { return transacoes; }
}