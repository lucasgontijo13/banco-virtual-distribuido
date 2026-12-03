package banco;

import java.math.BigDecimal;
import java.util.*;
import static banco.Api.*;

public final class Cliente {
    final Scanner entrada = new Scanner(System.in);
    final Rede rede;
    String sessao = "";
    Cliente(Rede rede) { this.rede=rede; }
    String campo(String nome) {
        System.out.print(nome + ": "); return entrada.nextLine().strip();
    }
    String senha() {
        return System.console() == null ? campo("Senha") : new String(System.console().readPassword("Senha: "));
    }
    void rodar() {
        while (true) {
            System.out.println("\n1 Abrir conta | 2 Login | 3 Saldo | 4 Transferir | 5 Extrato | 6 Buscar nome | 7 Sair da sessão | 0 Fechar");
            try {
                Pedido p = null;
                switch (campo("Opção")) {
                    case "0": return;
                    case "1": p=Pedido.novo("abrir","",campo("Nome completo"),senha(),0); break;
                    case "2": p=Pedido.novo("login","",campo("ID da conta"),senha(),0); break;
                    case "3": p=Pedido.novo("saldo",sessao,"","",0); break;
                    case "4": {
                        var busca=rede.pedir("Banco",Pedido.novo("buscar",sessao,campo("Nome do destinatário"),"",0));
                        if (!busca.ok()) { System.out.println(busca.texto()); break; }
                        long centavos=new BigDecimal(campo("Valor").replace(',','.')).movePointRight(2).longValueExact();
                        p=Pedido.novo("transferir",sessao,busca.texto(),"",centavos); break;
                    }
                    case "5": p=Pedido.novo("extrato",sessao,"","",0); break;
                    case "6": p=Pedido.novo("buscar",sessao,campo("Nome completo"),"",0); break;
                    case "7": p=Pedido.novo("sair",sessao,"","",0); break;
                    default: System.out.println("Opção inválida."); continue;
                }
                if (p != null) executar(p);
            } catch (NoSuchElementException e) { return; }
              catch (Exception e) { System.out.println("Operação indisponível ou valor inválido: "+e.getMessage()); }
            try { System.out.println("AUDITORIA | "+rede.pedir("Banco",Pedido.novo("auditoria","","","",0)).texto()); }
            catch (Exception e) { System.out.println("AUDITORIA | aguardando réplicas"); }
        }
    }
    void executar(Pedido p) throws Exception {
        var r=rede.pedir("Banco",p);
        if (p.acao().equals("login") && r.ok()) { sessao=r.texto(); System.out.println("Login efetuado."); }
        else { System.out.println(r.texto()); if (p.acao().equals("sair") && r.ok()) sessao=""; }
    }
    public static void main(String[] a) { new Cliente(new Rede(a[0])).rodar(); }
}
