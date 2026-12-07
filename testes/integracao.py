"""Teste de falhas com Controle e Dados em seis JVMs locais. Pare a demonstração antes."""
import argparse
import os
import pathlib
import subprocess
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
HOSTS = "127.0.0.1,127.0.0.1,127.0.0.1"
FLAGS = getattr(subprocess, "CREATE_NO_WINDOW", 0)
CP = os.pathsep.join(["banco.jar", "lib/jgroups.jar"])
JAVA = ["java", "-Djava.net.preferIPv4Stack=true"]
processos = {}
logs = {}

def iniciar(camada, i):
    chave = (camada, i)
    log = (pasta / f"{camada}{i}.log").open("ab")
    logs[chave] = log
    processos[chave] = subprocess.Popen(JAVA + ["-cp", CP, "banco.Servidor", camada, str(i), HOSTS,
                                     str(pasta / f"no{i}")], cwd=ROOT, stdout=log, stderr=log, creationflags=FLAGS)

def parar(camada, i):
    chave = (camada, i)
    proc = processos.pop(chave)
    proc.kill()
    proc.wait(timeout=15)
    logs.pop(chave).close()

def aguardar_log(camada, i, trecho):
    arquivo = pasta / f"{camada}{i}.log"
    limite = time.monotonic() + 45
    while time.monotonic() < limite:
        if trecho in arquivo.read_text(errors="replace"):
            return
        time.sleep(0.25)
    raise AssertionError(f"Ausente em {arquivo}: {trecho}")

def verificar(fase, tentar=False, timeout=50):
    limite = time.monotonic() + (55 if tentar else 0)
    while True:
        r = subprocess.run(JAVA + ["-cp", CP + os.pathsep + str(pasta), "banco.Verifica",
                            fase, str(pasta / "cenario.properties"), HOSTS], cwd=ROOT, capture_output=True, timeout=timeout)
        if r.returncode == 0:
            if r.stdout:
                print(r.stdout.decode(errors="replace").strip(), flush=True)
            print("OK", fase, flush=True)
            return
        if time.monotonic() >= limite:
            raise RuntimeError(r.stderr.decode(errors="replace"))
        time.sleep(1)

parser = argparse.ArgumentParser()
parser.add_argument("--automatico", action="store_true", help="Descobre servidores e gateway por multicast")
parser.add_argument("--concorrencia", action="store_true", help="Executa 100 rodadas simultâneas de B e C para A")
args = parser.parse_args()
if args.automatico:
    HOSTS = "auto"
pasta = pathlib.Path(tempfile.mkdtemp(prefix="banco-virtual-"))
print("Evidências:", pasta, flush=True)
try:
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", CP, "-d", str(pasta),
                    "testes/Verifica.java"], cwd=ROOT, check=True)
    for i in (1, 2, 3):
        iniciar("controle", i)
        aguardar_log("controle", i, "Controle composi")
    aguardar_log("controle", 1, "[Controle-1, Controle-2, Controle-3]")
    assert not list(pasta.glob("no*/Dados.bin"))
    verificar("bloqueado")
    iniciar("dados", 1)
    aguardar_log("dados", 1, "Dados composi")
    verificar("bloqueado")
    iniciar("dados", 2)
    verificar("pronto", True)
    iniciar("dados", 3)
    aguardar_log("dados", 1, "[Dados-1, Dados-2, Dados-3]")
    if args.concorrencia:
        verificar("pronto", True)
        verificar("concorrencia", timeout=600)
        raise SystemExit(0)
    verificar("inicial")
    cliente = JAVA + ["-cp", CP, "banco.Cliente"]
    if not args.automatico:
        cliente.append(HOSTS)
    tela = subprocess.run(cliente, cwd=ROOT, input=b"3\n0\n",
                          capture_output=True, check=True, timeout=20)
    assert b"2 conta(s) | total 2000.00" in tela.stdout, "rodapé da interface"
    def composicoes(camada):
        return [linha for linha in (pasta / f"{camada}2.log").read_bytes().splitlines()
                if linha.startswith(camada.capitalize().encode() + b" composi")]
    controle_antes = composicoes("controle")
    parar("dados", 1)
    aguardar_log("dados", 2, "[Dados-2, Dados-3]")
    verificar("pronto", True)
    verificar("sem_lider")
    iniciar("dados", 1)
    aguardar_log("dados", 1, "sincronizou 1 opera")
    verificar("restaurado")
    assert composicoes("controle") == controle_antes, "Controle mudou durante queda de Dados"
    print("OK queda isolada de Dados e retorno por delta", flush=True)
    dados_antes = composicoes("dados")
    parar("controle", 1)
    aguardar_log("controle", 2, "[Controle-2, Controle-3]")
    verificar("restaurado", True)
    assert composicoes("dados") == dados_antes, "Dados mudou durante queda de Controle"
    print("OK queda isolada de Controle, sessão preservada", flush=True)
    parar("dados", 1)
    # Deixa o disco de 1 atrás dos demais no reinício completo.
    verificar("pronto", True)
    verificar("escrita_extra")
    for chave in list(processos):
        parar(*chave)
    iniciar("controle", 1)
    iniciar("dados", 1)
    aguardar_log("dados", 1, "Dados composi")
    verificar("bloqueado")
    iniciar("controle", 3)
    iniciar("dados", 3)
    verificar("pronto", True)
    verificar("reinicio")
    iniciar("controle", 2)
    iniciar("dados", 2)
    verificar("reinicio")
finally:
    for chave in list(processos):
        parar(*chave)

