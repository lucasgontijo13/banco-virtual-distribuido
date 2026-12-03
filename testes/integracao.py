"""Teste de falhas com três JVMs em loopback. Executar com o cluster de demonstração parado."""
import os
import pathlib
import subprocess
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
HOSTS = "127.0.0.1,127.0.0.1,127.0.0.1"
FLAGS = getattr(subprocess, "CREATE_NO_WINDOW", 0)
CP = os.pathsep.join(["banco.jar", "lib/jgroups.jar"])
processos = {}
logs = {}

def iniciar(i):
    log = (pasta / f"no{i}.log").open("ab")
    logs[i] = log
    processos[i] = subprocess.Popen(["java", "-cp", CP, "banco.Servidor", str(i), HOSTS,
                                     str(pasta / f"no{i}")], cwd=ROOT, stdout=log, stderr=log, creationflags=FLAGS)

def parar(i):
    proc = processos.pop(i)
    proc.kill()
    proc.wait(timeout=15)
    logs.pop(i).close()

def verificar(fase, tentar=False):
    limite = time.monotonic() + (55 if tentar else 0)
    while True:
        r = subprocess.run(["java", "-cp", CP + os.pathsep + str(pasta), "banco.Verifica",
                            fase, str(pasta / "cenario.properties")], cwd=ROOT, capture_output=True, timeout=50)
        if r.returncode == 0:
            print("OK", fase, flush=True)
            return
        if time.monotonic() >= limite:
            raise RuntimeError(r.stderr.decode(errors="replace"))
        time.sleep(1)

pasta = pathlib.Path(tempfile.mkdtemp(prefix="banco-virtual-"))
print("Evidências:", pasta, flush=True)
try:
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", CP, "-d", str(pasta),
                    "testes/Verifica.java"], cwd=ROOT, check=True)
    iniciar(1)
    time.sleep(5)
    verificar("bloqueado")
    iniciar(2)
    verificar("pronto", True)
    iniciar(3)
    time.sleep(5)
    verificar("inicial")
    tela = subprocess.run(["java","-cp",CP,"banco.Cliente",HOSTS], cwd=ROOT, input=b"3\n0\n",
                          capture_output=True, check=True, timeout=20)
    assert b"2 conta(s) | total 2000.00" in tela.stdout, "rodapé da interface"
    parar(1)
    time.sleep(8)
    verificar("pronto", True)
    verificar("sem_lider")
    iniciar(1)
    time.sleep(6)
    verificar("restaurado")
    assert "sincronizou 1 opera" in (pasta/"no1.log").read_text(errors="replace"), "delta de retorno"
    parar(1)
    # Deixa o disco de 1 atrás dos demais no reinício completo.
    verificar("pronto", True)
    verificar("escrita_extra")
    parar(2)
    parar(3)
    iniciar(1)
    time.sleep(5)
    verificar("bloqueado")
    iniciar(3)
    verificar("pronto", True)
    verificar("reinicio")
    iniciar(2)
    time.sleep(5)
    verificar("reinicio")
finally:
    for i in list(processos):
        parar(i)

