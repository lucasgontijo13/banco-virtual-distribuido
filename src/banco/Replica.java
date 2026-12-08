package banco;

import static banco.Api.*;
import static banco.Estado.Evento;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import org.jgroups.*;
import org.jgroups.blocks.*;

final class Replica implements Receiver {
    record Registro(long mandato, Evento evento) implements Serializable {}

    record Disco(long mandato, ArrayList<Registro> log) implements Serializable {}

    record Resumo(long mandato, long ultimoMandato, ArrayList<UUID> ids) implements Serializable {}

    record Pacote(String tipo, long mandato, int pos, Object valor) implements Serializable {}

    record Par(UUID dono, String primeira, String segunda) implements Serializable {
        static Par de(Pedido p) {
            if (p.sessao().compareTo(p.alvo()) <= 0)
                return new Par(p.id(), p.sessao(), p.alvo());
            return new Par(p.id(), p.alvo(), p.sessao());
        }
    }

    static final int MINIMO = Math.max(2, Integer.getInteger("banco.minimo", 2));

    final String camada;
    final int slot;
    final Path arquivo;
    final JChannel canal;
    final MessageDispatcher grupo;

    final Map<String, UUID> bloqueios = new HashMap<>();

    final ReentrantLock trava = new ReentrantLock(true);
    Estado estado = new Estado();
    Disco disco;

    volatile View preparada;
    int proximaLeitura;
    int aplicados;

    Replica(String camada, int slot, Path pasta, Rede rede) throws Exception {
        this.camada = camada;
        this.slot = slot;
        Files.createDirectories(pasta);
        arquivo = pasta.resolve(camada + ".bin");
        disco = carregar();
        for (Registro r : disco.log())
            estado.aplicar(r.evento());
        aplicados = disco.log().size();
        canal = rede.canal(camada, slot).name(camada + "-" + slot);
        grupo = new MessageDispatcher(canal, msg -> receber(msg.getObject())).setReceiver(this);
        canal.connect("BancoVirtual-B-" + camada);
    }

    private Disco carregar() throws IOException {
        if (!Files.exists(arquivo))
            return new Disco(0, new ArrayList<>());
        try (var in = new ObjectInputStream(Files.newInputStream(arquivo))) {
            Disco lido = (Disco) in.readObject();
            for (Object item : lido.log())
                if (!(item instanceof Registro))
                    throw new InvalidClassException("diário em formato antigo");
            return lido;
        } catch (ClassNotFoundException | ClassCastException | InvalidClassException ex) {
            Path antigo = arquivo.resolveSibling(arquivo.getFileName() + ".antigo");
            Files.move(arquivo, antigo, StandardCopyOption.REPLACE_EXISTING);
            System.out.println(camada + ": arquivo de versão anterior movido para " + antigo);
            return new Disco(0, new ArrayList<>());
        }
    }

    public void viewAccepted(View v) {
        preparada = null;
        System.out.println(camada + " composição " + v);
    }

    boolean lider() {
        return canal.getAddress().equals(canal.getView().getCoord());
    }

