#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
tools=$(cd "$here/.." && pwd)
repo=$(cd "$tools/.." && pwd)
K="${VERITY_KOTLIN_DIR:-}"
if [[ -z "$K" || ! -f "$K/kotlin-compiler-embeddable.jar" || ! -f "$K/kotlin-stdlib.jar" ]]; then
  echo "Set VERITY_KOTLIN_DIR to the verified Kotlin compiler directory from scripts/bootstrap-verification.py." >&2
  exit 64
fi
K=$(cd "$K" && pwd)
build="$here/build/cli"; mkdir -p "$build"
# Pin compiler distribution through the existing bootstrap script; no network access during verification.
sources=$(mktemp "$build/sources.XXXXXX"); trap 'rm -f "$sources"' EXIT
find "$here/src/main/kotlin" "$tools/catalogue-api/src/main/kotlin" "$tools/pack/src/main/kotlin" "$tools/FastWWF/src/main/kotlin" "$tools/Tuck/src/main/kotlin" "$tools/toolkit-api/src/main/kotlin" "$tools/Awa/src/main/kotlin" -type f -name '*.kt' ! -path '*/Tuck/src/main/kotlin/studio/sysrv/wearopt/Main.kt' -print | sort > "$sources"
if [[ "${1:-}" == "--self-test" ]]; then
  find "$here/src/test/kotlin" -type f -name '*.kt' -print | sort >> "$sources"
fi
jarfile="$build/verity.jar"
tmp=$(mktemp -d "$build/build.XXXXXX"); trap 'rm -f "$sources"; rm -rf "$tmp"' EXIT
java -Xmx2g -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$K/kotlin-stdlib.jar" -jvm-target 17 -d "$tmp/verity.jar" "@$sources"
mv "$tmp/verity.jar" "$jarfile"
cp="$jarfile:$K/kotlin-stdlib.jar"
# Never add unpinned plugins from a wildcard directory.
decoder="${VERITY_IMAGEIO_DIR:-$(dirname "$K")/imageio}"
if [[ -d "$decoder" ]]; then
  (cd "$decoder"; sha256sum -c --status "$here/imageio.sha256")
  while read -r hash name; do cp="$cp:$decoder/$name"; done < "$here/imageio.sha256"
else
  echo "WebP decoder absent; cases requiring WebP will be BLOCKED." >&2
fi
if [[ "${1:-}" == "--self-test" ]]; then
  shift
  for test in WffExpressionTest SceneVerifierTest PackageVerifierTest VisualVerifierTest ContractVerifierTest ToolTrustTest RegressionFixtureTest SceneRendererTest RenderDrawTest RenderTextTest RenderCliTest TuckProofVerifierTest FlavorSupportTest; do
    java -Djava.awt.headless=true -Xmx2g -cp "$cp" "studio.sysrv.verity.$test"
  done
  if [[ $# == 1 ]]; then
    java -Djava.awt.headless=true -Xmx2g -cp "$cp" studio.sysrv.verity.ContractVerifierTest "$1" "$here/contracts/turnpoint.xml"
  fi
else
  java -Djava.awt.headless=true -Xmx2g -cp "$cp" studio.sysrv.verity.MainKt "$@"
fi
