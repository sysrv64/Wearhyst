#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
revision=7b60931e4058d892344ac57e49fcb582fd349b76
vendor="$here/vendor/pack"
patch="$here/pack-fastwwf.patch"
if [[ -d "$vendor/.git" ]]; then
  [[ "$(git -C "$vendor" rev-parse HEAD)" == "$revision" ]] || { echo "Pack revision mismatch; remove generated vendor checkout and retry" >&2; exit 1; }
  git -C "$vendor" apply --reverse --check "$patch" || { echo "Expected FastWWF Pack patch missing; remove generated vendor checkout and retry" >&2; exit 1; }
  git -C "$vendor" diff --no-ext-diff --binary | cmp -s - "$patch" || { echo "Pack checkout has unexpected source edits" >&2; exit 1; }
  exit 0
fi
[[ ! -e "$vendor" ]] || { echo "Refusing to replace non-git vendor directory" >&2; exit 1; }
mkdir -p "$here/vendor"
work="$(mktemp -d "$here/vendor/.pack-XXXXXX")"
trap 'rm -rf "$work"' EXIT
git -C "$work" init -q
git -C "$work" remote add origin https://github.com/google/pack.git
git -C "$work" fetch --depth 1 origin "$revision"
git -C "$work" checkout --detach -q FETCH_HEAD
[[ "$(git -C "$work" rev-parse HEAD)" == "$revision" ]]
git -C "$work" apply --check "$patch"
git -C "$work" apply "$patch"
mv "$work" "$vendor"
