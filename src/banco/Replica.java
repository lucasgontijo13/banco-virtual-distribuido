package banco;

import static banco.Api.*;
import static banco.Estado.Evento;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import org.jgroups.*;
import org.jgroups.blocks.*;

/** Um diário independente por camada. A posição no diário define a ordem total. */
final class Replica implements Receiver {
    record Aceite(long epoca, int pos, Evento evento) implements Serializable {}
    record Disco(long promessa, ArrayList<Evento> log, Aceite pendente) implements Serializable {}
    record Status(long promessa, int tamanho, Aceite pendente) implements Serializable {}
    record Pacote(String tipo, long epoca, int pos, Object valor) implements Serializable {}
    record Par(UUID dono, String primeira, String segunda) implements Serializable {
        static Par de(Pedido p) {
            return p.sessao().compareTo(p.alvo()) <= 0 ? new Par(p.id(),p.sessao(),p.alvo()) : new Par(p.id(),p.alvo(),p.sessao());
        }
    }
    final Map<String,UUID> bloqueios = new HashMap<>();
    final Estado estado = new Estado();
    final String camada;
    final int slot;
    final Path arquivo;
    final JChannel canal;
    final MessageDispatcher grupo;
    // Um único dono eleito para a seção crítica inteira (ambas as contas).
    final ReentrantLock trava = new ReentrantLock(true);
    Disco disco;
    volatile View preparada;
    long epoca;
    int proximaLeitura;

