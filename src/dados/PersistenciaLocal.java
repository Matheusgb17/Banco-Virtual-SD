package dados;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

public class PersistenciaLocal {

    private final String nomeNo;
    private final Path diretorio;
    private final Path arquivoDados;
    private final Path arquivoTemp;

    public PersistenciaLocal(String nomeNo) {
        this.nomeNo = nomeNo;
        String nomeLimpo = nomeNo.replaceAll("[^a-zA-Z0-9_-]", "_");
        this.diretorio = Paths.get("dados_persistidos");
        this.arquivoDados = diretorio.resolve("estado_" + nomeLimpo + ".dat");
        this.arquivoTemp = diretorio.resolve("estado_" + nomeLimpo + ".tmp");
    }

    public synchronized void salvar(EstadoDados estado) {
        try {
            if (!Files.exists(diretorio)) {
                Files.createDirectories(diretorio);
            }
            try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(arquivoTemp.toFile()))) {
                oos.writeObject(estado);
                oos.flush();
            }
            Files.move(arquivoTemp, arquivoDados,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            System.err.println("[" + nomeNo + "][PERSISTÊNCIA ERRO] Falha ao gravar estado em disco: " + e.getMessage());
        }
    }

    public synchronized EstadoDados carregar() {
        if (!Files.exists(arquivoDados)) {
            System.out.println("[" + nomeNo + "][PERSISTÊNCIA] Nenhum arquivo local encontrado (" + arquivoDados + "). Iniciando base vazia.");
            return null;
        }
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(arquivoDados.toFile()))) {
            Object obj = ois.readObject();
            if (!(obj instanceof EstadoDados)) {
                System.err.println("[" + nomeNo + "][PERSISTÊNCIA ERRO] Formato de arquivo inválido.");
                return null;
            }
            EstadoDados estado = (EstadoDados) obj;
            if (!estado.integro()) {
                System.err.println("[" + nomeNo + "][PERSISTÊNCIA CORROMPIDA] Checksum CRC32 inválido em " + arquivoDados + "! Ignorando arquivo.");
                return null;
            }
            System.out.println("[" + nomeNo + "][PERSISTÊNCIA] Estado recuperado do disco | Versão: "
                    + estado.getVersaoEstado() + " | Contas: " + estado.getContas().size());
            return estado;
        } catch (Exception e) {
            System.err.println("[" + nomeNo + "][PERSISTÊNCIA ERRO] Falha ao ler arquivo local: " + e.getMessage());
            return null;
        }
    }
}