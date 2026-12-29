#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
"$here/prepare-pack.sh"
cd "$here"
cargo build --locked --release
