#!/bin/bash
# Builds the SSH engine. Usage: build.sh OUT GOARCH [folder with crypto and sys already there]
# GOARCH "test" runs the tests instead.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$1
ARCH=$2
W=${3:-$(mktemp -d)}
get() { # name, pinned commit
  if [ ! -d "$W/$1" ]; then
    git init -q "$W/$1"
    git -C "$W/$1" fetch -q --depth 1 "https://github.com/golang/$1" "$2"
    git -C "$W/$1" checkout -q FETCH_HEAD
  fi
  test "$(git -C "$W/$1" rev-parse HEAD)" = "$2"
}
get crypto 9fdfd382df7f17deb32950432791f73cc86f1ffd
get sys cbc2f6131de562a16438d9f5b56a35495326bf55

B=$(mktemp -d)   # a fresh copy: the library is patched there; the system cleans it up
mkdir -p "$B/crypto/ssh" "$B/app"
cp "$W"/crypto/go.mod "$W"/crypto/LICENSE "$B/crypto/"
for d in internal blowfish chacha20 chacha20poly1305 cryptobyte curve25519 hkdf nacl salsa20 blake2b sha3; do
  if [ -d "$W/crypto/$d" ]; then cp -r "$W/crypto/$d" "$B/crypto/"; fi
done
cp "$W"/crypto/ssh/*.go "$B/crypto/ssh/"
cp -r "$W/crypto/ssh/internal" "$B/crypto/ssh/"
cp -r "$W/sys" "$B/sys"
python3 "$HERE/../../tools/ssh_patch.py" "$B/crypto" "$HERE/flow.go"
cp "$HERE/main.go" "$HERE/engine_test.go" "$HERE/line_test.go" "$B/app/"
cat > "$B/app/go.mod" <<'E'
module rexssh

go 1.26.0

require (
	golang.org/x/crypto v0.0.0
	golang.org/x/sys v0.0.0
)

replace golang.org/x/crypto => ../crypto

replace golang.org/x/sys => ../sys
E
cd "$B/app"
export GOFLAGS=-mod=mod GOPROXY=off
if [ "$ARCH" = test ]; then
  go vet .
  CGO_ENABLED=1 go test -race -count=1 -v .
else
  CGO_ENABLED=0 GOOS=linux GOARCH=$ARCH go build -trimpath -ldflags "-s -w" -o "$OUT" .
  ls -la "$OUT"
fi
