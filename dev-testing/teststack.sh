#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/postgres-env.sh"

if [[ $# != 2 ]]; then
    echo "Usage: $0 <json_config_file_or_directory> <output_directory>" >&2
    exit 1
fi

# Ontology paths in testcase configs are relative to the checkout root.
cd "$OLS4_HOME"
config_url=$(realpath -e -- "$1")
out_dir=$(realpath -m -- "$2")
if [[ "$out_dir" == / || "$OLS4_HOME/" == "$out_dir/"* || "$config_url" == "$out_dir" || "$config_url" == "$out_dir/"* || "$PGDATA" == "$out_dir/"* || "$out_dir" == "$PGDATA" || "$out_dir" == "$PGDATA/"* ]]; then
    echo "Refusing to clean output directory containing source, input, or PostgreSQL data: $out_dir" >&2
    exit 1
fi

# Validate before cleaning any data. Maven does not build the Rust executables.
for command in java python3 initdb pg_ctl psql createdb; do
    command -v "$command" >/dev/null || { echo "Missing $command; see docs/RUNNING_LOCALLY.md" >&2; exit 1; }
done
for binary in ols_create_manifest ols_link ols_json2postgres; do
    [[ -x "$OLS4_HOME/dataload/target/release/$binary" ]] || {
        echo "Missing $binary. Run: cargo build --release --locked --manifest-path dataload/Cargo.toml" >&2
        exit 1
    }
done
[[ -f "$OLS4_HOME/dataload/rdf2json/target/rdf2json-1.0-SNAPSHOT.jar" ]] || {
    echo "Missing rdf2json JAR. Run: mvn package" >&2; exit 1;
}
python3 -c 'import pyarrow.parquet' || { echo "Install pyarrow in your active Python environment." >&2; exit 1; }

mkdir -p -- "$out_dir"
find "$out_dir" -mindepth 1 -delete

process_config() {
    local config=$1 destination=$2 name child
    if [[ -d "$config" ]]; then
        name=$(basename -- "$config")
        destination="$destination/$name"
        mkdir -p -- "$destination"
        for child in "$config"/*.json "$config"/*/; do
            process_config "$child" "$destination"
        done
    elif [[ -f "$config" ]]; then
        name=$(basename -- "$config" .json)
        mkdir -p -- "$destination/$name"
        bash "$OLS4_HOME/dev-testing/create_datafiles.sh" "$config" "$destination/$name" --noDates
    fi
}

shopt -s nullglob
process_config "$config_url" "$out_dir"
if [[ -z $(find "$out_dir" -name '*_entities.pgbin' -print -quit) ]]; then
    echo "No testcase data generated from $config_url" >&2
    exit 1
fi

bash "$OLS4_HOME/dev-testing/clean-postgres.sh"
bash "$OLS4_HOME/dev-testing/load_test_into_postgres.sh" "$out_dir"
bash "$OLS4_HOME/dev-testing/start-postgres.sh"
echo "PostgreSQL ready at $PGHOST:$PGPORT, database $PGDATABASE; PGDATA=$PGDATA"
