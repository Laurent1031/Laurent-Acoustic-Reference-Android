#!/usr/bin/env bash
# A ZIP-aligned APK can still contain a 4 KiB-only native audio library.
set -euo pipefail
apk=${1:?Provide an APK path}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME or ANDROID_SDK_ROOT}}
"$sdk/build-tools/36.0.0/zipalign" -c -P 16 4 "$apk"
"$sdk/build-tools/36.0.0/apksigner" verify "$apk"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -qq "$apk" 'lib/arm64-v8a/*.so' 'lib/x86_64/*.so' -d "$work"
for abi in arm64-v8a x86_64; do
    test -s "$work/lib/$abi/libacoustic_core.so"
    for library in "$work/lib/$abi/"*.so; do
        segments=$(readelf -lW "$library" | awk '$1 == "LOAD" {print $NF}')
        test -n "$segments"
        for alignment in $segments; do
            if (( alignment < 16384 )); then
                echo "Insufficient segment alignment ($alignment) in $abi/$(basename "$library")" >&2
                exit 1
            fi
        done
    done
    echo "16 KB alignment verified for $abi"
done
