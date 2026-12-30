#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../app/src/main/cpp"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
for test in mpm strobe; do
    "${CXX:-c++}" -std=c++20 -O2 -I. test/"${test}_bench.cpp" mpm_detector.cpp -o "$work/$test"
    "$work/$test"
done
