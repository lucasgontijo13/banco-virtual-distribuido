package banco;

import java.rmi.*;
import java.rmi.registry.*;
import java.util.*;
import static banco.Api.*;

final class Rede {
    final String[] ips;

    Rede(String hosts) {
        ips = hosts.split(",", -1);
        if (ips.length != 3)
            throw new IllegalArgumentException("Informe exatamente três endereços, na ordem dos nós.");
    }

    static int portaRegistro(String servico, int slot) {
        return (servico.equals("Dados") ? 2190 : 1190) + slot;
    }

    String sementes(int base) {
        var lista = new ArrayList<String>();
        for (int i = 0; i < 3; i++)
            lista.add(ips[i] + "[" + (base + i) + "]");
        return String.join(",", lista);
    }

    Resposta pedir(String nome, Pedido p) throws RemoteException {
        Exception ultima = null;
        for (int i = 0; i < 3; i++) {
            try {
                Registry registro = LocateRegistry.getRegistry(ips[i], portaRegistro(nome, i + 1));
                return ((Api) registro.lookup(nome)).executar(p);
            } catch (RemoteException | NotBoundException ex) {
                ultima = ex;
            }
        }
        throw new RemoteException("Serviço " + nome + " indisponível. Aguarde a maioria e tente novamente.", ultima);
    }
}
