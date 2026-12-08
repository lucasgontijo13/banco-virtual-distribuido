package banco;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.rmi.*;
import java.rmi.registry.*;
import java.nio.file.*;
import java.util.*;
import org.jgroups.*;
import org.jgroups.conf.XmlConfigurator;
import static banco.Api.*;

final class Rede implements AutoCloseable {
    static final int MAIOR_NO = 99;

    static final String GRUPO = "239.192.71.43";
    static final int PORTA_DESCOBERTA = 45734;
    private static final String PERGUNTA = "BANCO-VIRTUAL-B?", RESPOSTA = "BANCO-VIRTUAL-B ";

    private volatile Map<String, List<Destino>> descobertos = Map.of();
    private MulticastSocket ouvinte;

    static Rede cliente() {
        return new Rede();
    }

    JChannel canal(String camada, int slot) throws Exception {
        XmlConfigurator config;
        try (var arquivo = Files.newInputStream(Path.of("config/banco.xml"))) {
            config = XmlConfigurator.getInstance(arquivo);
        }
        boolean dados = camada.equals("Dados");
        int base = dados ? 7800 : 7900;
        var protocolos = config.getProtocolStack();

        for (var protocolo : protocolos) {
            var propriedades = protocolo.getProperties();
            switch (protocolo.getProtocolName()) {
                case "TCP" -> {
                    propriedades.put("bind_port", Integer.toString(base + slot));
                    propriedades.put("port_range", "0");
                }
                case "MPING" -> propriedades.put("mcast_port", dados ? "45732" : "45733");
            }
        }
        return new JChannel(config);
    }

    void anunciar(String nome, String ip) throws IOException {
        ouvinte = new MulticastSocket(PORTA_DESCOBERTA);
        var grupo = new InetSocketAddress(InetAddress.getByName(GRUPO), 0);
        int entrou = 0;
        for (NetworkInterface placa : placas()) {
            try { ouvinte.joinGroup(grupo, placa); entrou++; } catch (IOException ignorada) { }
        }
        if (entrou == 0)
            ouvinte.joinGroup(grupo, null);
        byte[] resposta = (RESPOSTA + nome + " " + ip).getBytes(StandardCharsets.UTF_8);
        var socket = ouvinte;
        Thread t = new Thread(() -> {
            byte[] buffer = new byte[256];
            while (!socket.isClosed()) {
                try {
                    var pacote = new DatagramPacket(buffer, buffer.length);
                    socket.receive(pacote);
                    String texto = new String(pacote.getData(), 0, pacote.getLength(), StandardCharsets.UTF_8);
                    if (texto.equals(PERGUNTA))
                        socket.send(new DatagramPacket(resposta, resposta.length, pacote.getSocketAddress()));
                } catch (IOException ex) {
                    if (!socket.isClosed())
                        System.err.println("Descoberta: " + ex);
                }
            }
        }, "descoberta-" + nome);
        t.setDaemon(true);
        t.start();
    }

    private static List<NetworkInterface> placas() throws SocketException {
        List<NetworkInterface> lista = new ArrayList<>();
        for (NetworkInterface placa : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (placa.isUp() && !placa.isLoopback() && placa.supportsMulticast()
                    && placa.inetAddresses().anyMatch(a -> a instanceof Inet4Address))
                lista.add(placa);
        }
        return lista;
    }

    private synchronized Map<String, List<Destino>> descobrir() throws IOException {
        var achados = new TreeMap<String, String>();
        try (var socket = new MulticastSocket(0)) {
            socket.setTimeToLive(1);
            socket.setSoTimeout(100);
            byte[] pergunta = PERGUNTA.getBytes(StandardCharsets.UTF_8);
            var destino = new InetSocketAddress(InetAddress.getByName(GRUPO), PORTA_DESCOBERTA);
            var placas = placas();
            if (placas.isEmpty())
                socket.send(new DatagramPacket(pergunta, pergunta.length, destino));
            for (NetworkInterface placa : placas) {
                try {
                    socket.setNetworkInterface(placa);
                    socket.send(new DatagramPacket(pergunta, pergunta.length, destino));
                } catch (IOException ignorada) { }
            }
            long fim = System.nanoTime() + 1_500_000_000L;
            byte[] buffer = new byte[256];
            while (System.nanoTime() < fim) {
                try {
                    var pacote = new DatagramPacket(buffer, buffer.length);
                    socket.receive(pacote);
                    String texto = new String(pacote.getData(), 0, pacote.getLength(), StandardCharsets.UTF_8);
                    if (!texto.startsWith(RESPOSTA))
                        continue;
                    String[] partes = texto.substring(RESPOSTA.length()).split(" ");
                    if (partes.length == 2 && achados.putIfAbsent(partes[0], partes[1]) == null && achados.size() == 1)
                        fim = Math.min(fim, System.nanoTime() + 300_000_000L);
                } catch (SocketTimeoutException semResposta) { }
            }
        }
        var resultado = new HashMap<String, List<Destino>>();
        achados.forEach((nome, ip) -> {
            int traco = nome.lastIndexOf('-');
            try {
                int slot = Integer.parseInt(nome.substring(traco + 1));
                if (traco > 0 && slot >= 1 && slot <= MAIOR_NO)
                    resultado.computeIfAbsent(nome.substring(0, traco), k -> new ArrayList<>()).add(new Destino(ip, slot));
            } catch (NumberFormatException ignorada) { }
        });
        resultado.values().forEach(l -> l.sort(Comparator.comparingInt(Destino::slot)));
        descobertos = resultado;
        return resultado;
    }

    public void close() {
        if (ouvinte != null)
            ouvinte.close();
    }

    static int portaRegistro(String servico, int slot) {
        return (servico.equals("Dados") ? 2190 : 1190) + slot;
    }

    record Destino(String ip, int slot) {}

    private List<Destino> destinos(String nome, boolean atualizar) throws IOException {
        String camada = nome.equals("Banco") ? "Controle" : nome;
        var mapa = descobertos;
        if (atualizar || !mapa.containsKey(camada))
            mapa = descobrir();
        return mapa.getOrDefault(camada, List.of());
    }

    Resposta pedir(String nome, Pedido p) throws RemoteException {
        Exception ultima = null;

        for (int tentativa = 0; tentativa < 2; tentativa++) {
            List<Destino> lista;
            try {
                lista = destinos(nome, tentativa > 0);
            } catch (IOException ex) {
                ultima = ex;
                continue;
            }
            for (Destino destino : lista) {
                try {
                    Registry registro = LocateRegistry.getRegistry(destino.ip(), portaRegistro(nome, destino.slot()));
                    return ((Api) registro.lookup(nome)).executar(p);
                } catch (RemoteException | NotBoundException ex) {
                    ultima = ex;
                }
            }
        }
        throw new RemoteException("Serviço " + nome + " indisponível. Aguarde a maioria e tente novamente.", ultima);
    }
}
