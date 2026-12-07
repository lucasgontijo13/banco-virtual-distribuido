package banco;

import static banco.Api.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import java.io.*;

public class Verifica {
    static Rede rede;
    static Properties dados=new Properties();
    static Resposta pedir(String acao,String sessao,String alvo,String texto,long valor) throws Exception {
        return rede.pedir("Banco",Pedido.novo(acao,sessao,alvo,texto,valor));
    }
    static void exige(boolean v,String msg) { if (!v) throw new AssertionError(msg); }
    static String ok(String acao,String sessao,String alvo,String texto,long v) throws Exception {
        var r=pedir(acao,sessao,alvo,texto,v); exige(r.ok(),r.texto()); return r.texto();
    }
    static void igual(String real,String esperado) { exige(real.equals(esperado),real+" != "+esperado); }

    static List<UUID> enviarCem(String sessao, String destino, CyclicBarrier partida) throws Exception {
        List<UUID> confirmados = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            Pedido pedido = Pedido.novo("transferir", sessao, destino, "", 100);
            partida.await(30, TimeUnit.SECONDS);
            Resposta resposta = rede.pedir("Banco", pedido);
            exige(resposta.ok(), "Transferência recusada: " + pedido.id() + " " + resposta.texto());
            confirmados.add(pedido.id());
        }
        return confirmados;
    }

    static void conferirExtrato(String sessao, Set<String> esperados) throws Exception {
        List<String> linhas = ok("extrato", sessao, "", "", 0).lines().toList();
        igual(linhas.get(0), "Abertura +1000.00");
        List<String> movimentos = linhas.subList(1, linhas.size());
        exige(movimentos.size() == esperados.size(), "Quantidade incorreta de lançamentos");
        exige(new HashSet<>(movimentos).equals(esperados), "Lançamento ausente, duplicado ou incorreto");
    }

    static void testarCreditosConcorrentes() throws Exception {
        String destino = ok("abrir", "", "A", "senhaA", 0);
        ok("abrir", "", "B", "senhaB", 0);
        ok("abrir", "", "C", "senhaC", 0);
        String sessaoA = ok("login", "", "A", "senhaA", 0);
        String sessaoB = ok("login", "", "B", "senhaB", 0);
        String sessaoC = ok("login", "", "C", "senhaC", 0);
        var partida = new CyclicBarrier(2);
        var clientes = Executors.newFixedThreadPool(2);
        Set<String> creditos = new HashSet<>();
        Set<UUID> ids = new HashSet<>();
        try {
            var deB = clientes.submit(() -> enviarCem(sessaoB, destino, partida));
            var deC = clientes.submit(() -> enviarCem(sessaoC, destino, partida));
            for (var origem : List.of("B", "C")) {
                Set<String> debitos = new HashSet<>();
                for (UUID id : (origem.equals("B") ? deB : deC).get()) {
                    exige(ids.add(id), "ID repetido: " + id);
                    creditos.add("Transferência " + id + " de " + origem + " +1.00");
                    debitos.add("Transferência " + id + " para A -1.00");
                }
                conferirExtrato(origem.equals("B") ? sessaoB : sessaoC, debitos);
            }
        } finally {
            clientes.shutdownNow();
        }
        conferirExtrato(sessaoA, creditos);
        igual(ok("saldo", sessaoA, "", "", 0), "1200.00");
        igual(ok("saldo", sessaoB, "", "", 0), "900.00");
        igual(ok("saldo", sessaoC, "", "", 0), "900.00");
        igual(ok("auditoria", "", "", "", 0), "3 conta(s) | total 3000.00");
        System.out.println("200 IDs confirmados | A=1200.00 | B=900.00 | C=900.00 | total=3000.00");
    }
    public static void main(String[] args) throws Exception {
        try (Rede cliente = Rede.cliente(args[2])) {
            rede = cliente;
            verificar(args);
        }
    }
    static void verificar(String[] args) throws Exception {
        Path file=Path.of(args[1]);
        if(Files.exists(file)) try(var in=Files.newInputStream(file)){dados.load(in);}
        String s=dados.getProperty("sessao"), b=dados.getProperty("b");
        switch(args[0]){
            case "concorrencia" -> testarCreditosConcorrentes();
            case "pronto" -> ok("auditoria","","","",0);
            case "bloqueado" -> {
                try { pedir("auditoria","","","",0); } catch(java.rmi.RemoteException esperado){ return; }
                throw new AssertionError("Serviço abriu sem maioria");
            }
            case "inicial" -> {
                var a=ok("abrir","","Ana","senha1",0);
                b=ok("abrir","","Bia","senha2",0);
                exige(!pedir("abrir",""," ana ","x",0).ok(),"duplicidade");
                exige(!pedir("login","","Ana","errada",0).ok(),"senha");
                exige(!pedir("saldo","","","",0).ok(),"autenticação");
                s=ok("login","","Ana","senha1",0);
                String sb=ok("login","","Bia","senha2",0);
                igual(ok("buscar",s,"bia","",0),b);
                exige(!pedir("transferir",s,a,"",100).ok(),"mesma conta");
                exige(!pedir("transferir",s,b,"",-1).ok(),"valor negativo");
                final String sessao=s, destino=b;
                var pool=Executors.newFixedThreadPool(2);
                try{
                    Callable<Resposta> enviar=()->pedir("transferir",sessao,destino,"",70000);
                    var resultados=pool.invokeAll(List.of(enviar,enviar));
                    exige(resultados.get(0).get().ok()!=resultados.get(1).get().ok(),"saldo concorrente");
                }finally{pool.shutdown();}
                var repetido=Pedido.novo("transferir",s,b,"",100);
                exige(rede.pedir("Banco",repetido).ok() && rede.pedir("Banco",repetido).ok(),"repetição");
                igual(ok("saldo",s,"","",0),"299.00");
                igual(ok("saldo",sb,"","",0),"1701.00");
                exige(ok("extrato",s,"","",0).lines().count()==3,"extrato origem");
                exige(ok("extrato",sb,"","",0).lines().count()==3,"extrato destino");
                ok("sair",sb,"","",0);
                exige(!pedir("saldo",sb,"","",0).ok(),"logout");
                dados.setProperty("sessao",s); dados.setProperty("b",b);
                try(var out=Files.newOutputStream(file)){dados.store(out,"teste");}
            }
            case "sem_lider" -> { ok("transferir",s,b,"",9900); igual(ok("saldo",s,"","",0),"200.00"); }
            case "escrita_extra" -> ok("transferir",s,b,"",1000);
            case "reinicio" -> {
                igual(ok("saldo",s,"","",0),"190.00");
                igual(ok("auditoria","","","",0),"2 conta(s) | total 2000.00");
            }
            case "restaurado" -> {
                igual(ok("saldo",s,"","",0),"200.00");
                igual(ok("auditoria","","","",0),"2 conta(s) | total 2000.00");
                exige(ok("extrato",s,"","",0).lines().count()==4,"histórico após reinício");
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
    }
}
