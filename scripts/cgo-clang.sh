#!/bin/bash
set -euo pipefail
for arg in "$@"; do
    case "$arg" in
        *.cgo2.c) exec /usr/bin/clang "$@" -Wno-unused-parameter ;;
    esac
done
exec /usr/bin/clang "$@"
