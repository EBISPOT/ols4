
## Development: Running OLS4 locally

This guide runs OLS directly on a developer machine: a local data pipeline loads a testcase into PostgreSQL, then the backend and frontend serve it. The shell commands target Linux with Bash and GNU utilities. Use a normal user account, not root: PostgreSQL's `initdb` refuses to run as root.

Software requirements for the Linux test stack:

- Java 21 and Maven 3.x for the Java components.
- Rust/Cargo 1.90.0 or newer for the manifest, linker, and PostgreSQL converter. Maven does **not** build these executables.
- PostgreSQL server tools (`initdb`, `pg_ctl`, `createdb`, `psql`) with the `vector` (pgvector) and `pg_trgm` extensions. The container pipeline uses PostgreSQL 17; the local stack also works with PostgreSQL 18.
- Python 3.10+ and PyArrow for the embedding Parquet fixture.
- Bash 4.4+, GNU coreutils/findutils, and a C compiler/linker for the Rust build.
- Node.js and npm if you also want to run the frontend.

### Get the source

Clone the repository and change to its root:

```bash
git clone https://github.com/EBISPOT/ols4.git
cd ols4
```

If you already have a clone or worktree, use its root instead. All commands below assume that directory unless stated otherwise. The test stack and PostgreSQL helpers derive `OLS4_HOME` from their own location.

### Configure PostgreSQL

Install PostgreSQL server tools, pgvector, and the PostgreSQL contributed extensions using your platform's package manager or your preferred installation method. Installing only the PostgreSQL client is insufficient. Both `vector` and `pg_trgm` must be available to the server version you select; the loader creates these extensions in its database.

Ensure that the server and client tools from that installation are on `PATH`. If needed, prepend the installation's binary directory, replacing the placeholder below:

```bash
export PATH="/path/to/postgresql/bin:$PATH"
```

For an installation that provides an environment or activation script, source that instead. Custom installations may also need their shared-library directory configured according to the installation's instructions.

Check that the required tools are available:

```bash
for tool in initdb pg_ctl createdb psql; do command -v "$tool"; done
initdb --version
psql --version
```

Select an unused port and load the repository's connection settings:

```bash
export OLS_POSTGRES_PORT=55432
source ./dev-testing/postgres-env.sh
```

Port 55432 is an example; choose a different unused port for each running checkout. `OLS_POSTGRES_PORT` takes precedence over `PGPORT`; if neither is set, the scripts use 5432. Use the same port in each terminal working with this stack.

The test stack creates its **own disposable cluster** at `$OLS4_HOME/.teststack/postgres/data`, with database `ols4` and user `postgres`. It manages that cluster itself; you do not need to start a system PostgreSQL service or create the database manually. An existing PostgreSQL service can remain running on a different port. The helpers set `PGDATA` to the checkout's cluster, even if another value was inherited, and leave other clusters untouched. Connections use localhost and trust authentication for local development.

### Build and install prerequisites

Build Java components from the checkout root:

```bash
mvn package
```

