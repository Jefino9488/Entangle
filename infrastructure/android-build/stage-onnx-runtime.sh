#!/usr/bin/env bash
set -euo pipefail

version=1.24.3
sha256=67397e4a970e75617f765d2015ceaf911917e1d822276cfb5792744e8085cbce
cache="${XDG_CACHE_HOME:-$HOME/.cache}/entangle/onnxruntime"
artifact="$cache/onnxruntime-android-$version.aar"
destination="$1"
shift
mkdir -p "$cache"

verify() {
    printf '%s  %s\n' "$sha256" "$1" | sha256sum --check --status
}
if ! verify "$artifact" 2>/dev/null; then
    tmp="$(mktemp "$cache/onnxruntime.XXXXXXXX")"
    trap 'rm -f "$tmp"' EXIT
    curl --fail --silent --show-error --location --retry 2 \
        "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/$version/onnxruntime-android-$version.aar" \
        --output "$tmp"
    verify "$tmp"
    mv "$tmp" "$artifact"
fi
# Ship only the native C runtime used by Rust.
for abi in "$@"; do
    mkdir -p "$destination/$abi"
    unzip -p "$artifact" "jni/$abi/libonnxruntime.so" > "$destination/$abi/libonnxruntime.so"
done
