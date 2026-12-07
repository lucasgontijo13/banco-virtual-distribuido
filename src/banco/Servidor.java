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
    final Replica dados, controle;
    final Rede rede;
    final Registry registro;
    final Api dadosRpc, controleRpc, gateway;
    boolean dadosPublicado, controlePublicado;

    Servidor(int slot, Rede rede, Path pasta) throws Exception {
        this.rede = rede;
        String ip = rede.ips[slot - 1];
        System.setProperty("java.rmi.server.hostname", ip);
        registro = LocateRegistry.createRegistry(1190 + slot);
        dados = new Replica("Dados", slot, pasta, ip, 7800 + slot, rede.sementes(7801));
        controle = new Replica("Controle", slot, pasta, ip, 7900 + slot, rede.sementes(7901));
        dadosRpc = p -> remoto(() -> dados.operar(p, p.acao().equals("abrir") || p.acao().equals("transferir")));
        controleRpc = p -> remoto(() -> controlar(p));
        gateway = p -> rede.pedir("Controle", p);
        int porta = 1290 + slot;
        UnicastRemoteObject.exportObject(dadosRpc, porta);
        UnicastRemoteObject.exportObject(controleRpc, porta);
        UnicastRemoteObject.exportObject(gateway, porta);
        registro.rebind("Banco", gateway);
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
            dadosPublicado = publicar(dados, dadosRpc, dadosPublicado);
            controlePublicado = publicar(controle, controleRpc, controlePublicado);
        } catch (Exception ex) {
            System.err.println("Atualização: " + ex);
        }
    }

    boolean publicar(Replica replica, Api api, boolean publicado) throws Exception {
        replica.manter();
        boolean ativo = replica.lider() && replica.preparada != null;
        if (ativo && !publicado)
            registro.rebind(replica.camada, api);
        if (!ativo && publicado)
            registro.unbind(replica.camada);
        return ativo;
    }

    Resposta controlar(Pedido p) throws Exception {
        controle.trava.lock();
        try {
            controle.preparar(controle.canal.getView());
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
        int slot = Integer.parseInt(a[0]);
        if (slot < 1 || slot > 3)
            throw new IllegalArgumentException("Nó deve ser 1, 2 ou 3");
        new Servidor(slot, new Rede(a[1]), Path.of(a.length > 2 ? a[2] : "estado/no" + slot));
    }
}