    Replica(String camada, int slot, Path pasta, String ip, int porta, String sementes) throws Exception {
        this.camada = camada; this.slot = slot;
        Files.createDirectories(pasta);
        arquivo = pasta.resolve(camada + ".bin");
        if (Files.exists(arquivo)) {
            try (var in = new ObjectInputStream(Files.newInputStream(arquivo))) { disco = (Disco) in.readObject(); }
        } else disco = new Disco(0, new ArrayList<>(), null);
        disco.log().forEach(estado::aplicar);
        System.setProperty("banco.ip", ip);
        System.setProperty("banco.porta", Integer.toString(porta));
        System.setProperty("banco.sementes", sementes);
        canal = new JChannel("config/banco.xml").name(camada + "-" + slot);
        grupo = new MessageDispatcher(canal, msg -> receber(msg.getObject())).setReceiver(this);
        canal.connect("BancoVirtual-B-" + camada);
    }
    public void viewAccepted(View v) {
        preparada = null;
        System.out.println(camada + " composição " + v);
    }
    boolean lider() { return canal.getAddress().equals(canal.getView().getCoord()); }
    synchronized void salvar(Disco novo) throws IOException {
        Path tmp = arquivo.resolveSibling(arquivo.getFileName() + ".tmp");
        try (var stream = new FileOutputStream(tmp.toFile()); var out = new ObjectOutputStream(stream)) {
            out.writeObject(novo); out.flush(); stream.getFD().sync();
        }
        Files.move(tmp, arquivo, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        disco = novo;
    }
    synchronized Object receber(Pacote p) throws Exception {
        var log = disco.log();
        switch (p.tipo()) {
            case "status": return new Status(disco.promessa(), log.size(), disco.pendente());
            case "delta": return new ArrayList<>(log.subList(p.pos(), log.size()));
            case "prometer":
                if (p.epoca() <= disco.promessa()) throw new IOException("Época superada");
                salvar(new Disco(p.epoca(), log, disco.pendente()));
                bloqueios.clear();
                return new Status(disco.promessa(), log.size(), disco.pendente());
        }
        if (p.epoca() != disco.promessa()) throw new IOException("Coordenação mudou");
        if (p.valor() instanceof Par par) {
            if (p.tipo().equals("travar")) {
                for (String id : List.of(par.primeira(),par.segunda())) {
                    UUID dono = bloqueios.get(id);
                    if (dono != null && !dono.equals(par.dono())) throw new IOException("Conta ocupada");
                }
                bloqueios.put(par.primeira(),par.dono());
                bloqueios.put(par.segunda(),par.dono());
            } else if (p.tipo().equals("liberar")) {
                bloqueios.remove(par.primeira(),par.dono());
                bloqueios.remove(par.segunda(),par.dono());
            } else throw new IOException("Operação de trava inválida");
            return true;
        }
        if (p.tipo().equals("ler")) {
            if (p.pos() != log.size()) throw new IOException("Réplica em recuperação");
            return estado.ler((Pedido)p.valor());
        }
        if (p.tipo().equals("sincronizar")) {
            if (log.size() != p.pos()) throw new IOException("Base do delta mudou");
            @SuppressWarnings("unchecked") var delta = (List<Evento>) p.valor();
            var copia = new ArrayList<>(log); copia.addAll(delta);
            var pendente = disco.pendente();
            if (pendente != null && pendente.pos() < copia.size()) pendente = null;
            salvar(new Disco(p.epoca(), copia, pendente)); delta.forEach(estado::aplicar);
            System.out.println(camada + " sincronizou " + delta.size() + " operação(ões) desde " + p.pos());
            return true;
        }
        Evento e = (Evento)p.valor();
        if (p.pos() != log.size()) throw new IOException("Posição inesperada");
        if (p.tipo().equals("aceitar")) {
            var anterior = disco.pendente();
            if (anterior != null && anterior.epoca() == p.epoca() && !anterior.evento().equals(e))
                throw new IOException("Conflito de proposta");
            salvar(new Disco(p.epoca(), log, new Aceite(p.epoca(), p.pos(), e)));
        } else if (p.tipo().equals("confirmar")) {
            if (disco.pendente() == null || !disco.pendente().evento().equals(e)) throw new IOException("Aceite ausente");
            var copia = new ArrayList<>(log); copia.add(e);
            salvar(new Disco(p.epoca(), copia, null)); estado.aplicar(e);
            if (camada.equals("Dados")) System.out.println("AUDITORIA " + canal.getName() + " total " + Estado.moeda(estado.total()));
        } else throw new IOException("Mensagem desconhecida");
        return true;
    }
    void verificar(View v) throws IOException {
        if (v == null || !v.equals(canal.getView()) || !lider() || v.size() < 2)
            throw new IOException("Aguardando coordenador e maioria de 2 dos 3 nós");
        boolean[] vistos = new boolean[3];
        for (Address a : v.getMembers()) {
            int i = Integer.parseInt(a.toString().replace(camada + "-", "")) - 1;
            if (i < 0 || i >= 3 || vistos[i]) throw new IOException("Identidade de réplica inválida");
            vistos[i] = true;
        }
    }
    Map<Address,Object> todos(View v, Pacote p) throws Exception {
        verificar(v);
        var respostas = grupo.castMessage(null, new ObjectMessage(null, p), new RequestOptions(ResponseMode.GET_ALL, 6000));
        var valores = new HashMap<Address,Object>();
        for (Address a : v.getMembers()) {
            var r = respostas.get(a);
            if (r == null || !r.wasReceived() || r.hasException()) throw new IOException("Sem confirmação de " + a, r == null ? null : r.getException());
            valores.put(a, r.getValue());
        }
        verificar(v);
        return valores;
    }
    Object um(Address a, Pacote p) throws Exception {
        return grupo.sendMessage(new ObjectMessage(a,p), new RequestOptions(ResponseMode.GET_ALL, 6000));
    }
    void preparar(View v) throws Exception {
        verificar(v);
        if (v.equals(preparada)) return;
        var atuais = todos(v, new Pacote("status",0,0,null));
        long maior = atuais.values().stream().map(Status.class::cast).mapToLong(Status::promessa).max().orElseThrow();
        epoca = (maior / 4 + 1) * 4 + slot;
        var dados = todos(v, new Pacote("prometer",epoca,0,null));
        var melhor = Collections.max(dados.entrySet(), Comparator.comparingInt(x -> ((Status)x.getValue()).tamanho()));
        int fim = ((Status)melhor.getValue()).tamanho();
        Aceite recuperar = null;
        for (var item : dados.entrySet()) {
            Status s = (Status)item.getValue();
            if (s.tamanho() < fim) {
                Object delta = um(melhor.getKey(), new Pacote("delta",epoca,s.tamanho(),null));
                um(item.getKey(), new Pacote("sincronizar",epoca,s.tamanho(),delta));
            }
            Aceite a = s.pendente();
            if (a != null && a.pos() == fim && (recuperar == null || a.epoca() > recuperar.epoca())) recuperar = a;
        }
        if (recuperar != null) replicar(v, fim, recuperar.evento());
        verificar(v); preparada = v;
    }
    void replicar(View v, int pos, Evento e) throws Exception {
        todos(v,new Pacote("aceitar",epoca,pos,e));
        todos(v,new Pacote("confirmar",epoca,pos,e));
    }
    Resposta operar(Pedido p, boolean escrita) throws Exception {
        trava.lock();
        try {
            View v = canal.getView(); preparar(v);
            if (!escrita) {
                int tamanho;
                synchronized(this) { tamanho = disco.log().size(); }
                Address leitor = v.getMembers().get(Math.floorMod(proximaLeitura++, v.size()));
                Resposta resultado = (Resposta)um(leitor, new Pacote("ler",epoca,tamanho,p));
                verificar(v);
                return resultado;
            }
            Evento e; int pos;
            synchronized(this) {
                Resposta anterior = estado.anteriores.get(p.id());
                if (anterior != null) return anterior;
                e = estado.planejar(p); pos = disco.log().size();
            }
            Par par = p.acao().equals("transferir") ? Par.de(p) : null;
            if (par != null) todos(v,new Pacote("travar",epoca,pos,par));
            replicar(v,pos,e);
            if (par != null) todos(v,new Pacote("liberar",epoca,pos,par));
            synchronized(this) { return estado.anteriores.get(p.id()); }
        } catch (IllegalArgumentException e) { return Resposta.nao(e.getMessage()); }
        catch (Exception e) { preparada = null; throw e; }
        finally { trava.unlock(); }
    }
    void manter() throws Exception {
        if (!lider() || preparada != null || canal.getView().size() < 2 || !trava.tryLock()) return;
        try { preparar(canal.getView()); } finally { trava.unlock(); }
    }
}
