#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Repeatable host verification. It never promotes BLOCKED to release PASS.
set -euo pipefail
usage(){
  cat >&2 <<'EOF'
Usage: run-verification-regression.sh CATALOGUE_REPO NEW_REPORT_DIR
       [--profiles LOWERING_DIR] [--schema PINNED_VALIDATOR.jar]
       [--whc SIGNED.whc --key INDEPENDENT_PUBLIC.der --min-revision N]
       [--scenarios N] [--visual yes|no]
Requires VERITY_KOTLIN_DIR from scripts/bootstrap-verification.py; Python 3,
Pillow for signed RGBA checks, OpenSSL for signed inventory, JDK 21.
Exit 0 = requested host checks passed; 1 = observed errors/test failure;
     2 = blocked/incomplete evidence; 64 = invalid CLI.
EOF
}
[[ $# -ge 2 ]] || { usage;exit 64; }
here=$(cd "$(dirname "$0")" && pwd);repo=$(cd "$here/.." && pwd)
catroot=$(realpath "$1");out=$(realpath -m "$2");shift 2
profiles= schema= whc= key= min=1 scenarios=4096 visual=no
while [[ $# -gt 0 ]];do
  [[ $# -ge 2 ]] || { usage;exit 64; }
  case "$1" in
    --profiles) profiles=$(realpath "$2");;
    --schema) schema=$(realpath "$2");;
    --whc) whc=$(realpath "$2");;
    --key) key=$(realpath "$2");;
    --min-revision) min="$2";;
    --scenarios) scenarios="$2";;
    --visual) visual="$2";;
    *) usage; exit 64;;
  esac
  shift 2
done
[[ "$visual" == yes || "$visual" == no ]] || { usage;exit 64; }
[[ "$scenarios" =~ ^[0-9]+$ ]] && ((scenarios>=1&&scenarios<=4096)) || { usage;exit 64; }
[[ "$min" =~ ^[0-9]+$ ]] && ((min>=1)) || { usage;exit 64; }
[[ -n "$whc" && -n "$key" || -z "$whc" && -z "$key" ]] || { usage;exit 64; }
[[ ! -e "$out" ]] || { echo "Use a new report directory: $out" >&2;exit 64; }
mkdir -p "$out"
export PYTHONDONTWRITEBYTECODE=1
status=0
run(){
  local label=$1 rc=0;shift
  "$@" >"$out/$label.log" 2>&1 || rc=$?
  printf '%s\t%s\n' "$label" "$rc" >> "$out/status.tsv"
  printf '%-26s %s\n' "$label" "$rc"
  if ((rc==2));then
    if ((status==0));then status=2;fi
  elif ((rc!=0));then status=1;fi
}
run python-unit python3 "$here/test_catalogue_regression.py"
run optional-bundle-unit python3 "$here/test_prepare_bundled_catalogue.py"
run visual-python-unit python3 "$here/test_visual_corpus.py"
if [[ -f "$catroot/Wear-Collection-Source/tools/test_normalize_wff.py" ]];then
  run normalizer-unit python3 "$catroot/Wear-Collection-Source/tools/test_normalize_wff.py"
fi
run kotlin-unit "$repo/tools/Verity/verity.sh" --self-test "$catroot/Wear-Collection-Source/Turnpoint/res/raw/watchface.xml"
kotlin_ready=$(tail -1 "$out/status.tsv" | cut -f2)
args=(python3 "$here/catalogue-regression.py" "$catroot" --report "$out/source-signed.json")
if [[ -n "$whc" ]];then args+=(--whc "$whc" --key "$key" --min-revision "$min");fi
run source-signed "${args[@]}"
if [[ "$kotlin_ready" == 0 ]];then
  export VERITY_KOTLIN_DIR=$(realpath "$VERITY_KOTLIN_DIR")
  cp="$repo/tools/Verity/build/cli/verity.jar:$VERITY_KOTLIN_DIR/kotlin-stdlib.jar"
  decoder="${VERITY_IMAGEIO_DIR:-$(dirname "$VERITY_KOTLIN_DIR")/imageio}"
  if [[ -d "$decoder" ]];then
    (cd "$decoder"; sha256sum -c --status "$repo/tools/Verity/imageio.sha256") || exit 1
    while read -r hash name; do cp="$cp:$decoder/$name"; done < "$repo/tools/Verity/imageio.sha256"
  fi
  run visual-negative python3 "$here/visual-negative.py" --classpath "$cp" --out "$out/visual-negative"
  if [[ "$visual" == yes ]];then
    if [[ -n "$whc" ]];then
      run visual-corpus python3 "$here/visual-corpus.py" "$whc" --key "$key" --min-revision "$min" --classpath "$cp" --out "$out/visual-corpus"
    else
      echo "Visual corpus requires signed generated resources" > "$out/visual-corpus.log"
      printf 'visual-corpus	2
' >> "$out/status.tsv"
      if ((status==0));then status=2;fi
    fi
  fi
  verity=(java -Djava.awt.headless=true -Xmx2g -cp "$cp" studio.sysrv.verity.MainKt)
  args=("${verity[@]}" catalogue "$catroot/Wear-Collection-Source" --source-only yes --scenarios "$scenarios" --contracts "$repo/tools/Verity/contracts" --report "$out/source-scenes.json")
  if [[ -n "$schema" ]];then args+=(--schema "$schema");fi
  run source-scenes "${args[@]}"
  if [[ -n "$whc" ]];then
    run whc-structure "${verity[@]}" whc "$whc" --key "$key" --min-revision "$min" --scene no --report "$out/whc.json"
  fi
  if [[ -n "$profiles" ]];then
    run profiles python3 "$here/profile-regression.py" "$catroot" "$profiles" --out "$out/matrix.tsv"
    if [[ -f "$out/matrix.tsv" ]];then
      run matrix "${verity[@]}" matrix "$profiles" --manifest "$out/matrix.tsv" --contracts "$repo/tools/Verity/contracts" --report "$out/matrix.json"
    fi
  fi
fi
case "$status" in 0) echo 'HOST_CHECKS_PASS (not device certification)';;
1) echo 'FAIL: observed regression or failed test';;
2) echo 'INCOMPLETE: no full release claim; inspect explicit BLOCKED findings';;esac
printf '%s\n' "$status" > "$out/exit-code.txt"
exit "$status"
