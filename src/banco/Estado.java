package banco;

import static banco.Api.*;
import java.io.Serializable;
import java.math.BigDecimal;
import java.security.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import banco.Api.Pedido;
import banco.Api.Resposta;

import java.util.*;

final class Estado {
    record Evento(UUID id, String tipo, String origem, String destino, String texto, long valor)
            implements Serializable {
    }

    static final class Conta {
        final String nome, senha;
        long saldo = 100000;
        final List<String> extrato = new ArrayList<>(List.of("Abertura +1000.00"));

        Conta(String nome, String senha) {
            this.nome = nome;
            this.senha = senha;
        }
    }

    final Map<String, Conta> contas = new LinkedHashMap<>();
    final Map<String, String> sessoes = new HashMap<>();
    final Map<UUID, Resposta> anteriores = new HashMap<>();
    final Map<String, String> nomes = new HashMap<>();

    final Set<Integer> membros = new TreeSet<>();

    static String chave(String s) {
        return s.strip().toLowerCase(Locale.ROOT);
    }

    static String moeda(long n) {
        return BigDecimal.valueOf(n, 2).toPlainString();
    }

    long total() {
        return contas.values().stream().mapToLong(c -> c.saldo).sum();
    }

    static String hash(String senha, String sal) {
        try {
            var spec = new PBEKeySpec(senha.toCharArray(), sal.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    120000, 256);
            return HexFormat.of()
                    .formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    Evento planejar(Pedido p) {
        String origem = p.sessao(), destino = p.alvo();
        String detalhe = p.texto();
        switch (p.acao()) {
            case "abrir" -> {
                if (destino.isBlank() || detalhe.isBlank())
                    throw new IllegalArgumentException("Informe nome e senha.");
                if (nomes.containsKey(chave(destino)))
                    throw new IllegalArgumentException("Cliente já cadastrado.");
                origem = UUID.randomUUID().toString();
                detalhe = hash(detalhe, origem);
            }
            case "transferir" -> {
                if (!contas.containsKey(origem) || !contas.containsKey(destino))
                    throw new IllegalArgumentException("Conta inexistente.");
                if (destino.equals(origem) || p.valor() <= 0)
                    throw new IllegalArgumentException("Confira destino e valor.");
                if (contas.get(origem).saldo < p.valor())
                    throw new IllegalArgumentException("Saldo insuficiente.");
            }
            case "entrar" -> destino = UUID.randomUUID().toString();
            case "sair" -> {
            }
            default -> throw new IllegalArgumentException("Operação desconhecida.");
        }
        return new Evento(p.id(), p.acao(), origem, destino, detalhe, p.valor());
    }

    void aplicar(Evento e) {
        String resultado;
        switch (e.tipo()) {
            case "abrir" -> {
                contas.put(e.origem(), new Conta(e.destino(), e.texto()));
                nomes.put(chave(e.destino()), e.origem());
                resultado = e.origem();
            }
            case "transferir" -> {
                Conta a = contas.get(e.origem()), b = contas.get(e.destino());
                a.saldo -= e.valor();
                b.saldo += e.valor();
                a.extrato.add("Transferência " + e.id() + " para " + b.nome + " -" + moeda(e.valor()));
                b.extrato.add("Transferência " + e.id() + " de " + a.nome + " +" + moeda(e.valor()));
                resultado = "Transferência concluída.";
            }
            case "entrar" -> {
                sessoes.put(e.destino(), e.origem());
                resultado = e.destino();
            }
            case "sair" -> {
                sessoes.remove(e.origem());
                resultado = "Sessão encerrada.";
            }
            case "membro" -> {
                membros.add(Integer.parseInt(e.origem()));
                resultado = "Réplica " + e.origem() + " adicionada.";
            }
            default -> throw new IllegalStateException(e.tipo());
        }
        anteriores.put(e.id(), Resposta.sim(resultado));
    }

    Resposta ler(Pedido p) {
        Conta c = contas.get(p.sessao());
        return switch (p.acao()) {
            case "auditoria" -> Resposta.sim(contas.size() + " conta(s) | total " + moeda(total()));
            case "validar" -> {
                Conta a = contas.get(p.alvo());
                yield a != null && a.senha.equals(hash(p.texto(), p.alvo())) ? Resposta.sim(p.alvo())
                        : Resposta.nao("Credenciais inválidas.");
            }
            case "saldo" -> Resposta.sim(moeda(c.saldo));
            case "nome" -> Resposta.sim(c.nome);
            case "extrato" -> Resposta.sim(String.join("\n", c.extrato));
            case "buscar" -> {
                String id = nomes.get(chave(p.alvo()));
                yield id == null ? Resposta.nao("Nome não encontrado.") : Resposta.sim(id);
            }
            case "localizar" -> {
                String id = nomes.get(chave(p.alvo()));
                yield id == null
                    ? Resposta.nao("Usuário não encontrado.")
                    : Resposta.sim(id);
            }
            default -> Resposta.nao("Operação inválida.");
        };
    }
}
