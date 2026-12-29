#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
kotlin=$(realpath "$1"); output=$(realpath -m "$2")
[ ! -e "$output" ] || { echo "Output exists" >&2; exit 2; }
mapfile -d '' sources < <(find "$repo/tools/FastWWF/src/main/kotlin" -name '*.kt' -print0)
java -Xmx2g -cp "$kotlin/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$kotlin/kotlin-stdlib.jar" -jvm-target 17 -d "$output" "${sources[@]}" "$repo/tools/toolkit-api/src/main/kotlin/studio/sysrv/wearos/toolkit/ManifestProfiles.kt" "$repo/scripts/VisualProfile.kt"
