#!/bin/sh
set -eu
cd "$(dirname "$0")"
cp="banco.jar:lib/jgroups.jar"
case "$(uname -s)" in CYGWIN*|MINGW*|MSYS*) cp="banco.jar;lib/jgroups.jar" ;; esac
hosts=${HOSTS:-auto}
case "${1:-}" in
  servidor) exec java -Djava.net.preferIPv4Stack=true -cp "$cp" banco.Servidor "${2:?informe o nó 1, 2 ou 3}" "$hosts" "${3:-estado/no$2}" ;;
  controle|dados) exec java -Djava.net.preferIPv4Stack=true -cp "$cp" banco.Servidor "$1" "${2:?informe o nó 1, 2 ou 3}" "$hosts" "${3:-estado/no$2}" ;;
  cliente) exec java -Djava.net.preferIPv4Stack=true -cp "$cp" banco.Cliente "$hosts" ;;
  *) echo 'Uso: sh banco.sh controle|dados|servidor 1|2|3 [diretorio] ou sh banco.sh cliente'; exit 2 ;;
esac

