#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/postgres-env.sh"
pg_ctl -D "$PGDATA" -l "$PGDATA/postgres.log" -o "-p $PGPORT" -w start
