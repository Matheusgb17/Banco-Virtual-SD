package controle;

import java.rmi.ConnectException;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.Registry;

import common.IDadosService;

/** Localiza o coordenador de Dados no RMI Registry e guarda a referência até a próxima falha. */
public class DadosViaRegistro implements FonteDados {

    private final Registry registro;
    private volatile IDadosService dados;

    public DadosViaRegistro(Registry registro) {
        this.registro = registro;
    }

    @Override
    public IDadosService obter() throws RemoteException {
        IDadosService atual = dados;
        if (atual == null) {
            try {
                atual = (IDadosService) registro.lookup(IDadosService.NOME_RMI);
            } catch (NotBoundException e) {
                throw new ConnectException("Serviço de Dados ainda não registrado.");
            }
            dados = atual;
        }
        return atual;
    }

    @Override
    public void invalidar() {
        dados = null;
    }
}
