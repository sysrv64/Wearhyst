#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

# The formatter is a contributor tool only; no runtime dependency is added.
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version=0.64
digest=5b3d5286fd2defcc7dc8e28c21ddf156cc6b2d8682bdcd929ce4333e7a6201f2
jar="${KTFMT_JAR:-${XDG_CACHE_HOME:-$HOME/.cache}/wearhyst/ktfmt-$version.jar}"
mode="${1:---check}"
if [[ "$mode" != --check && "$mode" != --write ]] || (( $# > 1 )); then
    echo "Usage: $0 [--check|--write] (KTFMT_JAR may point at the pinned jar)" >&2
    exit 64
fi
if [[ ! -f "$jar" ]]; then
    echo "Download ktfmt $version (with dependencies) from Maven Central to $jar:" >&2
    echo "https://repo.maven.apache.org/maven2/com/facebook/ktfmt/$version/ktfmt-$version-with-dependencies.jar" >&2
    echo "Expected SHA-256: $digest" >&2
    exit 64
fi
actual="$(sha256sum "$jar" | awk '{print $1}')"
if [[ "$actual" != "$digest" ]]; then
    echo "Refusing unexpected formatter digest (expected ktfmt $version)." >&2
    exit 65
fi

cd "$repo"
mapfile -d '' -t files < <(
    find tools/Awa tools/FastWWF tools/Verity -type f -name '*.kt' -path '*/src/*' -print0
    printf '%s\0' watch/src/main/kotlin/studio/sysrv/wearhyst/Bridge.kt
)
args=(--kotlinlang-style --do-not-remove-unused-imports)
if [[ "$mode" == --check ]]; then
    args+=(--dry-run --set-exit-if-changed)
fi
java -jar "$jar" "${args[@]}" "${files[@]}"
# Some long chains need a second pass to settle after wrapping. Bound that retry
# and require a clean final check, instead of silently leaving formatting drift.
if [[ "$mode" == --write ]]; then
    check_args=(--kotlinlang-style --do-not-remove-unused-imports --dry-run --set-exit-if-changed)
    if ! java -jar "$jar" "${check_args[@]}" "${files[@]}"; then
        java -jar "$jar" "${args[@]}" "${files[@]}"
        java -jar "$jar" "${check_args[@]}" "${files[@]}"
    fi
fi
