#!/bin/bash
# Assert two release APKs are really different editions (v2.7.32
# shipped the standard package as rimeice twice). Usage:
#   verify_release.sh standard.apk rimeice.apk
set -e
for f in "$1" "$2"; do
  echo "== $f"; sha256sum "$f"
  unzip -p "$f" assets/build-manifest.txt
done
a=$(sha256sum "$1"|cut -d' ' -f1); b=$(sha256sum "$2"|cut -d' ' -f1)
[ "$a" != "$b" ] || { echo "FAIL: identical APKs"; exit 1; }
pa=$(unzip -p "$1" assets/build-manifest.txt|head -1)
pb=$(unzip -p "$2" assets/build-manifest.txt|head -1)
[ "$pa" != "$pb" ] || { echo "FAIL: same package in both manifests"; exit 1; }
echo "OK: editions differ ($pa vs $pb)"
