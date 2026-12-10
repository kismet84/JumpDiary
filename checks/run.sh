#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
javac --release 17 -d "$out" app/src/main/java/com/jumpdiary/app/core/*.java checks/CoreChecks.java
java -cp "$out" CoreChecks
