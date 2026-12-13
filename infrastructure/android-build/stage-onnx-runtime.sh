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
    printf '%s  %s\n' "$sha256" "$1" | sha256sum --check --status >/dev/null 2>&1
}

download_aar() {
    local out="$1"
    local path="com/microsoft/onnxruntime/onnxruntime-android/$version/onnxruntime-android-$version.aar"
    local urls=(
        "https://maven-central.storage-download.googleapis.com/maven2/$path"
        "https://repo1.maven.org/maven2/$path"
        "https://repo.maven.apache.org/maven2/$path"
    )
    local url
    for url in "${urls[@]}"; do
        if curl --fail --silent --show-error --location --retry 3 --retry-delay 2 --retry-all-errors \
            "$url" --output "$out" && verify "$out"; then
            return 0
        fi
        rm -f "$out"
    done
    return 1
}

if [[ ! -f "$artifact" ]] || ! verify "$artifact"; then
    tmp="$(mktemp "$cache/onnxruntime.XXXXXXXX")"
    trap 'rm -f "$tmp"' EXIT
    download_aar "$tmp"
    mv "$tmp" "$artifact"
fi
# Ship only the native C runtime used by Rust.
for abi in "$@"; do
    mkdir -p "$destination/$abi"
    unzip -p "$artifact" "jni/$abi/libonnxruntime.so" > "$destination/$abi/libonnxruntime.so"
done
