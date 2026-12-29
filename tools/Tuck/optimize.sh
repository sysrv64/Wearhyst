#!/bin/sh
set -eu
TOOL_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$TOOL_DIR/.."
exec java -Xmx768m -jar "$TOOL_DIR/tuck.jar" "$@"
