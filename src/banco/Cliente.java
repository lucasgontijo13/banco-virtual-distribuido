package banco;

import java.math.BigDecimal;
import java.util.*;

import banco.Api.Pedido;

import static banco.Api.*;

public final class Cliente {
    final Scanner entrada = new Scanner(System.in);
    final Rede rede;
    String sessao = "";
    String usuarioLogado = "";

    Cliente(Rede rede) {
        this.rede = rede;
    }

    String campo(String nome) {
        System.out.print(nome + ": ");
        return entrada.nextLine().strip();
    }

    String senha() {
        return System.console() == null ? campo("Senha") : new String(System.console().readPassword("Senha: "));
    }

    void mostrarMenu() {
        String usuario = sessao.isEmpty()
                ? "Não autenticado"
                : usuarioLogado;

        System.out.print("""
            
                ==========================================
                    BANCO VIRTUAL DISTRIBUÍDO
                ==========================================
                Usuário logado: %s
                ------------------------------------------
                1 - Abrir nova conta
                2 - Login
                3 - Consultar saldo
                4 - Realizar transferência
                5 - Consultar extrato
                6 - Buscar usuário
                7 - Sair da sessão
                0 - Fechar sistema
                ==========================================
                """.formatted(usuario));
    }

    void rodar() {
        while (true) {
            mostrarMenu();
            try {
                Pedido p = null;
                switch (campo("Opção")) {
                    case "0":
                        return;
                    case "1":
                        p = Pedido.novo("abrir", "", campo("Nome completo"), senha(), 0);
                        break;
                    case "2":
                        p = Pedido.novo("login", "", campo("Nome completo"), senha(), 0);
                        break;
                    case "3":
                        p = Pedido.novo("saldo", sessao, "", "", 0);
                        break;
                    case "4": {
                        var busca = rede.pedir("Banco",
                                Pedido.novo("buscar", sessao, campo("Nome do destinatário"), "", 0));
                        if (!busca.ok()) {
                            System.out.println(busca.texto());
                            break;
                        }
                        long centavos = new BigDecimal(campo("Valor").replace(',', '.')).movePointRight(2)
                                .longValueExact();
                        p = Pedido.novo("transferir", sessao, busca.texto(), "", centavos);
                        break;
                    }
                    case "5":
                        p = Pedido.novo("extrato", sessao, "", "", 0);
                        break;
                    case "6":
                        p = Pedido.novo("buscar", sessao, campo("Nome completo"), "", 0);
                        break;
                    case "7":
                        p = Pedido.novo("sair", sessao, "", "", 0);
                        break;
                    default:
                        System.out.println("Opção inválida.");
                        continue;
                }
                if (p != null)
                    executar(p);
            } catch (NoSuchElementException e) {
                return;
            } catch (Exception e) {
                System.out.println("Operação indisponível ou valor inválido: " + e.getMessage());
            }
            try {
                System.out
                        .println("AUDITORIA | " + rede.pedir("Banco", Pedido.novo("auditoria", "", "", "", 0)).texto());
            } catch (Exception e) {
                System.out.println("AUDITORIA | aguardando réplicas");
            }
        }
    }

    void executar(Pedido p) throws Exception {
        var r = rede.pedir("Banco", p);

        if (p.acao().equals("login") && r.ok()) {
            sessao = r.texto();
            var respostaNome = rede.pedir("Banco", Pedido.novo("nome", sessao, "", "", 0));

            if (respostaNome.ok()) {
                usuarioLogado = respostaNome.texto();
            }

            System.out.println("\nLogin efetuado com sucesso!");
            System.out.println("Bem-vindo(a), " + usuarioLogado + "!");

        } else {
            System.out.println(r.texto());

            if (p.acao().equals("sair") && r.ok()) {
                sessao = "";
                usuarioLogado = "";
                System.out.println("Você saiu da sua conta.");
            }
        }
    }

    public static void main(String[] a) throws Exception {
        try (Rede rede = Rede.cliente(a.length == 0 ? "auto" : a[0])) {
            new Cliente(rede).rodar();
        }
    }
}
