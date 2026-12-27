#!/bin/bash
# Builds OWLSHARE.exe on any machine with Go. With an APK as argument, the program carries it for phones that lack the app.
set -e; cd "$(dirname "$0")/../desktop"; rm -rf web; mkdir web; cp ../ui/* web/; [ -n "$1" ] && cp "$1" web/OWLSHARE.apk
$(go env GOPATH)/bin/go-winres make --arch amd64 2>/dev/null || (go install github.com/tc-hib/go-winres@v0.3.3 && $(go env GOPATH)/bin/go-winres make --arch amd64)
gofmt -l . ; mkdir -p ../build; GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w -H windowsgui" -o ../build/${2:-OWLSHARE.exe} .
go build -o ../build/owlshare-linux .; ls -l ../build/${2:-OWLSHARE.exe}
