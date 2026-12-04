package uk.ac.ebi.spot.ols.testsupport;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.postgresql.PGConnection;
import org.postgresql.largeobject.LargeObject;
import org.postgresql.largeobject.LargeObjectManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import uk.ac.ebi.spot.ols.repository.EntityRepository;
import uk.ac.ebi.spot.ols.repository.ClassRepository;
import uk.ac.ebi.spot.ols.repository.IndividualRepository;
import uk.ac.ebi.spot.ols.repository.OntologyRepository;
import uk.ac.ebi.spot.ols.repository.PropertyRepository;
import uk.ac.ebi.spot.ols.repository.postgres.OlsPostgresClient;
import uk.ac.ebi.spot.ols.repository.search.OlsSearchClient;
import uk.ac.ebi.spot.ols.repository.v1.V1GraphRepository;
import uk.ac.ebi.spot.ols.repository.v1.V1IndividualRepository;
import uk.ac.ebi.spot.ols.repository.v1.V1JsTreeRepository;
import uk.ac.ebi.spot.ols.repository.v1.V1OntologyRepository;
import uk.ac.ebi.spot.ols.repository.v1.V1PropertyRepository;
import uk.ac.ebi.spot.ols.repository.v1.V1TermRepository;
import uk.ac.ebi.spot.ols.service.EmbeddingServiceClient;
import uk.ac.ebi.spot.ols.service.PostgresClient;
import uk.ac.ebi.spot.ols.service.TextTaggerService;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

public final class PostgresIntegrationTestSupport {

    private static final String IMAGE = "pgvector/pgvector:0.8.0-pg17";
    private static final List<String> FILTER_PROPERTIES = List.of(
            "tags",
            "domain",
            "http://example.org/category",
            "http://www.w3.org/1999/02/22-rdf-syntax-ns#type");

    /**
     * Model name used by the {@code V2LLMController} integration fixture. No production schema
     * generator run in this test suite ever passes embedding parquet files (see
     * {@link #executeProductionSchema}), so no {@code embeddings_<model>}/{@code embedding_<model>}
     * vector columns exist until {@link #loadV2LlmEmbeddingFixture} adds them directly with SQL.
     * Kept within {@code OlsPostgresClient.SAFE_MODEL_NAME} (letters, digits, underscore, dot,
     * dash).
     */
    private static final String V2LLM_TEST_MODEL = "test_model";

    /**
     * Dedicated ontology id for {@code JooqSupportIT}'s fixture (see
     * {@link #initializeJooqSupportDatabase}), kept distinct from the shared ontology/entity
     * fixtures {@link #initializeDatabase} also loads so a query scoped to it can never see rows
     * from those other fixtures.
     */
    public static final String JOOQ_SUPPORT_ONTOLOGY_ID = "jooqsupporttest";

    /**
     * Model name used by {@code JooqSupportIT}'s {@code embedding_<model>} vector column (see
     * {@link #loadJooqSupportEmbeddingFixture}). Kept within {@code OlsPostgresClient.SAFE_MODEL_NAME}
     * (letters, digits, underscore, dot, dash) and distinct from {@link #V2LLM_TEST_MODEL} so both
     * fixtures could in principle coexist in one database.
     */
    public static final String JOOQ_SUPPORT_EMBEDDING_MODEL = "jooqsupport_test_model";
    /**
     * Model name used by {@code OlsPostgresClientEmbeddingIT}'s dedicated embedding/vector-search
     * fixture. Deliberately distinct from {@link #V2LLM_TEST_MODEL} so the two fixtures never share
     * a column name (they never share a container either, but keeping them distinct avoids any
     * confusion when reading the two fixtures side by side). Public so the IT class can reference it
     * directly rather than duplicating the literal.
     */
    public static final String OLS_POSTGRES_CLIENT_EMBEDDING_MODEL = "olspgc_test_model";

    /**
     * The most connections a {@code PostgresClient} built here keeps in its pool. Public so that a
     * test which has to look at every pooled connection knows how many to hold.
     */
    public static final int MAX_POOL_SIZE = 3;

    /**
     * A second {@code embeddings_<model>} column on {@code ols_entities}, added with no data, whose
     * name contains {@code pca16} -- used only by {@code getEmbeddingModels()}'s exclusion test.
     */
    private static final String OLS_POSTGRES_CLIENT_EMBEDDING_MODEL_PCA16 =
            OLS_POSTGRES_CLIENT_EMBEDDING_MODEL + "_pca16";

    private PostgresIntegrationTestSupport() {
    }

