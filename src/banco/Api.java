package banco;

import java.io.Serializable;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.UUID;

public interface Api extends Remote {
    record Pedido(UUID id, String acao, String sessao, String alvo, String texto, long valor)
            implements Serializable {
        static Pedido novo(String acao, String sessao, String alvo, String texto, long valor) {
            return new Pedido(UUID.randomUUID(), acao, sessao, alvo, texto, valor);
        }

        Pedido como(String op, String origem, String detalhe) {
            return new Pedido(id, op, origem, alvo, detalhe, valor);
        }
    }

    record Resposta(boolean ok, String texto) implements Serializable {
        static Resposta sim(String texto) {
            return new Resposta(true, texto);
        }

        static Resposta nao(String texto) {
            return new Resposta(false, texto);
        }
    }

    Resposta executar(Pedido pedido) throws RemoteException;
}