    synchronized void salvar(Disco novo) throws IOException {
        Path tmp = arquivo.resolveSibling(arquivo.getFileName() + ".tmp");
        try (var stream = new FileOutputStream(tmp.toFile()); var out = new ObjectOutputStream(stream)) {
            out.writeObject(novo);
            out.flush();
            stream.getFD().sync();
        }
        Files.move(tmp, arquivo, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        disco = novo;
    }

    synchronized Object receber(Pacote p) throws Exception {
        var log = disco.log();
        switch (p.tipo()) {
            case "resumo": {
                var ids = new ArrayList<UUID>();
                for (Registro r : log)
                    ids.add(r.evento().id());
                long ultimo = log.isEmpty() ? 0 : log.get(log.size() - 1).mandato();
                return new Resumo(disco.mandato(), ultimo, ids);
            }
            case "trecho":
                return new ArrayList<>(log.subList(p.pos(), log.size()));
            case "copiar":
                return copiar(p);
        }

        if (p.mandato() != disco.mandato())
            throw new IOException("Mensagem de um primário antigo");
        switch (p.tipo()) {
            case "travar": {
                Par par = (Par) p.valor();
                for (String conta : List.of(par.primeira(), par.segunda())) {
                    UUID dono = bloqueios.get(conta);
                    if (dono != null && !dono.equals(par.dono()))
                        throw new IOException("Conta ocupada");
                }
                bloqueios.put(par.primeira(), par.dono());
                bloqueios.put(par.segunda(), par.dono());
                return true;
            }
            case "liberar": {
                Par par = (Par) p.valor();
                bloqueios.remove(par.primeira(), par.dono());
                bloqueios.remove(par.segunda(), par.dono());
                return true;
            }
            case "ler":
                if (p.pos() != log.size() || aplicados != log.size())
                    throw new IOException("Réplica desatualizada");
                return estado.ler((Pedido) p.valor());
            case "gravar": {
                if (p.pos() != log.size())
                    throw new IOException("Posição inesperada no diário");
                var novo = new ArrayList<>(log);
                novo.add((Registro) p.valor());
                salvar(new Disco(disco.mandato(), novo));
                return true;
            }
            case "aplicar": {
                if (p.pos() >= log.size())
                    throw new IOException("Operação ainda não gravada");
                while (aplicados <= p.pos())
                    estado.aplicar(log.get(aplicados++).evento());
                if (camada.equals("Dados"))
                    System.out.println("AUDITORIA " + canal.getName() + " total " + Estado.moeda(estado.total()));
                return true;
            }
            default:
                throw new IOException("Mensagem desconhecida: " + p.tipo());
        }
    }

    private Object copiar(Pacote p) throws IOException {
        if (p.mandato() < disco.mandato())
            throw new IOException("Mensagem de um primário antigo");
        var log = disco.log();
        @SuppressWarnings("unchecked")
        var faltam = (List<Registro>) p.valor();
        boolean descartou = p.pos() < log.size();
        var novo = new ArrayList<>(log.subList(0, p.pos()));
        novo.addAll(faltam);
        salvar(new Disco(p.mandato(), novo));
        if (descartou) {
            estado = new Estado();
            aplicados = 0;
        }
        while (aplicados < novo.size())
            estado.aplicar(novo.get(aplicados++).evento());
        bloqueios.clear();
        if (!faltam.isEmpty() || descartou)
            System.out.println(camada + " sincronizou " + faltam.size() + " operação(ões) desde " + p.pos());
        return true;
    }

    TreeSet<Integer> verificar(View v) throws IOException {
        if (v == null || !v.equals(canal.getView()) || !lider() || v.size() < MINIMO)
            throw new IOException("Aguardando coordenador e pelo menos " + MINIMO + " réplicas online");
        var presentes = new TreeSet<Integer>();
        for (Address a : v.getMembers()) {
            String nome = a.toString();
            int n;
            try {
                n = Integer.parseInt(nome.substring(camada.length() + 1));
            } catch (RuntimeException ex) {
                n = -1;
            }
            if (!nome.startsWith(camada + "-") || n < 1 || n > Rede.MAIOR_NO || !presentes.add(n))
                throw new IOException("Identidade de réplica inválida: " + a);
        }
        return presentes;
    }

    void exigirMaioria(Set<Integer> presentes) throws IOException {
        Set<Integer> conhecidos;
        synchronized (this) {
            conhecidos = new TreeSet<>(estado.membros);
        }
        if (conhecidos.isEmpty())
            return;
        long ativos = conhecidos.stream().filter(presentes::contains).count();
        int maioria = conhecidos.size() / 2 + 1;
        if (ativos < maioria)
            throw new IOException("Aguardando maioria: " + ativos + " de " + conhecidos.size()
                    + " réplicas conhecidas online (necessário " + maioria + ")");
    }

    Map<Address, Object> todos(View v, Pacote p) throws Exception {
        verificar(v);
        var respostas = grupo.castMessage(null, new ObjectMessage(null, p),
                new RequestOptions(ResponseMode.GET_ALL, 6000));
        var valores = new HashMap<Address, Object>();
        for (Address a : v.getMembers()) {
            var r = respostas.get(a);
            if (r == null || !r.wasReceived() || r.hasException())
                throw new IOException("Sem confirmação de " + a, r == null ? null : r.getException());
            valores.put(a, r.getValue());
        }
        verificar(v);
        return valores;
    }

    Object um(Address a, Pacote p) throws Exception {
        return grupo.sendMessage(new ObjectMessage(a, p), new RequestOptions(ResponseMode.GET_ALL, 6000));
    }

    static int emComum(List<UUID> a, List<UUID> b) {
        int i = 0;
        while (i < a.size() && i < b.size() && a.get(i).equals(b.get(i)))
            i++;
        return i;
    }

    void sincronizaEstadoDaReplica(View v) throws Exception {
        var online = verificar(v);
        if (v.equals(preparada))
            return;

        Map<Address, Object> resumos = todos(v, new Pacote("resumo", 0, 0, null));

        boolean vazio = resumos.values().stream().allMatch(r -> ((Resumo) r).ids().isEmpty());
        if (vazio && !online.contains(1))
            throw new IOException("Réplicas sem histórico: aguardando a réplica 1 para criar o banco");

        Address melhor = null;
        Resumo referencia = null;
        long mandatoNovo = 0;
        for (var item : resumos.entrySet()) {
            Resumo r = (Resumo) item.getValue();
            mandatoNovo = Math.max(mandatoNovo, r.mandato());
            if (referencia == null || r.ultimoMandato() > referencia.ultimoMandato()
                    || (r.ultimoMandato() == referencia.ultimoMandato() && r.ids().size() > referencia.ids().size())) {
                melhor = item.getKey();
                referencia = r;
            }
        }
        mandatoNovo++;

        int menor = referencia.ids().size();
        for (Object r : resumos.values())
            menor = Math.min(menor, emComum(((Resumo) r).ids(), referencia.ids()));
        @SuppressWarnings("unchecked")
        List<Registro> faltantes = menor == referencia.ids().size() ? List.of()
                : (List<Registro>) um(melhor, new Pacote("trecho", 0, menor, null));

        for (var item : resumos.entrySet()) {
            int comum = emComum(((Resumo) item.getValue()).ids(), referencia.ids());
            var parte = new ArrayList<>(faltantes.subList(comum - menor, faltantes.size()));
            um(item.getKey(), new Pacote("copiar", mandatoNovo, comum, parte));
        }

        var presentes = verificar(v);
        exigirMaioria(presentes);

        for (int n : presentes) {
            int pos;
            synchronized (this) {
                if (estado.membros.contains(n))
                    continue;
                pos = disco.log().size();
            }
            replicar(v, pos, new Evento(UUID.randomUUID(), "membro", Integer.toString(n), "", "", 0));
            System.out.println(camada + " adicionou a réplica " + n + " ao grupo");
        }
        verificar(v);
        preparada = v;
        synchronized (this) {
            System.out.println(camada + " pronta: " + presentes.size() + " online de " + estado.membros.size()
                    + " conhecidas " + estado.membros + ", maioria " + (estado.membros.size() / 2 + 1));
        }
    }

    void replicar(View v, int pos, Evento e) throws Exception {
        long mandato = disco.mandato();
        todos(v, new Pacote("gravar", mandato, pos, new Registro(mandato, e)));
        todos(v, new Pacote("aplicar", mandato, pos, null));
    }

    void lockContas(View v, Par par) throws Exception {
        todos(v, new Pacote("travar", disco.mandato(), 0, par));
    }

    void unlockContas(View v, Par par) {
        try {
            todos(v, new Pacote("liberar", disco.mandato(), 0, par));
        } catch (Exception ex) {
        }
    }

    Resposta operar(Pedido p, boolean escrita) throws Exception {
        trava.lock();
        try {
            View v = canal.getView();
            sincronizaEstadoDaReplica(v);
            if (!escrita) {
                int tamanho;
                synchronized (this) {
                    tamanho = disco.log().size();
                }
                Address leitor = v.getMembers().get(Math.floorMod(proximaLeitura++, v.size()));
                Resposta resultado = (Resposta) um(leitor, new Pacote("ler", disco.mandato(), tamanho, p));
                verificar(v);
                return resultado;
            }
            synchronized (this) {
                Resposta anterior = estado.anteriores.get(p.id());
                if (anterior != null)
                    return anterior;
            }
            Par par = p.acao().equals("transferir") ? Par.de(p) : null;
            if (par != null)
                lockContas(v, par);
            try {
                Evento e;
                int pos;
                synchronized (this) {
                    e = estado.planejar(p);
                    pos = disco.log().size();
                }
                replicar(v, pos, e);
            } finally {
                if (par != null)
                    unlockContas(v, par);
            }
            synchronized (this) {
                return estado.anteriores.get(p.id());
            }
        } catch (IllegalArgumentException e) {
            return Resposta.nao(e.getMessage());
        } catch (Exception e) {
            preparada = null;
            throw e;
        } finally {
            trava.unlock();
        }
    }

    void manter() throws Exception {
        if (!lider() || preparada != null || canal.getView().size() < MINIMO || !trava.tryLock())
            return;
        try {
            sincronizaEstadoDaReplica(canal.getView());
        } finally {
            trava.unlock();
        }
    }
}