    public static PostgreSQLContainer<?> newContainer() {
        return new PostgreSQLContainer<>(
                DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("ols4_test")
                .withUsername("ols")
                .withPassword("ols-test");
    }

    public static void initializeDatabase(PostgreSQLContainer<?> container) {
        try (Connection connection = container.createConnection("")) {
            executeProductionSchema(connection);
            loadOntologyFixture(connection);
            loadEntityFixture(connection);
            loadAutosuggestFixture(connection);
        } catch (IOException | InterruptedException | SQLException e) {
            throw new IllegalStateException("Failed to initialize the disposable OLS PostgreSQL database", e);
        }
    }

    public static void initializePropertyDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadPropertyFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the property integration fixture", e);
        }
    }

    public static void initializeClassDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadClassFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the class integration fixture", e);
        }
    }

    public static void initializeIndividualDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadIndividualFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the individual integration fixture", e);
        }
    }

    /**
     * Loads two rows into {@code ols_pca_models} for {@code EmbeddingServiceClientIT}: one whose
     * name matches {@code EmbeddingServiceClient.PCA_PATTERN} ({@code ^(.+)_pca(\d+)$}) and must be
     * loaded into the client's in-memory PCA model map, and one that does not and must be skipped by
     * the pattern's {@code continue} branch. No other fixture (ontology/entity/autosuggest) is
     * relevant to this class, but {@link #initializeDatabase} is still called first because it is
     * what runs {@link #executeProductionSchema}, which creates the {@code ols_pca_models} table.
     */
    public static void initializeEmbeddingServiceClientDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadPcaModelsFixture(connection);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load the EmbeddingServiceClient integration fixture", e);
        }
    }

    /**
     * Loads a small, self-contained fixture for {@code JooqSupportIT} under the dedicated
     * {@link #JOOQ_SUPPORT_ONTOLOGY_ID} ontology id, so it cannot collide with the shared
     * ontology/entity fixtures {@link #initializeDatabase} also loads. {@link #initializeDatabase}
     * is still called first because it runs {@link #executeProductionSchema}, which is what creates
     * the {@code pg_trgm}/{@code vector} extensions and the {@code ols_tsvector()}/
     * {@code ols_lower_array()} functions this fixture's assertions depend on. Five
     * {@code ols_entities} rows ({@link #loadJooqSupportEntityFixture}) and three
     * {@code ols_embedding_nodes} rows ({@link #loadJooqSupportEmbeddingFixture}) are hand-picked so
     * every {@code JooqSupport} builder's real Postgres behaviour is independently, exactly
     * verifiable -- not just its rendered SQL shape, which {@code JooqSupportTest} already covers
     * without a database.
     */
    public static void initializeJooqSupportDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadJooqSupportEntityFixture(connection);
            loadJooqSupportEmbeddingFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the JooqSupport integration fixture", e);
        }
    }

    /**
     * Loads the shared ontology/entity fixture, then adds a dedicated graph-traversal fixture under
     * its own {@code v1graph}/{@code v1graph2} ontology ids (isolated from every other suite, same
     * discipline as {@code OlsPostgresClientGraphIT}'s {@code graph-fixture.json}): a non-transitive
     * {@code direct_parents}/{@code related_to} chain, a node reachable via two different traversal
     * branches (for node-dedup coverage), {@code _json.relatedTo} entries whose {@code property} is
     * resolvable in one direction but not symmetrically in the other, and a deliberate cross-ontology
     * IRI duplicate on each of the three join branches. See {@code v1-graph-fixture.json} for exactly
     * which row is which and why.
     */
    public static void initializeV1GraphDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadV1GraphFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the V1GraphRepository integration fixture", e);
        }
    }

    /**
     * Loads everything {@link #initializeIndividualDatabase} does (base ontology/entity fixtures
     * plus {@code individual-fixture.json}, which supplies {@code efo+individual+.../EFO_I100} as a
     * cross-type ancestor case: its {@code direct_ancestors} points at the class {@code EFO_0001}),
     * plus two small, additive, {@code V1JsTreeRepositoryIT}-only fixtures on top:
     * <ul>
     *   <li>{@code jstree-localization-class-fixture.json} — a two-class root/leaf chain
     *   ({@code JST_ROOT} / {@code JST_LEAF}) whose {@code _json} {@code label} is a genuinely
     *   language-dependent reified-literal array (a {@code fr} value plus a default/no-lang
     *   fallback value), unlike every other fixture's plain-string label. This is what lets a test
     *   prove {@code LocalizationTransform} is actually applied per-entity (both the requested
     *   entity and its ancestors/children resolve to a visibly different label depending on the
     *   requested language), which no existing fixture's plain-string labels can demonstrate.</li>
     *   <li>{@code jstree-children-individual-fixture.json} — a two-individual root/leaf chain
     *   ({@code JST_IND_ROOT} / {@code JST_IND_LEAF}) with a genuine individual-to-individual
     *   {@code directParents} relationship. No existing individual fixture has one (every
     *   individual's own {@code directParents} in {@code individual-fixture.json} points at a
     *   class), so {@code getDirectChildren} against an individual would otherwise only ever be
     *   exercisable against an empty result.</li>
     * </ul>
     * All four new ids are disjoint from every other fixture's ids, so this is safe to combine with
     * the base individual fixture in one database.
     */
    public static void initializeJsTreeRepositoryDatabase(PostgreSQLContainer<?> container) {
        initializeIndividualDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadClassFixtureFrom(connection, "/fixtures/classes/jstree-localization-class-fixture.json");
            loadIndividualFixtureFrom(connection, "/fixtures/individuals/jstree-children-individual-fixture.json");
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the V1JsTreeRepositoryIT-specific fixtures", e);
        }
    }

    /**
     * Loads the shared entity fixture plus the class and property fixtures (both additive to
     * {@code ols_entities}, with no id collisions between them), then adds the {@code V2LLMController}
     * embedding fixture on top. Deliberately does <em>not</em> also load
     * {@link #loadIndividualFixture}: its {@code efo+individual+http://example.org/EFO_I100} row
     * shares a primary key with the class fixture's own individual record of the same id, so the two
     * fixtures cannot coexist in one database. The class fixture's individual is used for the
     * individual-search route instead.
     */
    public static void initializeV2LLMDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadClassFixture(connection);
            loadPropertyFixture(connection);
            loadV2LlmEmbeddingFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the V2 LLM controller integration fixture", e);
        }
    }

    /**
     * Loads the shared ontology + entity fixture, then adds a dedicated graph-traversal fixture
     * under its own {@code graphtest}/{@code graphtest2} ontology ids (isolated from every other
     * suite's fixture, since no existing fixture combines a non-transitive {@code direct_parents}/
     * {@code direct_ancestors} chain with a transitive {@code hierarchical_parents}/
     * {@code hierarchical_ancestors} chain, a populated {@code related_to}, and a deliberate
     * cross-ontology IRI/label duplicate in one place). See {@code graph-fixture.json} and
     * {@link #loadGraphFixture} for exactly which row is which and why.
     */
    public static void initializeOlsPostgresClientGraphDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadGraphFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the OlsPostgresClient graph-traversal integration fixture", e);
        }
    }

    /**
     * Loads the shared ontology + entity fixture, then adds a dedicated embedding/vector-search
     * fixture for {@code OlsPostgresClientEmbeddingIT} under its own {@code embtest}/{@code embtest2}
     * (entity-level {@code embeddings_<model>} family), {@code vectest} (plain node-level
     * {@code embedding_<model>} family), and {@code vectestonto}/{@code vectestonto2}
     * (ontology-scoped node-level family) ontology ids -- each isolated from the others and from
     * every other suite's fixture (including the existing {@code V2LLMController} embedding
     * fixture). See {@link #loadOlsPostgresClientEmbeddingFixture} for exactly which row is which
     * and why.
     */
    public static void initializeOlsPostgresClientEmbeddingDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadOlsPostgresClientEmbeddingFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the OlsPostgresClient embedding/vector-search integration fixture", e);
        }
    }

    /**
     * Loads the shared ontology + entity fixture, then a fixture for
     * {@code OlsPostgresClientScopedVectorSearchIT}: ontology-scoped vector search over embedding
     * rows that carry their entity's ontology and type, with the HNSW and scope indexes the
     * production schema generator creates for a model. See
     * {@link #loadOlsPostgresClientScopedVectorSearchFixture} for the rows.
     */
    public static void initializeOlsPostgresClientScopedVectorSearchDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadOlsPostgresClientScopedVectorSearchFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the scoped vector-search integration fixture", e);
        }
    }

    /**
     * Loads the shared ontology + entity fixture, then a fixture for
     * {@code OlsPostgresClientObsoleteVectorSearchIT}: vector search with obsolete entities nearer
     * the query than everything else. See {@link #loadOlsPostgresClientObsoleteVectorSearchFixture}
     * for the rows.
     */
    public static void initializeOlsPostgresClientObsoleteVectorSearchDatabase(PostgreSQLContainer<?> container) {
        initializeDatabase(container);
        try (Connection connection = container.createConnection("")) {
            loadOlsPostgresClientObsoleteVectorSearchFixture(connection);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to load the obsolete vector-search integration fixture", e);
        }
    }

    /**
     * Turns {@code ols_embedding_nodes} back into the table a dataload from before GitHub issue
     * #1445 produced, with no {@code ontology_id} or {@code entity_type} (dropping the columns also
     * drops the scope index built on them). The backend and the database are deployed separately,
     * so a current backend has to keep working against such a database.
     */
    public static void dropEmbeddingNodeScopeColumns(PostgreSQLContainer<?> container) {
        try (Connection connection = container.createConnection("");
             Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE ols_embedding_nodes DROP COLUMN ontology_id, DROP COLUMN entity_type");
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to drop the embedding-node scope columns", e);
        }
    }

    public static RepositoryHandle createRepository(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        OntologyRepository repository = new OntologyRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new RepositoryHandle(repository, postgresClient);
    }

    /**
     * Wires a bare {@link OlsPostgresClient} against disposable Postgres, with no repository layer
     * on top -- used by {@code OlsPostgresClientIT}/{@code OlsPostgresClientGraphIT}/
     * {@code OlsPostgresClientEmbeddingIT}, which exercise {@code OlsPostgresClient} directly rather
     * than through any repository.
     */
    public static OlsPostgresClientRepositoryHandle createOlsPostgresClientRepositories(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        return new OlsPostgresClientRepositoryHandle(olsPostgresClient, postgresClient);
    }

    public static HealthCheckRepositoryHandle createHealthCheckRepositories(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        OntologyRepository repository = new OntologyRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new HealthCheckRepositoryHandle(repository, olsPostgresClient, postgresClient);
    }

    public static TextTaggerRepositoryHandle createTextTaggerRepositories(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        TextTaggerService textTaggerService = new TextTaggerService();
        ReflectionTestUtils.setField(textTaggerService, "postgresClient", postgresClient);

        return new TextTaggerRepositoryHandle(textTaggerService, searchClient, postgresClient);
    }

    /**
     * Writes {@code plaintextPayload} into a new Postgres Large Object (gzip-compressed, exactly
     * as {@link TextTaggerService#downloadTextTaggerDb()}'s read path expects -- it wraps the
     * Large Object's input stream in a {@code GZIPInputStream}) and inserts a row into
     * {@code ols_text_tagger} pointing at it, via the real {@code LargeObjectManager} API
     * ({@code conn.unwrap(PGConnection.class).getLargeObjectAPI()}), matching production's own
     * write-side contract for that table exactly. {@code ols_text_tagger} has a single column,
     * {@code tagger_db_oid} (see {@code dataload/create_postgres_schema.py}), and
     * {@code downloadTextTaggerDb()}'s query is {@code LIMIT 1}, so callers must not call this
     * more than once against the same database.
     */
    public static void insertTextTaggerLargeObject(PostgresClient postgresClient, String plaintextPayload) {
        try (Connection conn = postgresClient.getConnection()) {
            conn.setAutoCommit(false); // required for the Large Object API, same as production code
            byte[] gzipped = gzip(plaintextPayload);

            LargeObjectManager lom = conn.unwrap(PGConnection.class).getLargeObjectAPI();
            long oid = lom.createLO(LargeObjectManager.READWRITE);
            LargeObject obj = lom.open(oid, LargeObjectManager.WRITE);
            obj.write(gzipped);
            obj.close();

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO ols_text_tagger (tagger_db_oid) VALUES (?)")) {
                ps.setLong(1, oid);
                ps.executeUpdate();
            }
            conn.commit();
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Failed to insert ols_text_tagger large object fixture", e);
        }
    }

    /**
     * Wires {@link ClassRepository}, {@link PropertyRepository}, the real, unconfigured
     * {@link EmbeddingServiceClient} bean, and the {@link OlsPostgresClient} they all share, against
     * disposable Postgres. The embedding client is returned uninitialized (matching the
     * {@code TextTaggerRepositoryHandle} precedent): call {@code embeddingServiceClient().init()}
     * explicitly once, from the test's {@code @BeforeAll}, before using it. {@code init()} only runs
     * a synchronous {@code SELECT} against {@code ols_pca_models} (empty in this fixture) and never
     * throws, so this is safe to call exactly once per handle.
     */
    public static V2LLMRepositoryHandle createV2LLMRepositories(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        ClassRepository classRepository = new ClassRepository();
        ReflectionTestUtils.setField(classRepository, "searchClient", searchClient);
        ReflectionTestUtils.setField(classRepository, "postgresClient", olsPostgresClient);

        PropertyRepository propertyRepository = new PropertyRepository();
        ReflectionTestUtils.setField(propertyRepository, "searchClient", searchClient);
        ReflectionTestUtils.setField(propertyRepository, "postgresClient", olsPostgresClient);

        EmbeddingServiceClient embeddingServiceClient = new EmbeddingServiceClient();
        ReflectionTestUtils.setField(embeddingServiceClient, "postgresClient", postgresClient);

        return new V2LLMRepositoryHandle(
                classRepository, propertyRepository, embeddingServiceClient, olsPostgresClient, postgresClient);
    }

    /**
     * Wires the real {@link EmbeddingServiceClient} bean against disposable Postgres carrying the
     * {@code ols_pca_models} fixture loaded by {@link #initializeEmbeddingServiceClientDatabase}.
     * Unlike {@link #createV2LLMRepositories} (whose fixture never populates {@code ols_pca_models},
     * so its client is deliberately returned uninitialized), this factory calls {@code init()}
     * eagerly so the caller observes the real Postgres-backed {@code loadPcaModels()} result
     * immediately, before the container/handle are used for assertions.
     */
    public static EmbeddingServiceClientRepositoryHandle createEmbeddingServiceClientRepositories(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);

        EmbeddingServiceClient embeddingServiceClient = new EmbeddingServiceClient();
        ReflectionTestUtils.setField(embeddingServiceClient, "postgresClient", postgresClient);
        embeddingServiceClient.init();

        return new EmbeddingServiceClientRepositoryHandle(embeddingServiceClient, postgresClient);
    }

    /**
     * Wires a plain {@link PostgresClient} against disposable Postgres carrying the
     * {@code JooqSupportIT} fixture loaded by {@link #initializeJooqSupportDatabase}.
     * {@code JooqSupport} itself is a static-method utility with no Spring bean of its own (see its
     * class Javadoc), so unlike every other handle in this class there is no repository/service
     * instance to construct here -- the raw {@link PostgresClient} is enough for
     * {@code JooqSupportIT} to open a connection, get a {@code DSLContext} via
     * {@link PostgresClient#dsl}, and execute queries built directly with {@code JooqSupport}'s
     * methods.
     */
    public static JooqSupportRepositoryHandle createJooqSupportRepositories(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        return new JooqSupportRepositoryHandle(postgresClient);
    }

    public static V1RepositoryHandle createV1Repository(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        V1OntologyRepository repository = new V1OntologyRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        return new V1RepositoryHandle(repository, postgresClient);
    }

    public static SearchClientHandle createSearchClient(PostgreSQLContainer<?> container) {
        return createSearchClient(container, "public");
    }

    public static SearchClientHandle createSearchClient(PostgreSQLContainer<?> container, String schema) {
        PostgresClient postgresClient = createPostgresClient(container, schema);
        return new SearchClientHandle(createSearchClient(postgresClient), postgresClient);
    }

    public static EntityRepositoryHandle createEntityRepository(PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        EntityRepository repository = new EntityRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        return new EntityRepositoryHandle(repository, postgresClient);
    }

    public static V1TermRepositoryHandle createV1TermRepository(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        V1TermRepository repository = new V1TermRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        return new V1TermRepositoryHandle(repository, postgresClient);
    }

    public static PropertyRepositoryHandle createPropertyRepository(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        PropertyRepository repository = new PropertyRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new PropertyRepositoryHandle(repository, postgresClient);
    }

    public static V1PropertyRepositoryHandle createV1PropertyRepository(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        V1PropertyRepository repository = new V1PropertyRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new V1PropertyRepositoryHandle(repository, postgresClient);
    }

    public static ClassRepositoryHandle createClassRepository(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        ClassRepository repository = new ClassRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new ClassRepositoryHandle(repository, postgresClient);
    }

    public static IndividualRepositoryHandle createIndividualRepository(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        IndividualRepository repository = new IndividualRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new IndividualRepositoryHandle(repository, postgresClient);
    }

    public static V1IndividualRepositoryHandle createV1IndividualRepository(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        V1IndividualRepository repository = new V1IndividualRepository();
        ReflectionTestUtils.setField(repository, "searchClient", searchClient);
        ReflectionTestUtils.setField(repository, "postgresClient", olsPostgresClient);
        return new V1IndividualRepositoryHandle(repository, postgresClient);
    }

    public static V1OntologyIndividualRepositoryHandle createV1OntologyIndividualRepositories(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        V1IndividualRepository individualRepository = new V1IndividualRepository();
        ReflectionTestUtils.setField(individualRepository, "searchClient", searchClient);
        ReflectionTestUtils.setField(individualRepository, "postgresClient", olsPostgresClient);

        V1JsTreeRepository jsTreeRepository = new V1JsTreeRepository();
        ReflectionTestUtils.setField(jsTreeRepository, "postgresClient", olsPostgresClient);

        return new V1OntologyIndividualRepositoryHandle(
                individualRepository, jsTreeRepository, postgresClient);
    }

    public static V1OntologyPropertyRepositoryHandle createV1OntologyPropertyRepositories(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        V1PropertyRepository propertyRepository = new V1PropertyRepository();
        ReflectionTestUtils.setField(propertyRepository, "searchClient", searchClient);
        ReflectionTestUtils.setField(propertyRepository, "postgresClient", olsPostgresClient);

        V1JsTreeRepository jsTreeRepository = new V1JsTreeRepository();
        ReflectionTestUtils.setField(jsTreeRepository, "postgresClient", olsPostgresClient);

        return new V1OntologyPropertyRepositoryHandle(
                propertyRepository, jsTreeRepository, postgresClient);
    }

    public static V1OntologyTermRepositoryHandle createV1OntologyTermRepositories(
            PostgreSQLContainer<?> container) {
        PostgresClient postgresClient = createPostgresClient(container);
        OlsSearchClient searchClient = createSearchClient(postgresClient);

        OlsPostgresClient olsPostgresClient = new OlsPostgresClient();
        ReflectionTestUtils.setField(olsPostgresClient, "postgresClient", postgresClient);

        V1TermRepository termRepository = new V1TermRepository();
        ReflectionTestUtils.setField(termRepository, "searchClient", searchClient);
        ReflectionTestUtils.setField(termRepository, "postgresClient", olsPostgresClient);

        V1JsTreeRepository jsTreeRepository = new V1JsTreeRepository();
        ReflectionTestUtils.setField(jsTreeRepository, "postgresClient", olsPostgresClient);

        V1GraphRepository graphRepository = new V1GraphRepository();
        ReflectionTestUtils.setField(graphRepository, "postgresClient", postgresClient);

        return new V1OntologyTermRepositoryHandle(
                termRepository, jsTreeRepository, graphRepository, postgresClient);
    }

    private static PostgresClient createPostgresClient(PostgreSQLContainer<?> container) {
        return createPostgresClient(container, "public");
    }

    private static PostgresClient createPostgresClient(PostgreSQLContainer<?> container, String schema) {
        PostgresClient postgresClient = new PostgresClient();
        ReflectionTestUtils.setField(postgresClient, "host", container.getHost());
        ReflectionTestUtils.setField(postgresClient, "port", container.getMappedPort(5432));
        ReflectionTestUtils.setField(postgresClient, "database", container.getDatabaseName());
        ReflectionTestUtils.setField(postgresClient, "user", container.getUsername());
        ReflectionTestUtils.setField(postgresClient, "password", container.getPassword());
        ReflectionTestUtils.setField(postgresClient, "schema", schema);
        ReflectionTestUtils.setField(postgresClient, "maxPoolSize", MAX_POOL_SIZE);
        ReflectionTestUtils.setField(postgresClient, "minIdle", 0);
        postgresClient.init();
        return postgresClient;
    }

    private static OlsSearchClient createSearchClient(PostgresClient postgresClient) {
        OlsSearchClient searchClient = new OlsSearchClient();
        ReflectionTestUtils.setField(searchClient, "postgresClient", postgresClient);
        return searchClient;
    }

    private static void executeProductionSchema(Connection connection)
            throws IOException, InterruptedException, SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(generateProductionSchema());
        }
    }

    public static void materializeTreeRelationshipKinds(Connection connection)
            throws IOException, InterruptedException, SQLException {
        String sql = generateProductionSchema("--with-tree-relationship-kinds");
        String marker = "-- SECTION: tree_relationship_kinds\n";
        int start = sql.indexOf(marker);
        if (start < 0) {
            throw new IllegalStateException("Missing production tree relationship kinds section");
        }
        int end = sql.indexOf("-- SECTION:", start + marker.length());
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql.substring(start + marker.length(), end < 0 ? sql.length() : end));
        }
    }

    private static String generateProductionSchema(String... options) throws IOException, InterruptedException {
        Path repositoryRoot = Path.of(System.getProperty("maven.multiModuleProjectDirectory", ".."));
        Path schemaGenerator = repositoryRoot.resolve("dataload/create_postgres_schema.py").normalize();
        if (!Files.isRegularFile(schemaGenerator)) {
            throw new IllegalStateException("Production schema generator not found: " + schemaGenerator);
        }

        ProcessBuilder processBuilder = new ProcessBuilder();
        processBuilder.command().add("python3");
        processBuilder.command().add(schemaGenerator.toString());
        for (String property : FILTER_PROPERTIES) {
            processBuilder.command().add("--filter-property");
            processBuilder.command().add(property);
        }
        processBuilder.command().addAll(List.of(options));
        Process process = processBuilder.start();
        String sql;
        String error;
        try (InputStream stdout = process.getInputStream(); InputStream stderr = process.getErrorStream()) {
            sql = new String(stdout.readAllBytes(), StandardCharsets.UTF_8);
            error = new String(stderr.readAllBytes(), StandardCharsets.UTF_8);
        }
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException(
                    "Production schema generator exited with " + exitCode + ": " + error);
        }

        return sql;
    }

    private static void loadOntologyFixture(Connection connection) throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(
                "/fixtures/ontologies/ontology-fixture.json")) {
            if (stream == null) {
                throw new IllegalStateException("Ontology integration fixture is missing");
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, definition,
                    search_type, is_defining_ontology, filter_tags, filter_domain,
                    "filter_http://example.org/category")
                VALUES (?, 'Ontology', ?, ?, ?, ?, ?, ?, 'ontology', TRUE, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (JsonElement element : fixture.getAsJsonArray("records")) {
                JsonObject record = element.getAsJsonObject();
                statement.setString(1, record.get("id").getAsString());
                statement.setString(2, record.get("iri").getAsString());
                statement.setString(3, record.get("ontologyId").getAsString());
                statement.setBytes(4, gzip(record.getAsJsonObject("json").toString()));
                statement.setBoolean(5, record.get("isObsolete").getAsBoolean());
                statement.setArray(6, textArray(connection, record.getAsJsonArray("label")));
                statement.setArray(7, textArray(connection, record.getAsJsonArray("definition")));
                statement.setArray(8, textArray(connection, record.getAsJsonArray("tags")));
                statement.setArray(9, textArray(connection, record.getAsJsonArray("domain")));
                statement.setArray(10, textArray(
                        connection,
                        record.getAsJsonArray("http://example.org/category")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static void loadEntityFixture(Connection connection) throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(
                "/fixtures/entities/entity-fixture.json")) {
            if (stream == null) {
                throw new IllegalStateException("Entity integration fixture is missing");
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, search_type,
                    short_form, curie, obo_id, synonym, definition, is_defining_ontology,
                    subset, related_to, label_for_suggest, filter_tags, filter_domain,
                    "filter_http://example.org/category")
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (JsonElement element : fixture.getAsJsonArray("records")) {
                JsonObject record = element.getAsJsonObject();
                statement.setString(1, record.get("id").getAsString());
                statement.setString(2, record.get("databaseType").getAsString());
                statement.setString(3, record.get("iri").getAsString());
                statement.setString(4, record.get("ontologyId").getAsString());
                statement.setBytes(5, gzip(record.getAsJsonObject("json").toString()));
                statement.setBoolean(6, record.get("isObsolete").getAsBoolean());
                statement.setArray(7, textArray(connection, record.getAsJsonArray("label")));
                statement.setString(8, record.get("searchType").getAsString());
                statement.setString(9, record.get("shortForm").getAsString());
                statement.setString(10, record.get("curie").getAsString());
                statement.setString(11, record.get("curie").getAsString());
                statement.setArray(12, textArray(connection, record.getAsJsonArray("synonym")));
                statement.setArray(13, textArray(connection, record.getAsJsonArray("definition")));
                statement.setBoolean(14, record.get("isDefiningOntology").getAsBoolean());
                statement.setArray(15, textArray(connection, record.getAsJsonArray("subset")));
                statement.setArray(16, textArray(connection, record.getAsJsonArray("relatedTo")));
                statement.setString(17, record.getAsJsonArray("label").get(0).getAsString());
                statement.setArray(18, textArray(connection, record.getAsJsonArray("tags")));
                statement.setArray(19, textArray(connection, record.getAsJsonArray("domain")));
                statement.setArray(20, textArray(
                        connection,
                        record.getAsJsonArray("http://example.org/category")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
        }
    }

    private static void loadAutosuggestFixture(Connection connection) throws IOException, SQLException {
        String sql = "INSERT INTO ols_autosuggest (ontology_id, string) VALUES (?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            addAutosuggestRecords(statement, "/fixtures/ontologies/ontology-fixture.json");
            addAutosuggestRecords(statement, "/fixtures/entities/entity-fixture.json");
            statement.executeBatch();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_autosuggest");
        }
    }

    private static void addAutosuggestRecords(PreparedStatement statement, String resource)
            throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("Autosuggest integration fixture is missing: " + resource);
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        for (JsonElement element : fixture.getAsJsonArray("records")) {
            JsonObject record = element.getAsJsonObject();
            Set<String> values = new HashSet<>();
            addAutosuggestValues(record.getAsJsonArray("label"), values);
            if (record.has("synonym")) {
                addAutosuggestValues(record.getAsJsonArray("synonym"), values);
            }
            for (String value : values) {
                if (!value.isEmpty()) {
                    statement.setString(1, record.get("ontologyId").getAsString());
                    statement.setString(2, value);
                    statement.addBatch();
                }
            }
        }
    }

    private static void addAutosuggestValues(JsonArray values, Set<String> destination) {
        for (JsonElement value : values) {
            destination.add(value.getAsString());
        }
    }

    private static void loadPropertyFixture(Connection connection) throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(
                "/fixtures/properties/property-fixture.json")) {
            if (stream == null) {
                throw new IllegalStateException("Property integration fixture is missing");
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, search_type,
                    short_form, curie, obo_id, synonym, definition, is_defining_ontology,
                    subset, related_to, direct_parents, direct_ancestors,
                    has_direct_parents, has_hierarchical_parents, label_for_suggest,
                    filter_tags, filter_domain, "filter_http://example.org/category")
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (JsonElement element : fixture.getAsJsonArray("records")) {
                JsonObject record = element.getAsJsonObject();
                statement.setString(1, record.get("id").getAsString());
                statement.setString(2, record.get("databaseType").getAsString());
                statement.setString(3, record.get("iri").getAsString());
                statement.setString(4, record.get("ontologyId").getAsString());
                statement.setBytes(5, gzip(record.getAsJsonObject("json").toString()));
                statement.setBoolean(6, record.get("isObsolete").getAsBoolean());
                statement.setArray(7, textArray(connection, record.getAsJsonArray("label")));
                statement.setString(8, record.get("searchType").getAsString());
                statement.setString(9, record.get("shortForm").getAsString());
                statement.setString(10, record.get("curie").getAsString());
                statement.setString(11, record.get("curie").getAsString());
                statement.setArray(12, textArray(connection, record.getAsJsonArray("synonym")));
                statement.setArray(13, textArray(connection, record.getAsJsonArray("definition")));
                statement.setBoolean(14, record.get("isDefiningOntology").getAsBoolean());
                statement.setArray(15, textArray(connection, record.getAsJsonArray("subset")));
                statement.setArray(16, textArray(connection, record.getAsJsonArray("relatedTo")));
                statement.setArray(17, textArray(connection, record.getAsJsonArray("directParents")));
                statement.setArray(18, textArray(connection, record.getAsJsonArray("directAncestors")));
                statement.setBoolean(19, !record.getAsJsonArray("directParents").isEmpty());
                statement.setBoolean(20, false);
                statement.setString(21, record.getAsJsonArray("label").get(0).getAsString());
                statement.setArray(22, textArray(connection, record.getAsJsonArray("tags")));
                statement.setArray(23, textArray(connection, record.getAsJsonArray("domain")));
                statement.setArray(24, textArray(
                        connection,
                        record.getAsJsonArray("http://example.org/category")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
        }
    }

    private static void loadClassFixture(Connection connection) throws IOException, SQLException {
        loadClassFixtureFrom(connection, "/fixtures/classes/class-fixture.json");
    }

    private static void loadClassFixtureFrom(Connection connection, String resourcePath)
            throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("Class integration fixture is missing: " + resourcePath);
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, search_type,
                    short_form, curie, obo_id, synonym, definition, is_defining_ontology,
                    subset, related_to, direct_parents, hierarchical_parents,
                    direct_ancestors, hierarchical_ancestors,
                    has_direct_parents, has_hierarchical_parents, is_preferred_root,
                    label_for_suggest,
                    filter_tags, filter_domain, "filter_http://example.org/category")
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (JsonElement element : fixture.getAsJsonArray("records")) {
                JsonObject record = element.getAsJsonObject();
                statement.setString(1, record.get("id").getAsString());
                statement.setString(2, record.get("databaseType").getAsString());
                statement.setString(3, record.get("iri").getAsString());
                statement.setString(4, record.get("ontologyId").getAsString());
                statement.setBytes(5, gzip(record.getAsJsonObject("json").toString()));
                statement.setBoolean(6, record.get("isObsolete").getAsBoolean());
                statement.setArray(7, textArray(connection, record.getAsJsonArray("label")));
                statement.setString(8, record.get("searchType").getAsString());
                statement.setString(9, record.get("shortForm").getAsString());
                statement.setString(10, record.get("curie").getAsString());
                statement.setString(11, record.get("curie").getAsString());
                statement.setArray(12, textArray(connection, record.getAsJsonArray("synonym")));
                statement.setArray(13, textArray(connection, record.getAsJsonArray("definition")));
                statement.setBoolean(14, record.get("isDefiningOntology").getAsBoolean());
                statement.setArray(15, textArray(connection, record.getAsJsonArray("subset")));
                statement.setArray(16, textArray(connection, record.getAsJsonArray("relatedTo")));
                statement.setArray(17, textArray(connection, record.getAsJsonArray("directParents")));
                statement.setArray(18, textArray(connection, record.getAsJsonArray("hierarchicalParents")));
                statement.setArray(19, textArray(connection, record.getAsJsonArray("directAncestors")));
                statement.setArray(20, textArray(connection, record.getAsJsonArray("hierarchicalAncestors")));
                statement.setBoolean(21, !record.getAsJsonArray("directParents").isEmpty());
                statement.setBoolean(22, !record.getAsJsonArray("hierarchicalParents").isEmpty());
                statement.setBoolean(23, record.has("isPreferredRoot")
                        && record.get("isPreferredRoot").getAsBoolean());
                statement.setString(24, record.getAsJsonArray("label").get(0).getAsString());
                statement.setArray(25, textArray(connection, record.getAsJsonArray("tags")));
                statement.setArray(26, textArray(connection, record.getAsJsonArray("domain")));
                statement.setArray(27, textArray(
                        connection,
                        record.getAsJsonArray("http://example.org/category")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
        }
    }

    private static void loadGraphFixture(Connection connection) throws IOException, SQLException {
        loadGraphFixture(connection, "/fixtures/graph/graph-fixture.json",
                "Graph-traversal integration fixture is missing");
    }

    private static void loadV1GraphFixture(Connection connection) throws IOException, SQLException {
        loadGraphFixture(connection, "/fixtures/v1graph/v1-graph-fixture.json",
                "V1GraphRepository integration fixture is missing");
    }

    private static void loadGraphFixture(Connection connection, String fixtureResource,
            String missingFixtureMessage) throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(
                fixtureResource)) {
            if (stream == null) {
                throw new IllegalStateException(missingFixtureMessage);
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, search_type,
                    short_form, curie, obo_id, synonym, definition, is_defining_ontology,
                    subset, related_to, direct_parents, hierarchical_parents,
                    direct_ancestors, hierarchical_ancestors,
                    has_direct_parents, has_hierarchical_parents,
                    label_for_suggest, filter_tags, filter_domain,
                    "filter_http://example.org/category")
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (JsonElement element : fixture.getAsJsonArray("records")) {
                JsonObject record = element.getAsJsonObject();
                statement.setString(1, record.get("id").getAsString());
                statement.setString(2, record.get("databaseType").getAsString());
                statement.setString(3, record.get("iri").getAsString());
                statement.setString(4, record.get("ontologyId").getAsString());
                statement.setBytes(5, gzip(record.getAsJsonObject("json").toString()));
                statement.setBoolean(6, record.get("isObsolete").getAsBoolean());
                statement.setArray(7, textArray(connection, record.getAsJsonArray("label")));
                statement.setString(8, record.get("searchType").getAsString());
                statement.setString(9, record.get("shortForm").getAsString());
                statement.setString(10, record.get("curie").getAsString());
                statement.setString(11, record.get("curie").getAsString());
                statement.setArray(12, textArray(connection, record.getAsJsonArray("synonym")));
                statement.setArray(13, textArray(connection, record.getAsJsonArray("definition")));
                statement.setBoolean(14, record.get("isDefiningOntology").getAsBoolean());
                statement.setArray(15, textArray(connection, record.getAsJsonArray("subset")));
                statement.setArray(16, textArray(connection, record.getAsJsonArray("relatedTo")));
                statement.setArray(17, textArray(connection, record.getAsJsonArray("directParents")));
                statement.setArray(18, textArray(connection, record.getAsJsonArray("hierarchicalParents")));
                statement.setArray(19, textArray(connection, record.getAsJsonArray("directAncestors")));
                statement.setArray(20, textArray(connection, record.getAsJsonArray("hierarchicalAncestors")));
                statement.setBoolean(21, !record.getAsJsonArray("directParents").isEmpty());
                statement.setBoolean(22, !record.getAsJsonArray("hierarchicalParents").isEmpty());
                statement.setString(23, record.getAsJsonArray("label").get(0).getAsString());
                statement.setArray(24, textArray(connection, record.getAsJsonArray("tags")));
                statement.setArray(25, textArray(connection, record.getAsJsonArray("domain")));
                statement.setArray(26, textArray(
                        connection,
                        record.getAsJsonArray("http://example.org/category")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
        }
    }

    private static void loadIndividualFixture(Connection connection) throws IOException, SQLException {
        loadIndividualFixtureFrom(connection, "/fixtures/individuals/individual-fixture.json");
    }

    private static void loadIndividualFixtureFrom(Connection connection, String resourcePath)
            throws IOException, SQLException {
        JsonObject fixture;
        try (InputStream stream = PostgresIntegrationTestSupport.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("Individual integration fixture is missing: " + resourcePath);
            }
            fixture = JsonParser.parseReader(
                    new java.io.InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }

        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, search_type,
                    short_form, curie, obo_id, synonym, definition, is_defining_ontology,
                    subset, related_to, direct_parents, hierarchical_parents,
                    direct_ancestors, hierarchical_ancestors,
                    label_for_suggest, filter_tags, filter_domain,
                    "filter_http://example.org/category",
                    "filter_http://www.w3.org/1999/02/22-rdf-syntax-ns#type")
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (JsonElement element : fixture.getAsJsonArray("records")) {
                JsonObject record = element.getAsJsonObject();
                statement.setString(1, record.get("id").getAsString());
                statement.setString(2, record.get("databaseType").getAsString());
                statement.setString(3, record.get("iri").getAsString());
                statement.setString(4, record.get("ontologyId").getAsString());
                statement.setBytes(5, gzip(record.getAsJsonObject("json").toString()));
                statement.setBoolean(6, record.get("isObsolete").getAsBoolean());
                statement.setArray(7, textArray(connection, record.getAsJsonArray("label")));
                statement.setString(8, record.get("searchType").getAsString());
                statement.setString(9, record.get("shortForm").getAsString());
                statement.setString(10, record.get("curie").getAsString());
                statement.setString(11, record.get("curie").getAsString());
                statement.setArray(12, textArray(connection, record.getAsJsonArray("synonym")));
                statement.setArray(13, textArray(connection, record.getAsJsonArray("definition")));
                statement.setBoolean(14, record.get("isDefiningOntology").getAsBoolean());
                statement.setArray(15, textArray(connection, record.getAsJsonArray("subset")));
                statement.setArray(16, textArray(connection, record.getAsJsonArray("relatedTo")));
                statement.setArray(17, textArray(connection, record.getAsJsonArray("directParents")));
                statement.setArray(18, textArray(connection, record.getAsJsonArray("hierarchicalParents")));
                statement.setArray(19, textArray(connection, record.getAsJsonArray("directAncestors")));
                statement.setArray(20, textArray(connection, record.getAsJsonArray("hierarchicalAncestors")));
                statement.setString(21, record.getAsJsonArray("label").get(0).getAsString());
                statement.setArray(22, textArray(connection, record.getAsJsonArray("tags")));
                statement.setArray(23, textArray(connection, record.getAsJsonArray("domain")));
                statement.setArray(24, textArray(
                        connection,
                        record.getAsJsonArray("http://example.org/category")));
                statement.setArray(25, textArray(
                        connection,
                        record.getAsJsonArray("http://www.w3.org/1999/02/22-rdf-syntax-ns#type")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
        }
    }

    /**
     * Five hand-picked {@code ols_entities} rows for {@code JooqSupportIT}, all under
     * {@link #JOOQ_SUPPORT_ONTOLOGY_ID}:
     * <ul>
     *   <li>{@code cancer_upper} / {@code cancer_lower} -- identical labels except for case
     *       ({@code "Cancer"} vs {@code "cancer"}), for contrasting {@code arrayContains} (exact,
     *       case-sensitive) against {@code arrayContainsCaseInsensitive}. Distinct, non-overlapping
     *       {@code curated_from_sources} values double as the {@code unnest} fixture.</li>
     *   <li>{@code diabetes_parent} / {@code diabetes_child} -- a real {@code direct_parents}
     *       relationship (child points at parent's iri), for {@code arrayContains(Field,Field)}'s
     *       {@code = ANY} join form and {@code arrayContainsField}'s {@code @>} join form. The
     *       child's {@code "Sugar Diabetes"} synonym and both rows' {@code "Diabet..."}-prefixed
     *       {@code label_for_suggest} feed the trigram/full-text-search methods.</li>
     *   <li>{@code fulltext_control} -- shares no words with the other four rows (deliberately no
     *       "cancer"/"diabetes"), so it is a genuine non-match control for the trigram and
     *       tsquery-based methods rather than an accidental partial match.</li>
     * </ul>
     */
    private static void loadJooqSupportEntityFixture(Connection connection) throws IOException, SQLException {
        insertJooqSupportEntity(connection, "jst+class+cancer_upper", "http://example.org/JST_CANCER_UPPER",
                new String[] {"Cancer"}, new String[0], new String[0], new String[0],
                new String[] {"pubmed", "hpo"}, "Cancer", true);
        insertJooqSupportEntity(connection, "jst+class+cancer_lower", "http://example.org/JST_CANCER_LOWER",
                new String[] {"cancer"}, new String[0], new String[0], new String[0],
                new String[] {"orphanet"}, "cancer", false);
        insertJooqSupportEntity(connection, "jst+class+diabetes_parent", "http://example.org/JST_DIABETES_PARENT",
                new String[] {"Diabetes"}, new String[0], new String[0], new String[0],
                new String[0], "Diabetes", true);
        insertJooqSupportEntity(connection, "jst+class+diabetes_child", "http://example.org/JST_DIABETES_CHILD",
                new String[] {"Diabetes Mellitus"}, new String[] {"Sugar Diabetes"}, new String[0],
                new String[] {"http://example.org/JST_DIABETES_PARENT"}, new String[0],
                "Diabetes Mellitus", false);
        insertJooqSupportEntity(connection, "jst+class+fulltext_control", "http://example.org/JST_FULLTEXT_CONTROL",
                new String[] {"Malignant Neoplastic Disease"}, new String[] {"Neoplastic Growth"},
                new String[] {"Abnormal cell proliferation in tissue"}, new String[0], new String[0],
                "Malignant Neoplastic Disease", true);
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
        }
    }

    private static void insertJooqSupportEntity(
            Connection connection, String id, String iri, String[] label, String[] synonym, String[] definition,
            String[] directParents, String[] curatedFromSources, String labelForSuggest,
            boolean isDefiningOntology) throws IOException, SQLException {
        String sql = """
                INSERT INTO ols_entities (
                    id, type, iri, ontology_id, _json, is_obsolete, label, synonym, definition,
                    direct_parents, curated_from_sources, label_for_suggest, is_defining_ontology)
                VALUES (?, 'Class', ?, ?, ?, FALSE, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            statement.setString(2, iri);
            statement.setString(3, JOOQ_SUPPORT_ONTOLOGY_ID);
            statement.setBytes(4, gzip("{}"));
            statement.setArray(5, connection.createArrayOf("text", label));
            statement.setArray(6, connection.createArrayOf("text", synonym));
            statement.setArray(7, connection.createArrayOf("text", definition));
            statement.setArray(8, connection.createArrayOf("text", directParents));
            statement.setArray(9, connection.createArrayOf("text", curatedFromSources));
            statement.setString(10, labelForSuggest);
            statement.setBoolean(11, isDefiningOntology);
            statement.executeUpdate();
        }
    }

    /**
     * Adds a 4-dimensional {@code embedding_<model>} vector column to {@code ols_embedding_nodes}
     * (same mechanism as {@link #loadV2LlmEmbeddingFixture}, under
     * {@link #JOOQ_SUPPORT_EMBEDDING_MODEL} instead) and inserts three rows whose pgvector cosine
     * distance ({@code <=>}) from the fixed vector {@code [1,0,0,0]} is an exact, hand-checkable
     * value: identical (distance {@code 0}), orthogonal (distance {@code 1}), and opposite
     * (distance {@code 2}) -- see {@code docs/backend-testing-strategy.md}'s "Implemented
     * JooqSupport baseline" section for the worked arithmetic.
     */
    private static void loadJooqSupportEmbeddingFixture(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE ols_embedding_nodes ADD COLUMN \"embedding_"
                    + JOOQ_SUPPORT_EMBEDDING_MODEL + "\" vector(4)");
        }
        insertJooqSupportEmbeddingNode(connection, "jst-emb-identical", "[1,0,0,0]");
        insertJooqSupportEmbeddingNode(connection, "jst-emb-orthogonal", "[0,1,0,0]");
        insertJooqSupportEmbeddingNode(connection, "jst-emb-opposite", "[-1,0,0,0]");
        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_embedding_nodes");
        }
    }

    private static void insertJooqSupportEmbeddingNode(Connection connection, String nodeId, String vectorLiteral)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ols_embedding_nodes (id, type, entity_id, ontology_id, entity_type, \"embedding_"
                        + JOOQ_SUPPORT_EMBEDDING_MODEL + "\") VALUES (?, 'LabelEmbedding', ?, ?, 'Class', ?::vector)")) {
            statement.setString(1, nodeId);
            statement.setString(2, nodeId + "-entity");
            statement.setString(3, JOOQ_SUPPORT_ONTOLOGY_ID);
            statement.setString(4, vectorLiteral);
            statement.executeUpdate();
        }
    }

    /**
     * Adds the two production embedding column families documented in
     * {@code OlsPostgresClient.sanitizeEmbeddingColumnName}/{@code sanitizeEmbeddingNodeColumnName}
     * directly via SQL (bypassing {@code dataload/create_postgres_schema.py}'s parquet-driven column
     * generation entirely, which is a dataload/production concern, not something a unit fixture
     * should invoke): {@code embeddings_<model>} (plural), one vector per entity's own embedding, on
     * {@code ols_entities}; and {@code embedding_<model>} (singular), one vector per indexed
     * label/curation embedding node, on {@code ols_embedding_nodes}.
     *
     * <p>Every vector below is a simple 4-dimensional value chosen so cosine similarity against the
     * fixed query vector {@code [1,0,0,0]} (used by every fake {@code EmbeddingServiceClient} in the
     * WIT/IT suites) is an exact, hand-checkable fraction — see
     * {@code docs/backend-testing-strategy.md}'s "Implemented V2 LLM-controller baseline" section for
     * the worked cosine-distance/similarity arithmetic each assertion relies on.</p>
     */
    private static void loadV2LlmEmbeddingFixture(Connection connection) throws IOException, SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                    "ALTER TABLE ols_entities ADD COLUMN \"embeddings_" + V2LLM_TEST_MODEL + "\" vector(4)");
            statement.execute(
                    "ALTER TABLE ols_embedding_nodes ADD COLUMN \"embedding_" + V2LLM_TEST_MODEL + "\" vector(4)");
        }

        // ols_entities."embeddings_<model>" -- one embedding per entity, read by getSimilar/
        // getSimilarity/getEmbeddingVector (the "similar to an existing entity" family).
        updateEntityEmbedding(connection, "efo+class+http://example.org/EFO_0001", "[1,0,0,0]");
        updateEntityEmbedding(connection, "efo+class+http://example.org/EFO_0002", "[0,1,0,0]");
        updateEntityEmbedding(connection, "duo+class+http://example.org/DUO_0001", "[-1,0,0,0]");
        updateEntityEmbedding(connection, "efo+property+http://example.org/EFO_0100", "[1,0,0,0]");
        updateEntityEmbedding(connection, "efo+property+http://example.org/EFO_0101", "[0,1,0,0]");

        // ols_embedding_nodes."embedding_<model>" -- one row per indexed label/curation embedding,
        // read by searchByVector/searchByVectorInOntology (the "search by an arbitrary query vector"
        // family). Vectors are distinct (not tied) against the [1,0,0,0] query so cross-type ordering
        // in the /entities/llm_search test is deterministic: EFO_0001 (sim 1.0) > EFO_I100 (sim 0.8)
        // > EFO_0100 (sim 0.6) > EFO_0002 (sim 0.0, CurationEmbedding only).
        insertEmbeddingNode(connection, "test-emb-1", "LabelEmbedding",
                "efo+class+http://example.org/EFO_0001", "[1,0,0,0]");
        insertEmbeddingNode(connection, "test-emb-2", "CurationEmbedding",
                "efo+class+http://example.org/EFO_0002", "[0,1,0,0]");
        insertEmbeddingNode(connection, "test-emb-3", "LabelEmbedding",
                "efo+property+http://example.org/EFO_0100", "[3,4,0,0]");
        insertEmbeddingNode(connection, "test-emb-4", "LabelEmbedding",
                "efo+individual+http://example.org/EFO_I100", "[4,3,0,0]");

        // An obsolete class, property and individual, as near the query as anything: only a caller who
        // asks for obsolete entities should ever see them. The class and property fixtures have one
        // each; the class fixture's only individual is not obsolete, so this one is added here.
        insertMinimalEntity(connection, "efo+individual+http://example.org/EFO_I999",
                "OntologyIndividual", "http://example.org/EFO_I999", "efo", true, true, "Obsolete individual");
        insertEmbeddingNode(connection, "test-emb-obsolete-class", "LabelEmbedding",
                "efo+class+http://example.org/EFO_1999", "[2,0,0,0]");
        insertEmbeddingNode(connection, "test-emb-obsolete-property", "LabelEmbedding",
                "efo+property+http://example.org/EFO_0199", "[2,0,0,0]");
        insertEmbeddingNode(connection, "test-emb-obsolete-individual", "LabelEmbedding",
                "efo+individual+http://example.org/EFO_I999", "[2,0,0,0]");

        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
            statement.execute("ANALYZE ols_embedding_nodes");
        }
    }

    private static void updateEntityEmbedding(Connection connection, String entityId, String vectorLiteral)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE ols_entities SET \"embeddings_" + V2LLM_TEST_MODEL + "\" = ?::vector WHERE id = ?")) {
            statement.setString(1, vectorLiteral);
            statement.setString(2, entityId);
            int updated = statement.executeUpdate();
            if (updated != 1) {
                throw new IllegalStateException(
                        "Expected exactly one ols_entities row for id " + entityId + ", updated " + updated);
            }
        }
    }

    private static void insertEmbeddingNode(
            Connection connection, String nodeId, String embeddingType, String entityId, String vectorLiteral)
            throws SQLException {
        insertEmbeddingNodeOfEntity(connection, "embedding_" + V2LLM_TEST_MODEL, nodeId, embeddingType, entityId, vectorLiteral);
    }

    /**
     * Row 1 ({@code embedding_service_client_test_model_pca2}) matches
     * {@code EmbeddingServiceClient.PCA_PATTERN} and carries a small, hand-computable 3-feature/
     * 2-component PCA model (mean {@code [1,2,3]}, components {@code [[1,0],[0,1],[1,1]]}). Row 2
     * ({@code embedding_service_client_test_model_full}) has no {@code _pca<digits>} suffix and must
     * be skipped by {@code loadPcaModels()}'s regex-filter {@code continue} branch.
     */
    private static void loadPcaModelsFixture(Connection connection) throws SQLException {
        insertPcaModel(connection, "embedding_service_client_test_model_pca2",
                "{\"mean\":[1.0,2.0,3.0],\"components\":[[1.0,0.0],[0.0,1.0],[1.0,1.0]]}");
        insertPcaModel(connection, "embedding_service_client_test_model_full",
                "{\"mean\":[0.0],\"components\":[[1.0]]}");
    }

    private static void insertPcaModel(Connection connection, String name, String modelJson) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ols_pca_models (name, model) VALUES (?, ?)")) {
            statement.setString(1, name);
            statement.setBytes(2, modelJson.getBytes(StandardCharsets.UTF_8));
            statement.executeUpdate();
        }
    }

    /**
     * Builds the dedicated fixture for {@code OlsPostgresClientEmbeddingIT} (the embedding/
     * similarity/vector-search family, i.e. this Tier B rollout's milestone 3). Three independent
     * groups of rows, each isolated under its own ontology id(s) so none can interfere with another:
     *
     * <ol>
     *   <li><b>{@code embtest}/{@code embtest2}, entity-level {@code embeddings_<model>}</b> --
     *       read by {@code getSimilar}/{@code getSimilarity}/{@code getEmbeddingVector}.
     *       {@code EMB_SOURCE} ({@code [1,0,0,0]}) is the fixed query point; {@code
     *       EMB_IDENTICAL_DIR} ({@code [2,0,0,0]}, same direction, cosine similarity 1),
     *       {@code EMB_DIAG} ({@code [4,3,0,0]}, cosine similarity 0.8, the same clean 3-4-5-ratio
     *       value already proven reliable by the {@code V2LLMController} baseline's fixture),
     *       {@code EMB_ORTHO} ({@code [0,1,0,0]}, cosine similarity 0), and {@code EMB_OPPOSITE}
     *       ({@code [-1,0,0,0]}, cosine similarity -1) give a deterministic, hand-checkable
     *       {@code getSimilar} ordering with scores 1.0/0.9/0.5/0.0.
     *       {@code EMB_OBSOLETE_ONLY} is obsolete with an embedding, proving the source lookup's own
     *       {@code is_obsolete = false} filter (not a filter on the result set, which this class does
     *       not apply). {@code EMB_NO_EMBEDDING} has no {@code embeddings_<model>} value at all.
     *       {@code EMB_VECTOR_PARSE} ({@code [-1.5,2,0,12]}) exists purely to stress
     *       {@code getEmbeddingVector}'s bracket-stripping/parsing with a leading negative decimal
     *       and a trailing two-digit integer -- values an off-by-one in the substring bounds would
     *       visibly corrupt. {@code EMB_DUP} exists twice with the identical IRI and type, once in
     *       each ontology ({@code embtest} non-defining, {@code embtest2} defining) -- proving
     *       {@code getSimilar}'s source lookup prefers the defining-ontology row (ordered by
     *       {@code is_defining_ontology DESC NULLS LAST}).</li>
     *   <li><b>{@code vectest}, node-level {@code embedding_<model>}</b> -- read by
     *       {@code searchByVector}. {@code VEC_CLASS_A}/{@code VEC_CLASS_B} are type
     *       {@code VecClass}; {@code VEC_PROPERTY_A} is type {@code VecProperty} with the same
     *       label-embedding vector as {@code VEC_CLASS_A}, present only to prove
     *       {@code hasConcreteEntityType}'s type filter actually excludes it when searching for
     *       {@code VecClass}. {@code VEC_CLASS_B} additionally has a {@code CurationEmbedding} row
     *       closer to the query than its own {@code LabelEmbedding} row, so {@code includeCurations}
     *       measurably changes its best-match score (0.5 excluded vs. 0.9 included) rather than
     *       just adding an otherwise-identical duplicate.</li>
     *   <li><b>{@code vectestonto}/{@code vectestonto2}, node-level {@code embedding_<model>}</b> --
     *       read by {@code searchByVectorInOntology}. Deliberately its own dedicated ontology pair
     *       and types ({@code VecOntoClass}/{@code VecOntoProperty}), distinct from the plain
     *       {@code searchByVector} fixture above, since that method's queries are not scoped by
     *       ontology at all: reusing {@code vectest}'s ontology id or {@code VecClass}/
     *       {@code VecProperty} types here would leak these rows into the plain fixture's result
     *       sets (and vice versa). {@code VEC_ONTO_CLASS} and {@code VEC_ONTO_PROPERTY} each exist
     *       in both ontologies with the same IRI+type; only the {@code vectestonto} (defining)
     *       copies have embedding nodes. {@code isDefiningOntology = true} against
     *       {@code vectestonto} finds the defining copies directly; {@code isDefiningOntology =
     *       false} against {@code vectestonto2} must instead join through the defining copy's
     *       embedding to return the <em>target</em> ({@code vectestonto2}) copy's own id/json -- a
     *       genuinely different query path, not the same rows relabelled. {@code VEC_ONTO_PROPERTY}
     *       has only a {@code CurationEmbedding} node (no {@code LabelEmbedding}), so it is found
     *       only when {@code includeCurations = true}.</li>
     * </ol>
     */
    private static void loadOlsPostgresClientEmbeddingFixture(Connection connection) throws IOException, SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE ols_entities ADD COLUMN \""
                    + "embeddings_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL + "\" vector(4)");
            statement.execute("ALTER TABLE ols_entities ADD COLUMN \""
                    + "embeddings_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL_PCA16 + "\" vector(4)");
            statement.execute("ALTER TABLE ols_embedding_nodes ADD COLUMN \""
                    + "embedding_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL + "\" vector(4)");
        }

        // -- getSimilar / getSimilarity / getEmbeddingVector fixture --
        insertMinimalEntity(connection, "embtest+embclass+http://example.org/EMB_SOURCE",
                "EmbClass", "http://example.org/EMB_SOURCE", "embtest", false, true, "Emb Source");
        insertMinimalEntity(connection, "embtest+embclass+http://example.org/EMB_IDENTICAL_DIR",
                "EmbClass", "http://example.org/EMB_IDENTICAL_DIR", "embtest", false, true, "Emb Identical Direction");
        insertMinimalEntity(connection, "embtest+embclass+http://example.org/EMB_DIAG",
                "EmbClass", "http://example.org/EMB_DIAG", "embtest", false, true, "Emb Diagonal");
        insertMinimalEntity(connection, "embtest+embclass+http://example.org/EMB_ORTHO",
                "EmbClass", "http://example.org/EMB_ORTHO", "embtest", false, true, "Emb Orthogonal");
        insertMinimalEntity(connection, "embtest+embclass+http://example.org/EMB_OPPOSITE",
                "EmbClass", "http://example.org/EMB_OPPOSITE", "embtest", false, true, "Emb Opposite");
        insertMinimalEntity(connection, "embtest+embobsoletesrc+http://example.org/EMB_OBSOLETE_ONLY",
                "EmbObsoleteSrc", "http://example.org/EMB_OBSOLETE_ONLY", "embtest", true, true, "Emb Obsolete Only");
        insertMinimalEntity(connection, "embtest+embnoembedding+http://example.org/EMB_NO_EMBEDDING",
                "EmbNoEmbedding", "http://example.org/EMB_NO_EMBEDDING", "embtest", false, true, "Emb No Embedding");
        // Same type as EMB_NO_EMBEDDING (unlike EMB_SOURCE, which is type EmbClass) so
        // getSimilarity's shared `type` parameter matches both sides of the pair, isolating "the
        // other entity is missing its embedding value" from an unrelated type mismatch.
        insertMinimalEntity(connection, "embtest+embnoembedding+http://example.org/EMB_NO_EMBEDDING_PARTNER",
                "EmbNoEmbedding", "http://example.org/EMB_NO_EMBEDDING_PARTNER", "embtest", false, true,
                "Emb No Embedding Partner");
        insertMinimalEntity(connection, "embtest+embvectorparse+http://example.org/EMB_VECTOR_PARSE",
                "EmbVectorParse", "http://example.org/EMB_VECTOR_PARSE", "embtest", false, true, "Emb Vector Parse");
        insertMinimalEntity(connection, "embtest+embdup+http://example.org/EMB_DUP",
                "EmbDup", "http://example.org/EMB_DUP", "embtest", false, false, "Emb Dup Non Defining");
        insertMinimalEntity(connection, "embtest2+embdup+http://example.org/EMB_DUP",
                "EmbDup", "http://example.org/EMB_DUP", "embtest2", false, true, "Emb Dup Defining");

        updateEmbeddingTestModelVector(connection, "embtest+embclass+http://example.org/EMB_SOURCE", "[1,0,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest+embclass+http://example.org/EMB_IDENTICAL_DIR", "[2,0,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest+embclass+http://example.org/EMB_DIAG", "[4,3,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest+embclass+http://example.org/EMB_ORTHO", "[0,1,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest+embclass+http://example.org/EMB_OPPOSITE", "[-1,0,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest+embobsoletesrc+http://example.org/EMB_OBSOLETE_ONLY", "[1,0,0,0]");
        // EMB_NO_EMBEDDING deliberately gets no embeddings_<model> value -- it stays NULL.
        updateEmbeddingTestModelVector(connection, "embtest+embnoembedding+http://example.org/EMB_NO_EMBEDDING_PARTNER", "[1,0,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest+embvectorparse+http://example.org/EMB_VECTOR_PARSE", "[-1.5,2,0,12]");
        updateEmbeddingTestModelVector(connection, "embtest+embdup+http://example.org/EMB_DUP", "[5,5,0,0]");
        updateEmbeddingTestModelVector(connection, "embtest2+embdup+http://example.org/EMB_DUP", "[9,0,0,0]");

        // -- searchByVector fixture --
        insertMinimalEntity(connection, "vectest+vecclass+http://example.org/VEC_CLASS_A",
                "VecClass", "http://example.org/VEC_CLASS_A", "vectest", false, true, "Vec Class A");
        insertMinimalEntity(connection, "vectest+vecclass+http://example.org/VEC_CLASS_B",
                "VecClass", "http://example.org/VEC_CLASS_B", "vectest", false, true, "Vec Class B");
        insertMinimalEntity(connection, "vectest+vecproperty+http://example.org/VEC_PROPERTY_A",
                "VecProperty", "http://example.org/VEC_PROPERTY_A", "vectest", false, true, "Vec Property A");

        insertEmbeddingNodeForTestModel(connection, "vec-node-1", "LabelEmbedding",
                "vectest+vecclass+http://example.org/VEC_CLASS_A", "[1,0,0,0]");
        insertEmbeddingNodeForTestModel(connection, "vec-node-2", "LabelEmbedding",
                "vectest+vecclass+http://example.org/VEC_CLASS_B", "[0,1,0,0]");
        insertEmbeddingNodeForTestModel(connection, "vec-node-3", "LabelEmbedding",
                "vectest+vecproperty+http://example.org/VEC_PROPERTY_A", "[1,0,0,0]");
        insertEmbeddingNodeForTestModel(connection, "vec-node-4", "CurationEmbedding",
                "vectest+vecclass+http://example.org/VEC_CLASS_B", "[4,3,0,0]");

        // -- searchByVectorInOntology fixture -- a dedicated defining/target ontology pair
        // (vectestonto/vectestonto2) and dedicated types (VecOntoClass/VecOntoProperty), distinct
        // from the plain searchByVector fixture's vectest ontology and VecClass/VecProperty types
        // above: searchByVectorInOntology's isDefiningOntology=true branch filters only by
        // ontology_id (+ type, when concrete), and its "OntologyEntity" (type-filter-disabled) test
        // cases filter only by ontology_id -- so any overlap in either ontology id or type between
        // the two fixture groups would silently leak rows from one group's assertions into the
        // other's.
        insertMinimalEntity(connection, "vectestonto+vecontoclass+http://example.org/VEC_ONTO_CLASS",
                "VecOntoClass", "http://example.org/VEC_ONTO_CLASS", "vectestonto", false, true, "Vec Onto Class");
        insertMinimalEntity(connection, "vectestonto+vecontoproperty+http://example.org/VEC_ONTO_PROPERTY",
                "VecOntoProperty", "http://example.org/VEC_ONTO_PROPERTY", "vectestonto", false, true, "Vec Onto Property");
        insertMinimalEntity(connection, "vectestonto2+vecontoclass+http://example.org/VEC_ONTO_CLASS",
                "VecOntoClass", "http://example.org/VEC_ONTO_CLASS", "vectestonto2", false, false, "Vec Onto Class Target");
        insertMinimalEntity(connection, "vectestonto2+vecontoproperty+http://example.org/VEC_ONTO_PROPERTY",
                "VecOntoProperty", "http://example.org/VEC_ONTO_PROPERTY", "vectestonto2", false, false, "Vec Onto Property Target");

        insertEmbeddingNodeForTestModel(connection, "vec-node-onto-1", "LabelEmbedding",
                "vectestonto+vecontoclass+http://example.org/VEC_ONTO_CLASS", "[1,0,0,0]");
        insertEmbeddingNodeForTestModel(connection, "vec-node-onto-2", "CurationEmbedding",
                "vectestonto+vecontoproperty+http://example.org/VEC_ONTO_PROPERTY", "[1,0,0,0]");

        try (Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE ols_entities");
            statement.execute("ANALYZE ols_embedding_nodes");
        }
    }

    /**
     * Fixture for {@code OlsPostgresClientScopedVectorSearchIT}. Every vector is chosen against the
     * query {@code [1,0,0,0]} so that scores are exact: {@code [3,4,0,0]} scores 0.8,
     * {@code [4,3,0,0]} 0.9, {@code [0,1,0,0]} 0.5, {@code [-1,0,0,0]} 0.0, and
     * {@code [1000,1,0,0]} rounds to 1.0. Four ontologies share one model's embedding column:
     *
     * <ul>
     *   <li><b>{@code hnswcrowd}</b>: 60 classes, one label row each, with 60 different vectors
     *       all within a hair of the query: nearer than every class of the ontologies searched
     *       below, and part of none of them. An HNSW scan returns the rows of its
     *       {@code hnsw.ef_search} (40) nearest vectors and stops, so a search scoped to another
     *       ontology has to get past these.</li>
     *   <li><b>{@code hnswfar}</b>: {@code FAR_A} (label, 0.8) and {@code FAR_B} (label 0.5,
     *       curation 0.9), both behind the crowd, and the property {@code FAR_P} (label, 1.0), which
     *       is the nearest row of all and has a different entity type.</li>
     *   <li><b>{@code hnswwide}</b>: {@code WIDE_SYN} has 50 label rows, all nearer than
     *       {@code WIDE_A} (0.8), {@code WIDE_B} (0.5) and {@code WIDE_C} (0.0). The first rows a
     *       scan returns for this ontology all belong to one entity.</li>
     *   <li><b>{@code hnswzero}</b>: {@code ZERO_A} (label, 0.8) and {@code ZERO_Z}, whose only
     *       vector is all zeros. Its cosine distance to anything is NaN, and pgvector does not put
     *       zero vectors in a cosine HNSW index, so this is a row an exact scan reads and an index
     *       walk cannot.</li>
     * </ul>
     *
     * <p>The indexes are the ones {@code create_postgres_schema.py} generates per embedding model.
     * It derives them from embedding parquet files, which this suite does not have, so like the
     * embedding columns themselves they are created here by hand.
     */
    private static void loadOlsPostgresClientScopedVectorSearchFixture(Connection connection)
            throws IOException, SQLException {
        String embeddingColumn = "embedding_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL;
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE ols_embedding_nodes ADD COLUMN \"" + embeddingColumn + "\" vector(4)");
        }

        for (int i = 1; i <= 60; i++) {
            String iri = "http://example.org/CROWD_" + i;
            insertMinimalEntity(connection, "hnswcrowd+hnswclass+" + iri, "HnswClass", iri, "hnswcrowd", false, true, "Crowd " + i);
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-crowd-" + i, "LabelEmbedding",
                    "hnswcrowd+hnswclass+" + iri, "[1000," + i + ",0,0]");
        }

        insertMinimalEntity(connection, "hnswfar+hnswclass+http://example.org/FAR_A",
                "HnswClass", "http://example.org/FAR_A", "hnswfar", false, true, "Far A");
        insertMinimalEntity(connection, "hnswfar+hnswclass+http://example.org/FAR_B",
                "HnswClass", "http://example.org/FAR_B", "hnswfar", false, true, "Far B");
        insertMinimalEntity(connection, "hnswfar+hnswproperty+http://example.org/FAR_P",
                "HnswProperty", "http://example.org/FAR_P", "hnswfar", false, true, "Far P");
        insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-far-a", "LabelEmbedding",
                "hnswfar+hnswclass+http://example.org/FAR_A", "[3,4,0,0]");
        insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-far-b", "LabelEmbedding",
                "hnswfar+hnswclass+http://example.org/FAR_B", "[0,1,0,0]");
        insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-far-b-curation", "CurationEmbedding",
                "hnswfar+hnswclass+http://example.org/FAR_B", "[4,3,0,0]");
        insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-far-p", "LabelEmbedding",
                "hnswfar+hnswproperty+http://example.org/FAR_P", "[1,0,0,0]");

        insertMinimalEntity(connection, "hnswwide+hnswclass+http://example.org/WIDE_SYN",
                "HnswClass", "http://example.org/WIDE_SYN", "hnswwide", false, true, "Wide Syn");
        for (int i = 1; i <= 50; i++) {
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-wide-syn-" + i, "LabelEmbedding",
                    "hnswwide+hnswclass+http://example.org/WIDE_SYN", "[1000," + i + ",0,0]");
        }
        String[][] wideOthers = {{"WIDE_A", "[3,4,0,0]"}, {"WIDE_B", "[0,1,0,0]"}, {"WIDE_C", "[-1,0,0,0]"}};
        for (String[] other : wideOthers) {
            String iri = "http://example.org/" + other[0];
            insertMinimalEntity(connection, "hnswwide+hnswclass+" + iri, "HnswClass", iri, "hnswwide", false, true, other[0]);
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-" + other[0].toLowerCase(), "LabelEmbedding",
                    "hnswwide+hnswclass+" + iri, other[1]);
        }

        String[][] zeros = {{"ZERO_A", "[3,4,0,0]"}, {"ZERO_Z", "[0,0,0,0]"}};
        for (String[] zero : zeros) {
            String iri = "http://example.org/" + zero[0];
            insertMinimalEntity(connection, "hnswzero+hnswclass+" + iri, "HnswClass", iri, "hnswzero", false, true, zero[0]);
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "hnsw-" + zero[0].toLowerCase(), "LabelEmbedding",
                    "hnswzero+hnswclass+" + iri, zero[1]);
        }

        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX idx_emb_olspgc_test_model_label ON ols_embedding_nodes USING hnsw (\""
                    + embeddingColumn + "\" vector_cosine_ops) WHERE type = 'LabelEmbedding'");
            statement.execute("CREATE INDEX idx_emb_olspgc_test_model_curated ON ols_embedding_nodes USING hnsw (\""
                    + embeddingColumn + "\" vector_cosine_ops) WHERE type = 'CurationEmbedding'");
            statement.execute("CREATE INDEX idx_emb_olspgc_test_model_scope ON ols_embedding_nodes "
                    + "(ontology_id, type, entity_type) WHERE \"" + embeddingColumn + "\" IS NOT NULL");
            statement.execute("ANALYZE ols_entities");
            statement.execute("ANALYZE ols_embedding_nodes");
        }
    }

    /**
     * Inserts a minimal {@code ols_entities} row: just the columns {@code OlsPostgresClient}'s
     * embedding/vector-search family actually reads (id/type/iri/ontology_id/_json/is_obsolete/
     * is_defining_ontology/label). Every other column keeps its schema default -- there is no
     * hierarchy/search behaviour under test in this fixture, so the fuller column list other
     * loaders in this file populate (direct_parents, related_to, etc.) is unnecessary here.
     */
    private static void insertMinimalEntity(
            Connection connection, String id, String type, String iri, String ontologyId,
            boolean isObsolete, boolean isDefiningOntology, String label) throws IOException, SQLException {
        String json = "{\"id\":\"" + id + "\",\"iri\":\"" + iri + "\",\"label\":\"" + label
                + "\",\"ontologyId\":\"" + ontologyId + "\"}";
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ols_entities (id, type, iri, ontology_id, _json, is_obsolete, is_defining_ontology, label) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setString(1, id);
            statement.setString(2, type);
            statement.setString(3, iri);
            statement.setString(4, ontologyId);
            statement.setBytes(5, gzip(json));
            statement.setBoolean(6, isObsolete);
            statement.setBoolean(7, isDefiningOntology);
            statement.setArray(8, connection.createArrayOf("text", new String[] {label}));
            statement.executeUpdate();
        }
    }

    /**
     * Fixture for {@code OlsPostgresClientObsoleteVectorSearchIT}, with every vector chosen against
     * the query {@code [1,0,0,0]}:
     *
     * <ul>
     *   <li>{@code OBS_1..60}, obsolete classes of {@code obsdefining}, nearly on the query. There are
     *       more of them than the 40 ({@code hnsw.ef_search}) rows one HNSW scan goes through before
     *       it stops, so a search that only filters what that scan returns finds nothing else.</li>
     *   <li>{@code LIVE_A} (score 0.8), {@code LIVE_P} (a property, score about 0.69) and {@code LIVE_B}
     *       (score 0.5): what those searches have to find behind the obsolete rows.</li>
     *   <li>{@code OBS_CURATED}, obsolete with nothing but a curation embedding, right on the query.</li>
     *   <li>{@code SYN}, {@code SYN_A} and {@code SYN_B}, a type of their own near {@code [-1,0,0,0]}.
     *       {@code SYN} has 60 label rows, the nearest 60 rows to that query, so filling a page takes
     *       more rows than entities. They are far from {@code [1,0,0,0]}, with {@code SYN_A} (score
     *       0.2) the nearest.</li>
     *   <li>{@code ZERO}, a type of its own whose only vector is all zeros, which pgvector leaves out
     *       of a cosine HNSW index: a search that returns it did not read the index.</li>
     *   <li>{@code obsimporter}, which has no embedding rows of its own, like any importing ontology,
     *       and imports {@code LIVE_A}, {@code LIVE_B} and {@code OBS_1}. Its copy of {@code LIVE_B} is
     *       obsolete there and the defining term is not.</li>
     * </ul>
     */
    private static void loadOlsPostgresClientObsoleteVectorSearchFixture(Connection connection)
            throws IOException, SQLException {
        String embeddingColumn = "embedding_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL;
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE ols_embedding_nodes ADD COLUMN \"" + embeddingColumn + "\" vector(4)");
        }

        for (int i = 1; i <= 60; i++) {
            String iri = "http://example.org/OBS_" + i;
            insertMinimalEntity(connection, "obsdefining+obsclass+" + iri, "ObsClass", iri, "obsdefining", true, true, "Obs " + i);
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "obs-" + i, "LabelEmbedding",
                    "obsdefining+obsclass+" + iri, "[1000," + i + ",0,0]");
        }
        insertMinimalEntity(connection, "obsdefining+obsclass+http://example.org/OBS_CURATED",
                "ObsClass", "http://example.org/OBS_CURATED", "obsdefining", true, true, "Obs Curated");
        insertEmbeddingNodeOfEntity(connection, embeddingColumn, "obs-curated", "CurationEmbedding",
                "obsdefining+obsclass+http://example.org/OBS_CURATED", "[1,0,0,0]");

        String[][] live = {
                {"ObsClass", "obsclass", "LIVE_A", "[3,4,0,0]"},
                {"ObsClass", "obsclass", "LIVE_B", "[0,1,0,0]"},
                {"ObsProperty", "obsproperty", "LIVE_P", "[5,0,12,0]"}};
        for (String[] entity : live) {
            String iri = "http://example.org/" + entity[2];
            insertMinimalEntity(connection, "obsdefining+" + entity[1] + "+" + iri, entity[0], iri, "obsdefining", false, true, entity[2]);
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "obs-" + entity[2].toLowerCase(), "LabelEmbedding",
                    "obsdefining+" + entity[1] + "+" + iri, entity[3]);
        }

        insertMinimalEntity(connection, "obsdefining+obssyn+http://example.org/SYN",
                "ObsSyn", "http://example.org/SYN", "obsdefining", false, true, "Syn");
        for (int i = 1; i <= 60; i++) {
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "obs-syn-" + i, "LabelEmbedding",
                    "obsdefining+obssyn+http://example.org/SYN", "[-1000," + i + ",0,0]");
        }
        String[][] synOthers = {{"SYN_A", "[-3,4,0,0]"}, {"SYN_B", "[-4,3,0,0]"}};
        for (String[] other : synOthers) {
            String iri = "http://example.org/" + other[0];
            insertMinimalEntity(connection, "obsdefining+obssyn+" + iri, "ObsSyn", iri, "obsdefining", false, true, other[0]);
            insertEmbeddingNodeOfEntity(connection, embeddingColumn, "obs-" + other[0].toLowerCase(), "LabelEmbedding",
                    "obsdefining+obssyn+" + iri, other[1]);
        }

        insertMinimalEntity(connection, "obsdefining+obszero+http://example.org/ZERO",
                "ObsZero", "http://example.org/ZERO", "obsdefining", false, true, "Zero");
        insertEmbeddingNodeOfEntity(connection, embeddingColumn, "obs-zero", "LabelEmbedding",
                "obsdefining+obszero+http://example.org/ZERO", "[0,0,0,0]");

        insertMinimalEntity(connection, "obsimporter+obsclass+http://example.org/LIVE_A",
                "ObsClass", "http://example.org/LIVE_A", "obsimporter", false, false, "LIVE_A");
        insertMinimalEntity(connection, "obsimporter+obsclass+http://example.org/LIVE_B",
                "ObsClass", "http://example.org/LIVE_B", "obsimporter", true, false, "LIVE_B");
        insertMinimalEntity(connection, "obsimporter+obsclass+http://example.org/OBS_1",
                "ObsClass", "http://example.org/OBS_1", "obsimporter", true, false, "Obs 1");

        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX idx_emb_olspgc_test_model_label ON ols_embedding_nodes USING hnsw (\""
                    + embeddingColumn + "\" vector_cosine_ops) WHERE type = 'LabelEmbedding'");
            statement.execute("CREATE INDEX idx_emb_olspgc_test_model_curated ON ols_embedding_nodes USING hnsw (\""
                    + embeddingColumn + "\" vector_cosine_ops) WHERE type = 'CurationEmbedding'");
            statement.execute("CREATE INDEX idx_emb_olspgc_test_model_scope ON ols_embedding_nodes "
                    + "(ontology_id, type, entity_type) WHERE \"" + embeddingColumn + "\" IS NOT NULL");
            statement.execute("ANALYZE ols_entities");
            statement.execute("ANALYZE ols_embedding_nodes");
        }
    }

    private static void updateEmbeddingTestModelVector(Connection connection, String entityId, String vectorLiteral)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE ols_entities SET \"embeddings_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL + "\" = ?::vector WHERE id = ?")) {
            statement.setString(1, vectorLiteral);
            statement.setString(2, entityId);
            int updated = statement.executeUpdate();
            if (updated != 1) {
                throw new IllegalStateException(
                        "Expected exactly one ols_entities row for id " + entityId + ", updated " + updated);
            }
        }
    }

    private static void insertEmbeddingNodeForTestModel(
            Connection connection, String nodeId, String embeddingType, String entityId, String vectorLiteral)
            throws SQLException {
        insertEmbeddingNodeOfEntity(connection, "embedding_" + OLS_POSTGRES_CLIENT_EMBEDDING_MODEL,
                nodeId, embeddingType, entityId, vectorLiteral);
    }

    /**
     * Inserts one {@code ols_embedding_nodes} row for an existing {@code ols_entities} row, taking
     * {@code ontology_id} and {@code entity_type} from that entity. This is the invariant
     * {@code ols_json2postgres} maintains when it writes an entity's embedding rows (GitHub issue
     * #1445) and the one {@code OlsPostgresClient.searchByVectorInOntology} relies on when it
     * filters embedding rows by ontology without joining to {@code ols_entities}.
     */
    private static void insertEmbeddingNodeOfEntity(
            Connection connection, String embeddingColumn, String nodeId, String embeddingType, String entityId,
            String vectorLiteral) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ols_embedding_nodes (id, type, entity_id, ontology_id, entity_type, \"" + embeddingColumn + "\") "
                        + "SELECT ?, ?, id, ontology_id, type, ?::vector FROM ols_entities WHERE id = ?")) {
            statement.setString(1, nodeId);
            statement.setString(2, embeddingType);
            statement.setString(3, vectorLiteral);
            statement.setString(4, entityId);
            int inserted = statement.executeUpdate();
            if (inserted != 1) {
                throw new IllegalStateException(
                        "Expected exactly one ols_entities row for id " + entityId + ", found " + inserted);
            }
        }
    }

    private static java.sql.Array textArray(Connection connection, JsonArray values) throws SQLException {
        String[] strings = new String[values.size()];
        for (int i = 0; i < values.size(); i++) {
            strings[i] = values.get(i).getAsString();
        }
        return connection.createArrayOf("text", strings);
    }

    private static byte[] gzip(String json) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    public record RepositoryHandle(
            OntologyRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record OlsPostgresClientRepositoryHandle(
            OlsPostgresClient olsPostgresClient,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record TextTaggerRepositoryHandle(
            TextTaggerService textTaggerService,
            OlsSearchClient searchClient,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            textTaggerService.destroy();
            postgresClient.close();
        }
    }

    public record V2LLMRepositoryHandle(
            ClassRepository classRepository,
            PropertyRepository propertyRepository,
            EmbeddingServiceClient embeddingServiceClient,
            OlsPostgresClient olsPostgresClient,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record EmbeddingServiceClientRepositoryHandle(
            EmbeddingServiceClient embeddingServiceClient,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1RepositoryHandle(
            V1OntologyRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record JooqSupportRepositoryHandle(
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record HealthCheckRepositoryHandle(
            OntologyRepository ontologyRepository,
            OlsPostgresClient olsPostgresClient,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record SearchClientHandle(
            OlsSearchClient searchClient,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record EntityRepositoryHandle(
            EntityRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1TermRepositoryHandle(
            V1TermRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record PropertyRepositoryHandle(
            PropertyRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1PropertyRepositoryHandle(
            V1PropertyRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record ClassRepositoryHandle(
            ClassRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record IndividualRepositoryHandle(
            IndividualRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1IndividualRepositoryHandle(
            V1IndividualRepository repository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1OntologyIndividualRepositoryHandle(
            V1IndividualRepository individualRepository,
            V1JsTreeRepository jsTreeRepository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1OntologyPropertyRepositoryHandle(
            V1PropertyRepository propertyRepository,
            V1JsTreeRepository jsTreeRepository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }

    public record V1OntologyTermRepositoryHandle(
            V1TermRepository termRepository,
            V1JsTreeRepository jsTreeRepository,
            V1GraphRepository graphRepository,
            PostgresClient postgresClient) implements AutoCloseable {

        @Override
        public void close() {
            postgresClient.close();
        }
    }
}