Install Rust using [rustup](https://rust-lang.github.io/rustup/installation/index.html) or your preferred toolchain manager. Ensure Rust and Cargo are on `PATH` and meet the version requirement above:

```bash
rustc --version
cargo --version
```

Build the three pipeline executables:

```bash
cargo build --release --locked --manifest-path dataload/Cargo.toml \
  -p ols_create_manifest -p ols_link -p ols_json2postgres
```

They must exist in `dataload/target/release/`. Then create a Python environment for the schema generator:

```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install pyarrow==19.0.1
```

### Load a testcase and start PostgreSQL

From the checkout root, with the PostgreSQL environment and Python virtual environment active:

```bash
./dev-testing/teststack.sh ./testcases/owl2-primer/minimal.json ./output
```

The first argument is a JSON config file or a directory searched recursively for JSON configs. The second is a disposable output directory, **whose existing contents are deleted**. Relative paths are resolved from the checkout root. For all testcases:

```bash
./dev-testing/teststack.sh ./testcases ./output
```

The script validates prerequisites, converts the RDF, links the entities, generates binary COPY files (`.pgbin`), replaces the worktree's PostgreSQL cluster, loads all nested testcase output, and starts PostgreSQL. It stops immediately if a pipeline command fails. The example's `output/` contents and the `.teststack/` cluster directory are ignored by Git.

The local loading helper passes `--recursive` to `dataload/load_into_postgres.py` because testcase output is stored in subdirectories. Without this flag, the loader only reads matching `.pgbin` files directly inside the supplied data directory. The production Nextflow caller does not pass the flag and retains its top-level-only file discovery.

The testcase curations and embedding model in `testcases/curations` and `testcases/embeddings` are included automatically. PyArrow is needed even for the minimal example because the converter and database schema must agree on the embedding columns.

Verify the connection and loaded data:

```bash
psql -h 127.0.0.1 -p "$OLS_POSTGRES_PORT" -U postgres -d ols4 \
  -c 'SELECT ontology_id, count(*) FROM ols_entities GROUP BY ontology_id;'
```

To adjust the RDF conversion heap, set `JAVA_OPTS` before running the stack, for example `export JAVA_OPTS="-Xms1G -Xmx4G"`.

### Start the backend and frontend

In a second terminal, change to the same checkout. Ensure Java is on `PATH`, then use the **same PostgreSQL port** as the data-loading terminal:

```bash
export OLS_POSTGRES_PORT=55432
source ./dev-testing/postgres-env.sh
./dev-testing/start-backend.sh
```

The API runs at `http://localhost:8080/api/ontologies`. The backend uses `OLS_POSTGRES_*` connection settings; its port also falls back to `PGPORT`. If port 8080 is occupied, set `SERVER_PORT` and use the same port in the frontend proxy configuration.

For the frontend, in another terminal at the checkout root:

```bash
(cd frontend && npm ci)
export OLS4_HOME="$PWD"
export OLS_DEV_BACKEND_PROXY_URL=http://localhost:8080/
./dev-testing/start-frontend.sh
```

Open `http://localhost:3000/`. See the [frontend README](../frontend/README.md) for configuration.

### Stop or restart the worktree cluster

With the PostgreSQL installation on `PATH` and the same `OLS_POSTGRES_PORT` set:

```bash
./dev-testing/stop-postgres.sh
./dev-testing/start-postgres.sh
```

Stopping preserves the data. Running `teststack.sh` again replaces the worktree cluster. `./dev-testing/clean-postgres.sh` explicitly stops and clears that cluster. Stop the backend and frontend with Ctrl-C in their terminals.

### Run the development script tests

From the checkout root, run:

```bash
python3 -m unittest discover -s dev-testing/tests -v
```

These tests check that the scripts select the current checkout and requested PostgreSQL port, explicitly request recursive loading for local testcase output, stop when RDF conversion fails, and reject output directories that would delete source files, testcase inputs, or PostgreSQL data.

They require Python 3, Bash, and the GNU utilities used by the scripts. They do not require a running PostgreSQL server, compiled Java or Rust components, or PyArrow. They test the shell scripts' behaviour; they do not run the full ontology conversion and database-loading pipeline.

### Troubleshooting

- **Missing `initdb` or `pg_ctl`:** install the PostgreSQL server tools and add their binary directory to `PATH` in the current terminal. Client-only packages do not include these tools.
- **Missing PostgreSQL shared libraries:** activate the installation's environment, if it provides one, or follow its library-path setup instructions.
- **Missing Rust executable:** run the Cargo build above in this worktree; `mvn package` only builds the Java components.
- **`No module named pyarrow`:** activate `.venv` and install PyArrow there. The scripts invoke `python3` from `PATH`.
- **Port already in use:** select an unused `OLS_POSTGRES_PORT` and use it consistently for the stack and backend.
- **Missing `vector` or `pg_trgm`:** install those extensions for the same PostgreSQL major version as the binaries on `PATH`.
- **Database files incompatible with server:** use the PostgreSQL major version that created the cluster, or rerun `teststack.sh` to regenerate this disposable cluster.

### Run individual dataload stages

To debug a stage independently, use the Java and Rust binaries built above, from the checkout root. This example omits optional curations and embedding models; `teststack.sh` includes the testcase fixtures automatically.

```bash
mkdir -p output/manual
java ${JAVA_OPTS:-} \
  -DentityExpansionLimit=0 -DtotalEntitySizeLimit=0 \
  -Djdk.xml.totalEntitySizeLimit=0 -Djdk.xml.entityExpansionLimit=0 \
  -jar dataload/rdf2json/target/rdf2json-1.0-SNAPSHOT.jar \
  --config testcases/owl2-primer/minimal.json \
  --output output/manual/ontologies.json

dataload/target/release/ols_create_manifest \
  --input output/manual/ontologies.json \
  --output output/manual/linker_manifest.json

dataload/target/release/ols_link \
  --manifest output/manual/linker_manifest.json \
  --input output/manual/ontologies.json \
  --output output/manual/ontologies_linked.json

dataload/target/release/ols_json2postgres \
  --input output/manual/ontologies_linked.json --outDir output/manual
```

The converter writes PostgreSQL binary COPY files, not text TSV files. To initialize and load a separate disposable cluster, choose another unused port:

```bash
python3 dataload/load_into_postgres.py output/manual-postgres output/manual \
  --port 55433 --listen-addresses 127.0.0.1
```

The loader replaces `output/manual-postgres/data`, initializes and starts PostgreSQL, imports the data, creates indexes, and stops PostgreSQL again. It also writes `output/postgres.tgz` containing the `data/` directory; no separate archive command is needed. This manual cluster is separate from the one managed by the `dev-testing/*postgres.sh` helpers.

The manual example writes `.pgbin` files directly into `output/manual`, so it does not need `--recursive`. Add that flag only when you intend to load matching files from subdirectories as well.

When passing `--embeddingParquets` to the converter, also pass those same Parquet files as positional arguments to `load_into_postgres.py`, so the generated database columns match the binary data. The loader defaults to port 5432 and listening on all interfaces for the container workflow; use the explicit localhost settings above for manual development.
