#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/postgres-env.sh"

if [ $# != 1 ]; then
    echo "Usage: $0 <pgbin_dir>"
    exit 1
fi

DATA_DIR=$1

# Use the same model files as create_datafiles.sh so COPY columns match.
mapfile -d '' -t PARQUET_FILES < <(find "$OLS4_HOME/testcases/embeddings" -name '*.parquet' -print0 | sort -z)

# Testcase output is nested; production callers retain top-level-only discovery.
python3 "$OLS4_HOME/dataload/load_into_postgres.py" "$(dirname -- "$PGDATA")" "$DATA_DIR" \
    --recursive --port "$PGPORT" --listen-addresses 127.0.0.1 "${PARQUET_FILES[@]}"
