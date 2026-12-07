package banco;

import java.rmi.*;
import java.rmi.registry.*;
import java.nio.file.*;
import java.util.*;
import org.jgroups.*;
import org.jgroups.conf.*;
import org.jgroups.stack.IpAddress;
import static banco.Api.*;

final class Rede implements AutoCloseable {
    private final String[] ips;
    private final JChannel diretorio;

    Rede(String hosts, String participante) throws Exception {
        ips = hosts.equals("auto") ? null : hosts.split(",", -1);
        if (ips != null && ips.length != 3)
            throw new IllegalArgumentException("Informe exatamente três endereços, na ordem dos nós.");
        if (ips == null) {
            diretorio = canal("Diretorio", 0).name(participante);
            diretorio.connect("BancoVirtual-B-Diretorio");
        } else {
            diretorio = null;
        }
    }

    static Rede cliente(String hosts) throws Exception {
        return new Rede(hosts, "Cliente-" + UUID.randomUUID());
    }

    String ipLocal(int slot) {
        return ips == null ? diretorio.getProtocolStack().getTransport().getBindAddress().getHostAddress()
                : ips[slot - 1];
    }

    JChannel canal(String camada, int slot) throws Exception {
        XmlConfigurator config;
        try (var arquivo = Files.newInputStream(Path.of("config/banco.xml"))) {
            config = XmlConfigurator.getInstance(arquivo);
        }
        if (camada.equals("Diretorio")) return new JChannel(config);

        boolean dados = camada.equals("Dados");
        int base = dados ? 7800 : 7900;
        var protocolos = config.getProtocolStack();
        for (var it = protocolos.listIterator(); it.hasNext();) {
            var protocolo = it.next();
            var propriedades = protocolo.getProperties();
            switch (protocolo.getProtocolName()) {
                case "TCP" -> {
                    propriedades.put("bind_addr", ipLocal(slot));
                    propriedades.put("bind_port", Integer.toString(base + slot));
                    propriedades.put("port_range", "0");
                }
                case "MPING" -> {
                    if (ips == null) {
                        propriedades.put("mcast_port", dados ? "45732" : "45733");
                    } else {
                        it.set(new ProtocolConfiguration("TCPPING", new HashMap<>(Map.of(
                                "initial_hosts", sementes(base + 1), "port_range", "0"))));
                    }
                }
            }
        }
        return new JChannel(config);
    }

    public void close() {
        if (diretorio != null) diretorio.close();
    }

    static int portaRegistro(String servico, int slot) {
        return (servico.equals("Dados") ? 2190 : 1190) + slot;
    }

    private String sementes(int base) {
        var lista = new ArrayList<String>();
        for (int i = 0; i < 3; i++)
            lista.add(ips[i] + "[" + (base + i) + "]");
        return String.join(",", lista);
    }

    record Destino(String ip, int slot) {}

    private List<Destino> destinos(String nome) {
        List<Destino> resultado = new ArrayList<>();
        String camada = nome.equals("Banco") ? "Controle" : nome;
        var transporte = diretorio == null ? null : diretorio.getProtocolStack().getTransport();
        for (int slot = 1; slot <= 3; slot++) {
            if (ips != null) {
                resultado.add(new Destino(ips[slot - 1], slot));
                continue;
            }
            for (Address membro : diretorio.getView().getMembers()) {
                if (membro.toString().equals(camada + "-" + slot)
                        && transporte.getPhysicalAddressFromCache(membro) instanceof IpAddress endereco) {
                    resultado.add(new Destino(endereco.getIpAddress().getHostAddress(), slot));
                }
            }
        }
        return resultado;
    }

    Resposta pedir(String nome, Pedido p) throws RemoteException {
        Exception ultima = null;
        for (Destino destino : destinos(nome)) {
            try {
                Registry registro = LocateRegistry.getRegistry(destino.ip(), portaRegistro(nome, destino.slot()));
                return ((Api) registro.lookup(nome)).executar(p);
            } catch (RemoteException | NotBoundException ex) {
                ultima = ex;
            }
        }
        throw new RemoteException("Serviço " + nome + " indisponível. Aguarde a maioria e tente novamente.", ultima);
    }
}
