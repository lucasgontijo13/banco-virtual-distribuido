#!/bin/sh
set -eu
cd "$(dirname "$0")"
rm -rf build/classes
mkdir -p build/classes
javac --release 17 -encoding UTF-8 -cp lib/jgroups.jar -d build/classes src/banco/*.java
jar --create --file banco.jar -C build/classes .

