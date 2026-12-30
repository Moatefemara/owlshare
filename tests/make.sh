#!/bin/bash
# Compiles what the tests run.
cd "$(dirname "$0")/.."; mkdir -p build/core build/jvm
javac -nowarn --release 8 -Xlint:-options -d build/core core/src/com/owlshare/core/*.java 2>&1 | grep -v JAVA_TOOL
javac -nowarn -cp build/core -d build/jvm tests/jvm/*.java 2>&1 | grep -v JAVA_TOOL
(cd desktop && gofmt -w owl cmd && go vet ./owl ./cmd/... && go build -o ../build/gocli ./cmd/cli && go build -o ../build/gofind ./cmd/find)
