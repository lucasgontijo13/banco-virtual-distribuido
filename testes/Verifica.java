package banco;

import static banco.Api.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import java.io.*;

public class Verifica {
    static final Rede rede=new Rede("127.0.0.1,127.0.0.1,127.0.0.1");
    static Properties dados=new Properties();
    static Resposta pedir(String acao,String sessao,String alvo,String texto,long valor) throws Exception {
        return rede.pedir("Banco",Pedido.novo(acao,sessao,alvo,texto,valor));
    }
    static void exige(boolean v,String msg) { if (!v) throw new AssertionError(msg); }
    static String ok(String acao,String sessao,String alvo,String texto,long v) throws Exception {
        var r=pedir(acao,sessao,alvo,texto,v); exige(r.ok(),r.texto()); return r.texto();
    }
    static void igual(String real,String esperado) { exige(real.equals(esperado),real+" != "+esperado); }
    public static void main(String[] args) throws Exception {
        Path file=Path.of(args[1]);
        if(Files.exists(file)) try(var in=Files.newInputStream(file)){dados.load(in);}
        String s=dados.getProperty("sessao"), b=dados.getProperty("b");
        switch(args[0]){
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
