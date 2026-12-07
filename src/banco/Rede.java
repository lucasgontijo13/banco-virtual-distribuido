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

    Registry registro(int i) throws RemoteException {
        return LocateRegistry.getRegistry(ips[i], 1191 + i);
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
                return ((Api) registro(i).lookup(nome)).executar(p);
            } catch (RemoteException | NotBoundException ex) {
                ultima = ex;
            }
        }
        throw new RemoteException("Serviço " + nome + " indisponível. Aguarde a maioria e tente novamente.", ultima);
    }
}
