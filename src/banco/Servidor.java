package banco;

import static banco.Api.*;
import java.nio.file.*;
import java.rmi.*;
import java.rmi.registry.*;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.*;

import banco.Api.Pedido;
import banco.Api.Resposta;

public final class Servidor {
    final Replica replica;
    final Rede rede;
    final Registry registro;
    final Api servico, gateway;
    boolean publicado;
    String aviso = "";

    Servidor(String camada, int slot, Path pasta) throws Exception {
        rede = new Rede();
        replica = new Replica(camada, slot, pasta, rede);

        String ip = replica.canal.getProtocolStack().getTransport().getBindAddress().getHostAddress();
        System.setProperty("java.rmi.server.hostname", ip);
        boolean controle = camada.equals("Controle");
        int porta = 1100;
        Registry criado = null;
        while (criado == null) {
            try {
                criado = LocateRegistry.createRegistry(porta);
            } catch (java.rmi.server.ExportException ocupada) {
                if (++porta > 2099)
                    throw ocupada;
            }
        }
        registro = criado;
        if (controle) {
            servico = p -> remoto(() -> controlar(p));
            gateway = p -> rede.pedir("Controle", p);
            registro.rebind("Banco", UnicastRemoteObject.exportObject(gateway, porta));
        } else {
            servico = p -> remoto(() -> replica.operar(p, p.acao().equals("abrir") || p.acao().equals("transferir")));
            gateway = null;
        }
        UnicastRemoteObject.exportObject(servico, porta);
        rede.anunciar(camada + "-" + slot, ip, porta);
        Executors.newSingleThreadScheduledExecutor().scheduleWithFixedDelay(this::atualizar, 0, 400,
                TimeUnit.MILLISECONDS);
    }

    static Resposta remoto(Callable<Resposta> f) throws RemoteException {
        try {
            return f.call();
        } catch (Exception ex) {
            throw new RemoteException("Serviço em recuperação", ex);
        }
    }

    void atualizar() {
        try {
            replica.manter();
            boolean ativo = replica.lider() && replica.preparada != null;
            if (ativo && !publicado)
                registro.rebind(replica.camada, servico);
            if (!ativo && publicado)
                registro.unbind(replica.camada);
            publicado = ativo;
            aviso = "";
        } catch (Exception ex) {
            String texto = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            if (!texto.equals(aviso))
                System.err.println(replica.camada + ": " + texto);
            aviso = texto;
        }
    }

    Resposta controlar(Pedido p) throws Exception {
        Replica controle = replica;
        controle.trava.lock();
        try {
            controle.sincronizaEstadoDaReplica(controle.canal.getView());
            switch (p.acao()) {
                case "abrir", "auditoria":
                    return rede.pedir("Dados", p);
                case "login": {
                    synchronized (controle) {
                        var anterior = controle.estado.anteriores.get(p.id());
                        if (anterior != null)
                            return anterior;
                    }

                    Resposta usuario = rede.pedir("Dados", p.como("localizar", "", ""));
                    if (!usuario.ok()) {
                        return usuario;
                    }

                    Pedido validacao = new Pedido(p.id(), "validar", "", usuario.texto(), p.texto(), 0);
                    Resposta cred = rede.pedir("Dados", validacao);
                    if (!cred.ok()) {
                        return cred;
                    }

                    return controle.operar(p.como("entrar", usuario.texto(), ""), true);
                }
                case "sair": {
                    synchronized (controle) {
                        if (controle.estado.anteriores.containsKey(p.id()))
                            return controle.estado.anteriores.get(p.id());
                    }
                    break;
                }
                case "buscar":
                    return rede.pedir("Dados",p.como("buscar", "", ""));
                case "saldo", "extrato", "transferir", "nome":
                    break;
                default:
                    return Resposta.nao("Operação inválida.");
            }
            String origem;
            synchronized (controle) {
                origem = controle.estado.sessoes.get(p.sessao());
            }

            if (origem == null) {
                return Resposta.nao("Faça login.");
            }

            if (p.acao().equals("sair")) {
                return controle.operar(p, true);
            }

            return rede.pedir("Dados", p.como(p.acao(), origem, ""));
        } finally {
            controle.trava.unlock();
        }
    }

    public static void main(String[] a) throws Exception {
        boolean separado = a.length > 0 && (a[0].equals("controle") || a[0].equals("dados"));
        int inicio = separado ? 1 : 0;
        if (a.length < inicio + 1 || a.length > inicio + 2)
            throw new IllegalArgumentException("Uso: banco.Servidor [controle|dados] número [diretório]");
        int slot = Integer.parseInt(a[inicio]);
        if (slot < 1)
            throw new IllegalArgumentException("Nó deve ser um número positivo");
        Path pasta = Path.of(a.length == inicio + 2 ? a[inicio + 1] : "estado/no" + slot);
        if (!separado || a[0].equals("dados"))
            new Servidor("Dados", slot, pasta);
        if (!separado || a[0].equals("controle"))
            new Servidor("Controle", slot, pasta);
    }
}
