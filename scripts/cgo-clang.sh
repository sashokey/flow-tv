#!/bin/bash
set -euo pipefail
for arg in "$@"; do
    case "${arg}" in
        *.m)
            . "$(dirname "$0")/native-warnings.sh"
            exec /usr/bin/clang "$@" "${native_warnings[@]}" -Wimplicit-retain-self -Warc-repeated-use-of-weak
            ;;
        *.cgo2.c) exec /usr/bin/clang "$@" -Wno-unused-parameter ;;
        *) continue ;;
    esac
done
exec /usr/bin/clang "$@"
