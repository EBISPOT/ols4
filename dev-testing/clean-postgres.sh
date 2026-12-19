#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/postgres-env.sh"
# Never remove a cluster unless its running server has stopped successfully.
if [[ -f "$PGDATA/postmaster.pid" ]]; then
    pg_ctl -D "$PGDATA" -w stop
fi
if [[ -d "$PGDATA" ]]; then
    find "$PGDATA" -mindepth 1 -delete
fi
