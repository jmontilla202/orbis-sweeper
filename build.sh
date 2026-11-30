#!/usr/bin/env bash
# Build, test, and install the Orbis Sweeper study for MotiveWave 7.1.5.
# Requires: Temurin JDK 27 at ~/tools/jdk-27.0.1.1+4 (override with JDK_HOME),
# MotiveWave installed at the default Windows path (WSL mount).
set -euo pipefail
cd "$(dirname "$0")"

JDK="${JDK_HOME:-$HOME/tools/jdk-27.0.1.1+4}/bin"
MW="/mnt/c/Program Files (x86)/MotiveWave"
SDK="$MW/lib/mwave_sdk.jar"
EXT="/mnt/c/Users/Jose A Montilla/MotiveWave Extensions"

rm -rf build/classes build/test-classes
mkdir -p build/classes build/test-classes

# --release 26: runs on MotiveWave's bundled Java 27 runtime, matching existing extensions.
"$JDK/javac" --release 26 -Xlint:-unchecked -cp "$SDK" -d build/classes $(find src -name '*.java')
"$JDK/javac" --release 26 -cp build/classes -d build/test-classes $(find test -name '*.java')
"$JDK/java" -cp build/classes:build/test-classes com.orbis.sweeper.OrbisEngineTest

"$JDK/jar" cf build/orbis-sweeper.jar -C build/classes .
echo "Built build/orbis-sweeper.jar"

if [ -d "$EXT" ]; then
  cp build/orbis-sweeper.jar "$EXT/"
  touch "$EXT/.last_updated"   # triggers MotiveWave extension hot-reload
  echo "Installed to: $EXT/orbis-sweeper.jar"
else
  echo "MotiveWave Extensions folder not found; copy build/orbis-sweeper.jar manually."
fi
