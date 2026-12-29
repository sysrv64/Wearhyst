#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Reproducible source -> FastWWF -> Tuck -> Awa -> Verity gate using an existing signed WHC.
# No production signing key is accessed: phone-linked APKs use a temporary QA identity.
set -euo pipefail
usage(){ echo "Usage: run-integrated-toolchain.sh SIGNED.whc PUBLIC.der NEW_DIR PINNED_OFFICIAL_TOOLS [--min-revision N] [--options original|edited] [--visual yes|no]" >&2; }
[[ $# -ge 4 ]] || { usage;exit 64; }
repo=$(cd "$(dirname "$0")/.." && pwd)
whc=$(realpath "$1");key=$(realpath "$2");out=$(realpath -m "$3");tools=$(realpath "$4");shift 4
min=8 options=original visual=no
while [[ $# -gt 0 ]];do
 [[ $# -ge 2 ]] || { usage; exit 64; }
 case "$1" in --min-revision)min="$2";; --options)options="$2";; --visual)visual="$2";; *)usage;exit 64;; esac
 shift 2
done
[[ "$min" =~ ^[1-9][0-9]*$ && ( "$options" == original || "$options" == edited ) && ( "$visual" == yes || "$visual" == no ) ]] || { usage;exit 64; }
[[ ! -e "$out" ]] || { echo "Choose new output";exit 64; }
mkdir -p "$out"/{apk,qa}
export VERITY_KOTLIN_DIR=$(realpath "${VERITY_KOTLIN_DIR:?Use pinned bootstrap-verification.py output}")
export PYTHONDONTWRITEBYTECODE=1
status=0
run(){ local label=$1 rc=0;shift
 "$@" >"$out/$label.log" 2>&1 || rc=$?
 printf '%s\t%s\n' "$label" "$rc" >>"$out/status.tsv"
 printf '%-26s %s\n' "$label" "$rc"
 if ((rc==1||rc>=3));then status=1;elif ((rc==2&&status==0));then status=2;fi
 return 0
}
cd "$repo"
run host-tests tools/Verity/verity.sh --self-test
if [[ $(tail -n1 "$out/status.tsv"|cut -f2) != 0 ]];then exit 1;fi
cp="$repo/tools/Verity/build/cli/verity.jar:$VERITY_KOTLIN_DIR/kotlin-stdlib.jar"
decoder="${VERITY_IMAGEIO_DIR:-$(dirname "$VERITY_KOTLIN_DIR")/imageio}"
if [[ -d "$decoder" ]];then
 decoder=$(realpath "$decoder")
 (cd "$decoder";sha256sum -c --status "$repo/tools/Verity/imageio.sha256")
 while read -r hash name;do cp="$cp:$decoder/$name";done <"$repo/tools/Verity/imageio.sha256"
fi
verity=(java -Djava.awt.headless=true -Xmx2g -cp "$cp" studio.sysrv.verity.MainKt)
preflight_rc=0
"${verity[@]}" whc "$whc" --key "$key" --min-revision "$min" --scene no --report "$out/whc-preflight.json" > "$out/whc-preflight.log" 2>&1 || preflight_rc=$?
printf 'whc-preflight\t%s\n' "$preflight_rc" >> "$out/status.tsv"
# Scene-disabled is expected here; any other blocked output (including missing
# exact WebP decoder) or error prevents packaging against this catalogue.
python3 - "$out/whc-preflight.json" <<'PYCODE'
import json,sys
r=json.load(open(sys.argv[1]))
bad=[f for f in r['findings'] if f['severity']!='INFO' and f['code']!='WHC_SCENE_NOT_RUN']
if bad:
 print(bad[:5]);raise SystemExit(1)
PYCODE
run python-visual-tests python3 scripts/test_visual_corpus.py
run visual-negative python3 scripts/visual-negative.py --classpath "$cp" --out "$out/negative-visual"
# Compile the test harness against the exact already compiled tool library and friend API.
java -Xmx2g -cp "$VERITY_KOTLIN_DIR/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
 -no-stdlib -no-reflect -classpath "$cp" -Xfriend-paths="$repo/tools/Verity/build/cli/verity.jar" \
 -jvm-target 17 -d "$out/qa/matrix.jar" "$repo/tools/Awa/src/test/kotlin/Matrix.kt"
qa_key="$out/apk/test.p12"
trap 'rm -f "$qa_key"' EXIT
umask 077
keytool -genkeypair -keystore "$qa_key" -storetype PKCS12 -storepass temporary -keypass temporary -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=Wearhyst-QA -noprompt >/dev/null
run awa-matrix env MATRIX_DIR="$out/apk" WEARHYST_CATALOGUE_FILE="$whc" WEARHYST_CATALOGUE_PUBLIC_KEY="$key" MATRIX_FORCE_NATIVE_PROFILE=1 MATRIX_OPTIONS="$options" \
 java -Xmx1400m -cp "$out/qa/matrix.jar:$cp" MatrixKt
rm -f "$qa_key"
 # The supplied official executable/JAR digests are enforced by Verity ToolTrust.
run receipts "${verity[@]}" receipt-matrix "$out/apk" --whc "$whc" --key "$key" --min-revision "$min" --full yes \
 --official yes --scene-scenarios 64 --schema "$tools/downloads/wff-validator.jar" --memory "$tools/downloads/memory-footprint.jar" \
 --push "$tools/downloads/validator-push-cli-1.1.0-alpha01.jar" --push-client studio.sysrv.wearhyst \
 --apksigner "$tools/android-16/apksigner" --zipalign "$tools/android-16/zipalign" --report "$out/receipts.json"
sample=$(find "$out/apk" -maxdepth 1 -name '*.apk' | sort | head -n1 || true)
if [[ -n "$sample" ]];then run receipt-negative python3 scripts/test-pipeline-receipts.py "$sample" --whc "$whc" --key "$key" --min-revision "$min" --classpath "$cp" --out "$out/negative-receipts";fi
# Explicit visual profile coverage remains separate from byte provenance and APK official verification.
if [[ "$visual" == yes ]];then
 scripts/compile-visual-profile.sh "$VERITY_KOTLIN_DIR" "$out/qa/visual-profile.jar"
 for v in 2 3 4 5;do
  run "visual-wff$v" python3 scripts/visual-corpus.py "$whc" --key "$key" --min-revision "$min" \
   --target "$v" --profile-classpath "$out/qa/visual-profile.jar:$VERITY_KOTLIN_DIR/kotlin-stdlib.jar" --classpath "$cp" --out "$out/visual-wff$v"
 done
 for v in 2 3 5;do
  run "visual-parity-$v" python3 scripts/compare-visual-profiles.py "$out/visual-wff4" "$out/visual-wff$v" --out "$out/parity-$v.json"
 done
else
 echo 'Visual WFF profile rendering not requested; byte/official result is not device or visual certification.' > "$out/visual-not-requested.txt"
fi
printf '%s\n' "$status" > "$out/exit-code.txt"
exit "$status"
