#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
base=$(realpath "$1") # wearos-catalogue/Wear-Collection-Source
out=$(realpath -m "$2") # must be new
compiler=$(realpath "$3") # directory of pinned Kotlin 2.5 compiler/stdlib/support jars
validator=$(realpath "$4") # Google WFF validator jar
[ ! -e "$out" ] || { echo "Output exists" >&2; exit 2; }
mkdir -p "$out"
mapfile -d '' sources < <(find "$repo/tools/FastWWF/src/main/kotlin" -name '*.kt' -print0)
java -Xmx2g -cp "$compiler/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$compiler/kotlin-stdlib.jar" -jvm-target 17 -d "$out/compiler.jar" "${sources[@]}" "$repo/scripts/Matrix.kt"
java -Xmx1g -cp "$out/compiler.jar:$compiler/kotlin-stdlib.jar" MatrixKt "$base" "$out" "$base"
constraints="$base/../publisher/runtime-constraints.json"
extra=()
if [[ -f "$constraints" ]];then extra=(--runtime-constraints "$constraints");fi
python3 "$repo/scripts/verify-profiles.py" "$out" "$validator" "$out/compatibility.json" "${extra[@]}"
