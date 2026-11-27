#!/usr/bin/env bash
# Downloads prebuilt TDLib (libtdjson.so) for Android into app/src/main/jniLibs.
set -euo pipefail
VERSION="${1:-v1.8.65}"
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"
curl -fL -o "$tmp/jniLibs.tar.gz" "https://github.com/up9cloud/android-libtdjson/releases/download/$VERSION/jniLibs.tar.gz"
tar xzf "$tmp/jniLibs.tar.gz" -C app/src/main/
rm -rf app/src/main/jniLibs/x86 "$tmp"
echo "TDLib $VERSION installed to app/src/main/jniLibs"
