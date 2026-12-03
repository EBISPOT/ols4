#!/usr/bin/env bash
set -euo pipefail
OLS4_HOME=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
exec java ${JAVA_OPTS:-} \
    "-Dols.postgres.host=${OLS_POSTGRES_HOST:-localhost}" \
    "-Dols.postgres.port=${OLS_POSTGRES_PORT:-${PGPORT:-5432}}" \
    "-Dols.postgres.db=${OLS_POSTGRES_DB:-ols4}" \
    "-Dols.postgres.user=${OLS_POSTGRES_USER:-postgres}" \
    "-Dols.postgres.password=${OLS_POSTGRES_PASSWORD:-}" \
    -jar "$OLS4_HOME/backend/target/ols4-backend-4.0.0-SNAPSHOT.jar"
