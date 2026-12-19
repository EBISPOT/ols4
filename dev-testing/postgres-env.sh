#!/usr/bin/env bash
# Source after the PostgreSQL installation's environment script. These helpers
# own a disposable cluster in this checkout, never the installation's PGDATA.
export OLS4_HOME
OLS4_HOME=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
export PGDATA="$OLS4_HOME/.teststack/postgres/data"
export PGPORT="${OLS_POSTGRES_PORT:-${PGPORT:-5432}}"
export PGHOST=127.0.0.1 PGUSER=postgres PGDATABASE=ols4
export OLS_POSTGRES_HOST="$PGHOST" OLS_POSTGRES_PORT="$PGPORT"
export OLS_POSTGRES_USER="$PGUSER" OLS_POSTGRES_DB="$PGDATABASE"
