#!/bin/sh
set -eu
cd "$(dirname "$0")"
cp="banco.jar:lib/jgroups.jar"
case "$(uname -s)" in CYGWIN*|MINGW*|MSYS*) cp="banco.jar;lib/jgroups.jar" ;; esac
placa=""
if [ -n "${BANCO_INTERFACE:-}" ]; then placa="-Dbanco.interface=$BANCO_INTERFACE"; fi
case "${1:-}" in
  servidor) exec java -Djava.net.preferIPv4Stack=true $placa -cp "$cp" banco.Servidor "${2:?informe o número do nó (1, 2, 3, 4...)}" "${3:-estado/no$2}" ;;
  controle|dados) exec java -Djava.net.preferIPv4Stack=true $placa -cp "$cp" banco.Servidor "$1" "${2:?informe o número do nó (1, 2, 3, 4...)}" "${3:-estado/no$2}" ;;
  cliente) exec java -Djava.net.preferIPv4Stack=true -cp "$cp" banco.Cliente ;;
  *) echo 'Uso: sh banco.sh controle|dados|servidor N [diretorio] (N = 1, 2, 3, 4...) ou sh banco.sh cliente'; exit 2 ;;
esac
