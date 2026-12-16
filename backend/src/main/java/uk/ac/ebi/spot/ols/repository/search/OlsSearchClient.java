package uk.ac.ebi.spot.ols.repository.search;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.Weigher;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Record1;
import org.jooq.Result;
import org.jooq.Select;
import org.jooq.SortField;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;
import uk.ac.ebi.spot.ols.repository.postgres.JooqSupport;
import uk.ac.ebi.spot.ols.service.PostgresClient;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ExecutionException;

import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.treeReachability;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.INFORMATION_SCHEMA_COLUMNS;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.OLS_AUTOSUGGEST;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.OLS_ENTITIES;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.arrayContains;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.castAsText;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.field;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.maxTrigramCandidateLength;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.similarity;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.similarityAtLeastThreshold;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.trigramMatch;
import static uk.ac.ebi.spot.ols.repository.postgres.JooqSupport.unnest;

/**
 * Executes search queries against PostgreSQL.
 */
@Component
public class OlsSearchClient {

    private static final Logger logger = LoggerFactory.getLogger(OlsSearchClient.class);
    private static final Field<String> COLUMN_NAME = field("column_name", String.class);
    private static final Field<String> ENTITY_ID = field("id", String.class);
    private static final Field<byte[]> ENTITY_JSON = field("_json", byte[].class);
    private static final Field<String> ENTITY_IRI = field("iri", String.class);
    private static final String GROUP_HEAD_ID = "group_head_id";
    private static final String GROUP_SCORE = "group_score";
    private static final String GROUP_TOTAL = "group_total";
    private static final Field<String> LABEL_FOR_SUGGEST = field("label_for_suggest", String.class);
    private static final Field<String> STRING_VALUE = field("string", String.class);
    private static final Field<String> ONTOLOGY_ID = field("ontology_id", String.class);
    private static final Field<String> SEARCH_TYPE = field("search_type", String.class);
    private static final Field<String[]> CURATED_FROM_SOURCES = field("curated_from_sources", String[].class);

    @Autowired
    private PostgresClient postgresClient;

    private volatile Set<String> availableFilterColumns;

    /**
     * No TTL: autosuggest data only changes via a full dataload + redeploy (new pod, fresh empty
     * cache), so there's no live-reload path a time-based expiry would need to catch. A TTL here
     * would only evict still-valid hot entries and force them back through the slow fuzzy query.
     *
     * <p>Bounded by weight (total cached label rows), not entry count: {@code rows} is caller-
     * controlled up to {@code ols.search.max-rows} (1000), so a raw entry-count cap doesn't bound
     * memory — a client requesting rows=1000 across many distinct prefixes/ontology filters could
     * otherwise inflate a large maximumSize toward gigabytes. 3,000,000 rows at ~100 bytes/label is
     * a ~300MB ceiling regardless of how requests are shaped, negligible against the backend pod's
     * 10Gi/50Gi memory request/limit (see k8chart/ols4/templates/ols4-backend-deployment.yaml), and
     * covers well over 100k distinct-prefix entries at the realistic rows≈10 traffic shape.
     * recordStats() so this can be tuned from real hit-rate data instead of guessed.
     */
    private final Cache<SuggestCacheKey, List<String>> suggestCache = CacheBuilder.newBuilder()
            .maximumWeight(3_000_000)
            .weigher((Weigher<SuggestCacheKey, List<String>>) (key, value) -> value.size())
            .recordStats()
            .build();

    private Set<String> getAvailableFilterColumns() {
        if (availableFilterColumns == null) {
            synchronized (this) {
                if (availableFilterColumns == null) {
                    availableFilterColumns = loadFilterColumns();
                }
            }
        }
        return availableFilterColumns;
    }

    private Set<String> loadFilterColumns() {
        Set<String> cols = new HashSet<>();
        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            var records = dsl.select(COLUMN_NAME)
                    .from(INFORMATION_SCHEMA_COLUMNS)
                    .where(field("table_name", String.class).eq("ols_entities"))
                    .and(COLUMN_NAME.like("filter\\_%", '\\'))
                    .fetch();
            for (Record record : records) {
                cols.add(record.get(COLUMN_NAME));
            }
        } catch (SQLException e) {
            logger.warn("Failed to load filter columns: {}", e.getMessage());
        }
        return cols;
    }

    /**
     * Paginated search with faceting support.
     */
    public OlsFacetedResultsPage<JsonElement> searchPaginated(OlsSearchQuery query, Pageable pageable) {
        return searchPaginated(query, pageable, true);
    }

    /**
     * Paginated search with optional total counting. When totals are omitted, the returned total is
     * limited to the current page boundary; this mode is intended for clients such as autocomplete
     * that only consume the result elements.
     */
    public OlsFacetedResultsPage<JsonElement> searchPaginated(
            OlsSearchQuery query, Pageable pageable, boolean includeTotal) {
        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            var columns = getAvailableFilterColumns();
            String ontology = query.singleOntology();
            long total;
            List<JsonElement> results;
            if (includeTotal && ontology != null && query.isTreeRootListing() && pageable.getSort().isUnsorted()) {
                var candidates = dsl.select(ENTITY_ID, ONTOLOGY_ID, ENTITY_IRI).from(OLS_ENTITIES)
                        .where(query.buildCondition(columns, null, null, false));
                var reachable = JooqSupport.reachableTreeCandidates(candidates, ontology, query.subsetTree,
                        query.subsetMemberEligibility()).as("candidate");
                var records = JooqSupport.fetchEntityPage(dsl, dsl.select(ENTITY_ID).from(reachable),
                        List.of(field("p", "id", String.class).asc()), pageable.getOffset(), pageable.getPageSize());
                total = records.get(0).get(0, Long.class);
                results = readJsonResults(records);
            } else {
                Condition where = query.buildCondition(columns);
                Long count = includeTotal
                        ? Optional.ofNullable(dsl.selectCount().from(OLS_ENTITIES).where(where)
                                .fetchOne(0, Long.class)).orElse(0L)
                        : null;
                var records = fetchSearchPage(dsl, query, columns, where, ontology, pageable);
                results = readJsonResults(records);
                total = count != null ? count : pageable.getOffset() + results.size();
            }

            return new OlsFacetedResultsPage<>(results, executeFacets(dsl, query), pageable, total);
        } catch (SQLException e) {
            throw new RuntimeException("Search query failed", e);
        }
    }

    private Result<Record1<byte[]>> fetchSearchPage(
            DSLContext dsl, OlsSearchQuery query, Set<String> columns, Condition where,
            String ontology, Pageable pageable) {
        var types = pageable.getSort().isUnsorted() ? query.scopedPageTypes(ontology) : null;
        if (types == null) {
            return dsl.select(ENTITY_JSON).from(OLS_ENTITIES).where(where)
                    .orderBy(query.buildOrderBy(pageable.getSort()))
                    .offset(pageable.getOffset()).limit(pageable.getPageSize()).fetch();
        }

        // Only the first offset + size IDs of each disjoint type can reach the global page.
        long candidateLimit = pageable.getOffset() + pageable.getPageSize();
        Condition scope = query.buildCondition(columns, null, "type");
        var branches = types.values().stream().<Select<Record1<String>>>map(type -> dsl.select(ENTITY_ID)
                        .from(OLS_ENTITIES).where(scope.and(SEARCH_TYPE.eq(type)))
                        .orderBy(ENTITY_ID.asc()).limit(candidateLimit))
                .reduce(Select::unionAll).orElseThrow().asTable("candidate_ids");
        Field<String> candidateId = branches.field(ENTITY_ID);
        var page = dsl.select(candidateId).from(branches).orderBy(candidateId.asc())
                .offset(pageable.getOffset()).limit(pageable.getPageSize()).asTable("entity_page");

        // The primary-key lookup runs once per selected ID after the global offset and limit.
        Field<String> pageId = page.field(ENTITY_ID);
        Field<byte[]> document = DSL.field(dsl.select(ENTITY_JSON).from(OLS_ENTITIES)
                .where(ENTITY_ID.eq(pageId))).as(ENTITY_JSON);

        // Dataloads can replace the relation while the JVM is running. Check the schema in the
        // page statement, using a regclass constant bound to the same relation as its scans.
        var support = DSL.name("scoped_page_support").fields("available")
                .asMaterialized(dsl.select(scopedPageSupported(types.ignoresCase())));
        Condition useIndexedPage = DSL.field(dsl.select(support.field(0, Boolean.class)).from(support)).isTrue();
        var legacyPage = dsl.select(ENTITY_ID, ENTITY_JSON).from(OLS_ENTITIES)
                .where(where.and(useIndexedPage.not()))
                .orderBy(ENTITY_ID.asc()).offset(pageable.getOffset()).limit(pageable.getPageSize());
        var selectedPage = dsl.select(pageId, document).from(page).where(useIndexedPage)
                .unionAll(legacyPage).asTable("selected_page");
        return dsl.with(support).select(selectedPage.field(ENTITY_JSON)).from(selectedPage)
                .orderBy(selectedPage.field(ENTITY_ID).asc()).fetch();
    }

    private Condition scopedPageSupported(boolean ignoresCase) {
        Condition supported = DSL.condition("""
                EXISTS (
                    SELECT FROM pg_catalog.pg_index AS i
                    JOIN pg_catalog.pg_class AS idx ON idx.oid = i.indexrelid
                    WHERE i.indrelid = 'ols_entities'::pg_catalog.regclass
                      AND idx.relname = 'idx_ent_onto_st_obs_id'
                      AND i.indisvalid
                )
                """);
        if (ignoresCase) {
            supported = supported.and(DSL.condition("""
                    EXISTS (
                        SELECT FROM pg_catalog.pg_constraint
                        WHERE conrelid = 'ols_entities'::pg_catalog.regclass
                          AND conname = 'ols_entities_search_type_lowercase'
                          AND contype = 'c'
                          AND convalidated
                    )
                    """));
        }
        return supported;
    }

    /**
     * Get first matching result.
     */
    public JsonElement getFirst(OlsSearchQuery query) {
        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            Record record = dsl.select(ENTITY_JSON)
                    .from(OLS_ENTITIES)
                    .where(query.buildCondition(getAvailableFilterColumns()))
                    .orderBy(query.buildOrderBy())
                    .limit(1)
                    .fetchOne();

            if (record == null) {
                return null;
            }

            return JsonParser.parseString(PostgresClient.decompressJson(record.get(ENTITY_JSON)));
        } catch (SQLException e) {
            throw new RuntimeException("getFirst query failed", e);
        }
    }

    /**
     * Get counts grouped by a field, for statistics.
     */
    public Map<String, Long> getCountsByField(String fieldName) {
        Field<?> groupField = buildFacetField(null, fieldName);
        Field<String> keyField = buildFacetKeyField(null, fieldName);
        Map<String, Long> counts = new LinkedHashMap<>();

        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            var records = dsl.select(keyField, DSL.count())
                    .from(OLS_ENTITIES)
                    .groupBy(groupField)
                    .fetch();

            for (Record record : records) {
                String key = record.get(keyField);
                if (key != null) {
                    counts.put(key, record.get(1, Long.class));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Counts query failed", e);
        }

        return counts;
    }

    /**
     * Autocomplete/suggest: find entities whose label matches a prefix via trigram similarity.
     * Results are grouped by label to deduplicate.
     */
    public OlsFacetedResultsPage<JsonElement> suggest(String prefix, Pageable pageable) {
        if (prefix == null || prefix.isBlank()) {
            return new OlsFacetedResultsPage<>(List.of(), Map.of(), pageable, 0);
        }

        Field<Double> simExpr = similarity(LABEL_FOR_SUGGEST, prefix);
        Field<Double> sim = simExpr.as("sim");

        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            long count = Optional.ofNullable(dsl.select(DSL.countDistinct(LABEL_FOR_SUGGEST))
                            .from(OLS_ENTITIES)
                            .where(trigramMatch(LABEL_FOR_SUGGEST, prefix))
                            .fetchOne(0, Long.class))
                    .orElse(0L);

            Field<Integer> rn = DSL.rowNumber()
                    .over(DSL.partitionBy(LABEL_FOR_SUGGEST).orderBy(simExpr.desc(), ENTITY_ID.asc()))
                    .as("rn");
            Table<?> ranked = dsl.select(LABEL_FOR_SUGGEST, ENTITY_JSON, sim, rn)
                    .from(OLS_ENTITIES)
                    .where(trigramMatch(LABEL_FOR_SUGGEST, prefix))
                    .asTable("ranked");
            Field<byte[]> rankedJson = field("ranked", "_json", byte[].class);
            Field<String> rankedLabel = field("ranked", "label_for_suggest", String.class);
            Field<Double> rankedSim = field("ranked", "sim", Double.class);

            var records = dsl.select(rankedJson)
                    .from(ranked)
                    .where(field("ranked", "rn", Integer.class).eq(1))
                    .orderBy(rankedLabel.asc(), rankedSim.desc())
                    .limit(pageable.getPageSize())
                    .offset(pageable.getOffset())
                    .fetch();

            return new OlsFacetedResultsPage<>(readJsonResults(records, rankedJson), Map.of(), pageable, count);
        } catch (SQLException e) {
            throw new RuntimeException("Suggest query failed", e);
        }
    }

    public Map<String, Map<String, Long>> searchFacets(OlsSearchQuery query) {
        try (Connection conn = postgresClient.getConnection()) {
            return executeFacets(postgresClient.dsl(conn), query);
        } catch (SQLException e) {
            throw new RuntimeException("Facet query failed", e);
        }
    }

    private Map<String, Map<String, Long>> executeFacets(DSLContext dsl, OlsSearchQuery query) {
        Map<String, Map<String, Long>> facets = new LinkedHashMap<>();
        for (String facetField : query.facetFields) {
            facets.put(facetField, executeFacetQuery(dsl, facetField, query));
        }
        return facets;
    }

    /**
     * Execute a facet count query for a single field.
     * Uses the query's filters EXCLUDING the facet field itself (facet exclusion behavior).
     */
    private Map<String, Long> executeFacetQuery(DSLContext dsl, String facetField, OlsSearchQuery query) {
        // Synthetic facet: no physical filter_treeAncestor column is needed.
        if ("treeAncestor".equals(facetField)) {
            return executeTreeAncestorFacetQuery(dsl, query);
        }
        String column = OlsSearchQuery.resolveColumn(facetField);
        OlsSearchQuery.ColumnType colType = OlsSearchQuery.resolveColumnType(facetField);

        if (!OlsSearchQuery.isKnownColumn(facetField) && !getAvailableFilterColumns().contains(column)) {
            return Map.of();
        }

        Condition where = query.buildCondition(getAvailableFilterColumns(), null, facetField);
        Map<String, Long> counts = new LinkedHashMap<>();

        if (colType == OlsSearchQuery.ColumnType.TEXT_ARRAY) {
            Field<String[]> arrayField = field(column, String[].class);
            Table<?> facetValues = unnest(arrayField, "facet_values", "v");
            Field<String> valueField = field("facet_values", "v", String.class);
            var records = dsl.select(valueField, DSL.count())
                    .from(OLS_ENTITIES)
                    .crossJoin(facetValues)
                    .where(where)
                    .groupBy(valueField)
                    .orderBy(DSL.count().desc())
                    .fetch();

            for (Record record : records) {
                String key = record.get(valueField);
                if (key != null) {
                    counts.put(key, record.get(1, Long.class));
                }
            }
            return counts;
        }

        Field<?> facetColumn = buildFacetField(null, facetField);
        Field<String> facetKey = buildFacetKeyField(null, facetField);
        var records = dsl.select(facetKey, DSL.count())
                .from(OLS_ENTITIES)
                .where(where)
                .groupBy(facetColumn)
                .orderBy(DSL.count().desc())
                .fetch();

        for (Record record : records) {
            String key = record.get(facetKey);
            if (key != null) {
                counts.put(key, record.get(1, Long.class));
            }
        }

        return counts;
    }

    /** Counts distinct filtered members using the same complete closure as subset filtering. */
    private Map<String, Long> executeTreeAncestorFacetQuery(DSLContext dsl, OlsSearchQuery query) {
        Condition members = query.buildCondition(getAvailableFilterColumns(), "m");
        Result<Record> records = query.canUseMaterializedTreeAncestorCounts()
                ? fetchMaterializedTreeAncestorCounts(dsl, members) : null;
        if (records == null) {
            records = dsl.resultQuery("""
                    SELECT iri, count(*)
                    FROM {0} tree_reachability
                    WHERE iri <> member_iri
                    GROUP BY iri
                    ORDER BY count(*) DESC, iri
                    """, treeReachability(members, true, query.broadTreeFacetOntology())).fetch();
        }

        Map<String, Long> counts = new LinkedHashMap<>();
        for (Record record : records) {
            String iri = record.get(0, String.class);
            if (iri != null) {
                counts.put(iri, record.get(1, Long.class));
            }
        }
        return counts;
    }

    /** Returns null when this data revision has no usable materialization. */
    private Result<Record> fetchMaterializedTreeAncestorCounts(DSLContext dsl, Condition members) {
        // PostgreSQL stores the materialized view's dependency on the source relation by OID.
        // Check the relation resolved on this connection's search path, including after a schema swap.
        var activeRevision = DSL.sql("""
                (SELECT 1 FROM pg_catalog.pg_class v
                 WHERE v.oid = to_regclass('ols_tree_ancestor_counts')
                   AND v.relkind = 'm' AND v.relispopulated
                   AND has_table_privilege(v.oid, 'SELECT')
                   AND EXISTS (
                       SELECT 1 FROM pg_catalog.pg_rewrite r
                       JOIN pg_catalog.pg_depend d ON d.objid = r.oid
                           AND d.classid = 'pg_catalog.pg_rewrite'::regclass
                           AND d.refclassid = 'pg_catalog.pg_class'::regclass
                       WHERE r.ev_class = v.oid AND d.refobjid = to_regclass('ols_entities')
                   ))
                AS active_revision
                """);
        var revisionCheck = DSL.selectOne().from(DSL.table(activeRevision));
        if (!dsl.fetchExists(revisionCheck)) {
            return null;
        }

        try {
            // The left join distinguishes a valid empty facet from a missing revision. Recheck
            // the dependency in the same statement as the counts in case the active table changed.
            var records = dsl.resultQuery("""
                    SELECT counts.iri, counts.member_count FROM {0}
                    LEFT JOIN LATERAL (
                        SELECT m.iri, sum(m.member_count)::bigint AS member_count
                        FROM ols_tree_ancestor_counts m WHERE {1}
                        GROUP BY m.iri
                    ) counts ON true
                    ORDER BY counts.member_count DESC, counts.iri
                    """, activeRevision, members).fetch();
            return records.isEmpty() ? null : records;
        } catch (DataAccessException e) {
            // A concurrent dataload can drop the view after the initial availability check.
            if (Set.of("42P01", "42501", "55000").contains(e.sqlState()) && !dsl.fetchExists(revisionCheck)) {
                return null;
            }
            throw e;
        }
    }

    /**
     * Raw paginated search returning _json strings, total count, and facet maps.
     * Used by V1 controllers that build their own response format.
     */
    public RawSearchResult searchRaw(OlsSearchQuery query, int start, int rows) {
        return searchRaw(query, start, rows, false);
    }

    /**
     * Raw paginated search, optionally collapsing results so that only one entity per distinct IRI
     * is returned.
     *
     * <p>The same term is usually present in many ontologies (a defining ontology plus every
     * ontology that imports it), all sharing one IRI. Collapsing keeps the best-ranked entity of
     * each IRI group — which, because {@link OlsSearchQuery#buildOrderBy} boosts defining
     * ontologies, is normally the entity from the ontology that defines the term. {@code numFound}
     * becomes the number of distinct IRIs rather than the number of entities. This backs the v1
     * {@code groupField} search parameter (GitHub issue #1333).
     *
     * <p>Facet counts stay entity-level even when collapsing, so the ontology facet still answers
     * "which ontologies contain this term" for a grouped result.
     */
    public RawSearchResult searchRaw(OlsSearchQuery query, int start, int rows, boolean collapseByIri) {
        validatePagination(start, rows);
        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            Condition where = query.buildCondition(getAvailableFilterColumns());
            if (rows > 0 && query.usesDefaultPrefixSearch() && !query.hasTreeReachability()
                    && !query.facetFields.isEmpty()) {
                return searchRawPrefix(dsl, query, where, start, rows, collapseByIri);
            }
            List<SortField<?>> orderBy = query.buildOrderBy();

            long count;
            org.jooq.Result<? extends Record> records;

            if (collapseByIri) {
                records = fetchCollapsedByIri(dsl, query, where, orderBy, start, rows);
                // The number of IRI groups is carried out of the page query itself; it is only
                // unavailable when the page came back empty, which is the one case cheap enough
                // to count separately.
                count = records.isEmpty()
                        ? countDistinctIris(dsl, where)
                        : records.get(0).get(GROUP_TOTAL, Long.class);
            } else {
                count = Optional.ofNullable(dsl.selectCount()
                                .from(OLS_ENTITIES)
                                .where(where)
                                .fetchOne(0, Long.class))
                        .orElse(0L);

                records = dsl.select(ENTITY_JSON)
                        .from(OLS_ENTITIES)
                        .where(where)
                        .orderBy(orderBy)
                        .offset(start)
                        .limit(rows)
                        .fetch();
            }

            List<String> jsonStrings = readJsonStrings(records);

            return new RawSearchResult(jsonStrings, count, executeFacets(dsl, query));
        } catch (SQLException e) {
            throw new RuntimeException("Raw search query failed", e);
        }
    }

    /**
     * Materialize the narrow, fully filtered hit set for the page, total and facets that use it.
     * Facets omitting a filter still query their own scope, so the planner can use the original
     * filter indexes and never has to materialize a wider set just to answer the main search.
     */
    private RawSearchResult searchRawPrefix(DSLContext dsl, OlsSearchQuery query, Condition where,
            int start, int rows, boolean collapseByIri) throws SQLException {
        Field<Double> score = field("search_score", Double.class);
        Field<Boolean> defining = field("is_defining_ontology", Boolean.class);
        Set<Field<?>> matchFields = new LinkedHashSet<>(List.of(ENTITY_ID, query.buildRankExpression(null).as(score)));
        if (collapseByIri) {
            matchFields.add(ENTITY_IRI);
            matchFields.add(defining);
        }

        var matchingName = DSL.name("search_matches");
        Table<?> matchingRows = DSL.table(matchingName);
        Map<String, Field<?>> sharedFacets = new LinkedHashMap<>();
        for (String facet : query.facetFields) {
            if (!OlsSearchQuery.isKnownColumn(facet)
                    || OlsSearchQuery.resolveColumnType(facet) == OlsSearchQuery.ColumnType.TEXT_ARRAY
                    || query.facetOmitsFilter(facet)) {
                continue;
            }
            Field<?> column = buildFacetField(null, facet);
            matchFields.add(column);
            sharedFacets.put(facet, column);
        }

        var with = dsl.with(matchingName.asMaterialized(dsl.select(matchFields).from(OLS_ENTITIES).where(where)));
        Table<?> hits = matchingRows;
        if (collapseByIri) {
            var heads = DSL.name("search_group_heads").asMaterialized(
                    dsl.select(ENTITY_ID, score).distinctOn(ENTITY_IRI).from(matchingRows)
                            .orderBy(ENTITY_IRI.asc(), defining.desc(), score.desc(), ENTITY_ID.asc()));
            with = with.with(heads);
            hits = DSL.table(heads.getQualifiedName());
        }

        var page = dsl.select(ENTITY_ID, score).from(hits).orderBy(score.desc(), ENTITY_ID.asc())
                .offset(start).limit(rows).asTable("p");
        Field<String> pageId = field("p", "id", String.class);
        Field<Double> pageScore = field("p", score.getName(), Double.class);

        Field<String> facetName = field("facet_name", String.class);
        Field<String> facetKey = field("facet_key", String.class);
        Field<Long> count = field("result_count", Long.class);
        Field<String> documentId = field("document_id", String.class);
        Field<Double> documentScore = field("document_score", Double.class);
        Field<String> noText = DSL.castNull(String.class);
        Field<byte[]> noDocument = DSL.castNull(byte[].class);
        Field<Double> noScore = DSL.castNull(Double.class);

        // Return one total row even if the page is empty. Keep documents in separate binary rows
        // and use the facet name to identify the bucket rows.
        var result = with.select(noText.as(facetName), noText.as(facetKey), DSL.count().cast(Long.class).as(count),
                        noDocument.as(ENTITY_JSON), noText.as(documentId), noScore.as(documentScore))
                .from(hits)
                .unionAll(dsl.select(noText, noText, DSL.castNull(Long.class), field("e", "_json", byte[].class),
                                pageId, pageScore)
                        .from(page).join(OLS_ENTITIES.as("e")).on(field("e", "id", String.class).eq(pageId)));
        Map<String, Map<String, Long>> facets = new LinkedHashMap<>();
        for (String facet : query.facetFields) {
            facets.put(facet, new LinkedHashMap<>());
        }
        for (var facet : sharedFacets.entrySet()) {
            Field<?> column = facet.getValue();
            result = result.unionAll(dsl.select(DSL.inline(facet.getKey()), buildFacetKeyField(null, facet.getKey()),
                            DSL.count().cast(Long.class), noDocument, noText, noScore)
                    .from(matchingRows).where(column.isNotNull()).groupBy(column));
        }

        List<String> jsonStrings = new ArrayList<>();
        long total = 0;
        for (var record : result.orderBy(facetName.asc(), documentScore.desc(), documentId.asc(), count.desc()).fetch()) {
            String facet = record.get(facetName);
            if (facet != null) {
                facets.get(facet).put(record.get(facetKey), record.get(count));
            } else if (record.get(documentId) != null) {
                jsonStrings.add(PostgresClient.decompressJson(record.get(ENTITY_JSON)));
            } else {
                total = record.get(count);
            }
        }
        for (String facet : query.facetFields) {
            if (!sharedFacets.containsKey(facet)) {
                facets.put(facet, executeFacetQuery(dsl, facet, query));
            }
        }
        return new RawSearchResult(jsonStrings, total, facets);
    }

    /**
     * Fetch one row per distinct IRI: rank the matches within each IRI group using the query's own
     * ordering, keep the first of each group, page over those group heads, and only then join the
     * compressed {@code _json} payload back on.
     *
     * <p>Ordering and paging happen on id/iri/score alone so that the {@code LIMIT} is applied
     * before the payload lookup — otherwise PostgreSQL joins {@code _json} for every group head in
     * the result set (hundreds of thousands of primary key lookups for a broad query) just to
     * return ten rows.
     *
     * <p>Entities from a defining ontology win their group: the query ordering already boosts them
     * when there is search text to rank, and the explicit tiebreak keeps that true for filter-only
     * queries, which are ordered by id alone.
     */
    private org.jooq.Result<? extends Record> fetchCollapsedByIri(DSLContext dsl, OlsSearchQuery query,
                                                                 Condition where,
                                                                 List<SortField<?>> orderBy,
                                                                 int start, int rows) {
        List<SortField<?>> groupHeadOrder = new ArrayList<>();
        groupHeadOrder.add(field("is_defining_ontology", Boolean.class).desc());
        groupHeadOrder.addAll(orderBy);

        Field<Double> rank = query.buildRankExpression(null);
        Field<Integer> rn = DSL.rowNumber()
                .over(DSL.partitionBy(ENTITY_IRI).orderBy(groupHeadOrder))
                .as("rn");

        List<Field<?>> rankedFields = new ArrayList<>();
        rankedFields.add(ENTITY_ID.as(GROUP_HEAD_ID));
        if (rank != null) {
            rankedFields.add(rank.as(GROUP_SCORE));
        }
        rankedFields.add(rn);

        Table<?> ranked = dsl.select(rankedFields)
                .from(OLS_ENTITIES)
                .where(where)
                .asTable("ranked");

        List<Field<?>> headFields = new ArrayList<>();
        headFields.add(field("ranked", GROUP_HEAD_ID, String.class));
        if (rank != null) {
            headFields.add(field("ranked", GROUP_SCORE, Double.class));
        }
        // Counted over the group heads before the LIMIT applies, so the page query also yields the
        // total number of IRI groups without a second pass over the matches.
        headFields.add(DSL.count().over().cast(Long.class).as(GROUP_TOTAL));

        Table<?> groupHeads = dsl.select(headFields)
                .from(ranked)
                .where(field("ranked", "rn", Integer.class).eq(1))
                .orderBy(collapsedOrderBy("ranked", rank != null))
                .offset(start)
                .limit(rows)
                .asTable("group_heads");

        return dsl.select(ENTITY_JSON, field("group_heads", GROUP_TOTAL, Long.class))
                .from(OLS_ENTITIES)
                .join(groupHeads)
                .on(field("group_heads", GROUP_HEAD_ID, String.class).eq(ENTITY_ID))
                .orderBy(collapsedOrderBy("group_heads", rank != null))
                .fetch();
    }

    private long countDistinctIris(DSLContext dsl, Condition where) {
        return Optional.ofNullable(dsl.select(DSL.countDistinct(ENTITY_IRI))
                        .from(OLS_ENTITIES)
                        .where(where)
                        .fetchOne(0, Long.class))
                .orElse(0L);
    }

    /**
     * Ordering over already-collapsed group heads: by the score column carried out of the ranking
     * subquery, falling back to id for filter-only queries that have no score.
     */
    private static List<SortField<?>> collapsedOrderBy(String qualifier, boolean hasScore) {
        Field<String> id = field(qualifier, GROUP_HEAD_ID, String.class);
        if (!hasScore) {
            return List.of(id.asc());
        }
        return List.of(field(qualifier, GROUP_SCORE, Double.class).desc(), id.asc());
    }

    /**
     * Suggest with optional ontology filtering. Results are cached per-pod (see {@link #suggestCache}):
     * autocomplete traffic is progressive-typing-shaped, so short/common prefixes like "can" are
     * requested by every user who goes on to type "cancer". That cache only helps repeat requests
     * though -- see {@link #suggestLabelsUncached} for what makes the cold path itself fast.
     */
    public List<String> suggestLabels(String prefix, List<String> ontologyIds, int start, int rows) {
        validatePagination(start, rows);
        if (prefix == null || prefix.isBlank()) {
            return List.of();
        }

        SuggestCacheKey key = new SuggestCacheKey(
                prefix.toLowerCase(Locale.ROOT), normalizeOntologyIds(ontologyIds), start, rows);
        try {
            return suggestCache.get(key, () -> suggestLabelsUncached(prefix, ontologyIds, start, rows));
        } catch (ExecutionException e) {
            throw new RuntimeException("suggestLabels query failed", e.getCause());
        }
    }

    private static void validatePagination(int start, int rows) {
        if (start < 0) {
            throw new IllegalArgumentException("start must be non-negative");
        }
        if (rows < 0) {
            throw new IllegalArgumentException("rows must be non-negative");
        }
    }

    private static List<String> normalizeOntologyIds(List<String> ontologyIds) {
        if (ontologyIds == null || ontologyIds.isEmpty()) {
            return List.of();
        }
        return ontologyIds.stream().sorted().distinct().toList();
    }

    /**
     * Live, exact, no-precompute suggest query -- deliberately not a cache or a precomputed list of
     * "popular" prefixes: which prefixes are actually popular isn't knowable in advance without real
     * traffic data, and a wrong guess just means the guess doesn't help. Instead the live query
     * itself is fast for any input. PR #1347 benchmarked GiST, tuned siglen, and
     * gin_fuzzy_search_limit against the single exact-similarity trigram query this replaces, and
     * found none of them beat plain GIN without either changing match semantics or risking wrong
     * results (e.g. gin_fuzzy_search_limit's approximate candidate set silently dropping real
     * matches). This isn't another index-tuning attempt -- it changes what gets ranked, not how.
     *
     * <p>Two things make it fast without changing what matches:
     * <ol>
     *   <li><b>Cheap candidate generation instead of ranking the full trigram candidate set.</b>
     *       A prefix match ({@code lower(string) LIKE 'x%'}, backed by idx_autosuggest_prefix, a
     *       plain B-tree) returns rows already in sorted order -- ~0.1ms regardless of how common
     *       the prefix is, versus the trigram GIN index having to gather every row sharing any
     *       trigram with the query before it can sort and limit them (the actual cause of "can"
     *       taking 5+ seconds live: ~1M candidate rows, 99.8% discarded by the similarity()
     *       recheck). A substring match ({@code string ILIKE '%x%'}, GIN-accelerated) catches
     *       non-prefix matches like "cancer" inside "liver cancer" -- the exact case PR #1347
     *       restored, still covered here.</li>
     *   <li><b>Ranking only that candidate pool, not the whole table.</b> The substring branch is
     *       restricted to strings whose own trigram count can't exceed
     *       {@link uk.ac.ebi.spot.ols.repository.postgres.JooqSupport#maxTrigramCandidateLength}:
     *       since similarity = |A∩B|/|A∪B| >= threshold requires |B| <= |A|/threshold (|A∩B| <= |A|
     *       always), any longer candidate is mathematically unable to pass the threshold regardless
     *       of content -- excluding it can never drop a true match, only shrink what similarity()
     *       has to rank.</li>
     * </ol>
     *
     * <p>Verified against the fallback cluster (16.5M-row ols_autosuggest, 2026-08-21) on 37
     * realistic queries: 28/37 byte-identical to the unfiltered exact query (every pure single-word
     * case), 8.5x-118x faster (29.2x average). The 9 differing cases trace to pg_trgm's own
     * matching behavior, not a bug introduced here: it tokenizes multi-word input per word (so
     * "liver cancer" and "Cancer, liver" produce identical trigram sets -- exact-similarity ranking
     * is inherently word-order-independent in a way prefix/substring candidate generation can't
     * replicate), and it tolerates single-character insertions/deletions ("bacteria" matching
     * "Bacteriuria") the same way. Both are narrow, understood gaps, not addressed here.
     */
    private List<String> suggestLabelsUncached(String prefix, List<String> ontologyIds, int start, int rows) {
        String escapedPrefix = escapeLikeWildcards(prefix);

        Condition prefixMatch = DSL.condition(
                "lower({0}) LIKE {1} ESCAPE '\\'",
                STRING_VALUE, DSL.val(escapedPrefix.toLowerCase(Locale.ROOT) + "%"));
        Condition substringMatch = DSL.condition(
                "{0} ILIKE {1} ESCAPE '\\'",
                STRING_VALUE, DSL.val("%" + escapedPrefix + "%"))
                .and(DSL.condition("length({0}) <= {1}", STRING_VALUE, maxTrigramCandidateLength(prefix)));

        if (ontologyIds != null && !ontologyIds.isEmpty()) {
            Condition ontologyMatch = ONTOLOGY_ID.in(ontologyIds);
            prefixMatch = prefixMatch.and(ontologyMatch);
            substringMatch = substringMatch.and(ontologyMatch);
        }

        var candidates = DSL.name("candidates").as(
                DSL.select(STRING_VALUE).from(OLS_AUTOSUGGEST).where(prefixMatch)
                        .union(DSL.select(STRING_VALUE).from(OLS_AUTOSUGGEST).where(substringMatch)));

        Field<Double> sim = similarity(STRING_VALUE, prefix).as("sim");

        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            var records = dsl.with(candidates)
                    .selectDistinct(STRING_VALUE, sim)
                    .from(candidates)
                    .where(similarityAtLeastThreshold(STRING_VALUE, prefix))
                    .orderBy(sim.desc(), STRING_VALUE.asc())
                    .offset(start)
                    .limit(rows)
                    .fetch();

            List<String> labels = new ArrayList<>();
            for (Record record : records) {
                labels.add(record.get(STRING_VALUE));
            }
            return labels;
        } catch (SQLException e) {
            throw new RuntimeException("suggestLabels query failed", e);
        }
    }

    /**
     * Escapes LIKE/ILIKE wildcard characters ({@code %}, {@code _}) and the escape character itself
     * in user-supplied query text, so a query that happens to contain them (e.g. "50%") is matched
     * literally instead of as a pattern. similarity()/show_trgm() elsewhere in
     * {@link #suggestLabelsUncached} use the raw, unescaped prefix -- those aren't LIKE patterns and
     * don't need this.
     */
    private static String escapeLikeWildcards(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private record SuggestCacheKey(String prefix, List<String> ontologyIds, int start, int rows) {
    }

    /**
     * Get the most recent data load date from the database.
     * Reads the "loaded" field from each ontology's JSON to find when data was last released,
     * rather than using the current timestamp (which would reflect deployment time, not data time).
     */
    public String getLastModified() {
        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            Field<String> typeField = field("type", String.class);
            var records = dsl.select(ENTITY_JSON)
                    .from(OLS_ENTITIES)
                    .where(typeField.eq("Ontology"))
                    .fetch();

            String maxLoaded = null;
            for (Record record : records) {
                try {
                    String json = PostgresClient.decompressJson(record.get(ENTITY_JSON));
                    JsonElement loadedEl = JsonParser.parseString(json).getAsJsonObject().get("loaded");
                    if (loadedEl != null && !loadedEl.isJsonNull()) {
                        String loaded = extractLoadedValue(loadedEl);
                        if (loaded != null && (maxLoaded == null || loaded.compareTo(maxLoaded) > 0)) {
                            maxLoaded = loaded;
                        }
                    }
                } catch (Exception e) {
                    logger.warn("Failed to extract loaded date from ontology JSON: {}", e.getMessage());
                }
            }
            return maxLoaded;
        } catch (SQLException e) {
            throw new RuntimeException("getLastModified failed", e);
        }
    }

    private static String extractLoadedValue(JsonElement el) {
        if (el.isJsonObject()) {
            JsonElement value = el.getAsJsonObject().get("value");
            return value != null && !value.isJsonNull() ? value.getAsString() : null;
        } else if (el.isJsonArray()) {
            if (!el.getAsJsonArray().isEmpty()) {
                return extractLoadedValue(el.getAsJsonArray().get(0));
            }
        } else if (el.isJsonPrimitive()) {
            return el.getAsString();
        }
        return null;
    }

    /**
     * Get all distinct curated_from_sources values.
     */
    public List<String> getDistinctCuratedSources() {
        try (Connection conn = postgresClient.getConnection()) {
            DSLContext dsl = postgresClient.dsl(conn);
            Table<?> sources = unnest(CURATED_FROM_SOURCES, "curated_sources", "v");
            Field<String> sourceField = field("curated_sources", "v", String.class);
            var records = dsl.selectDistinct(sourceField)
                    .from(OLS_ENTITIES)
                    .crossJoin(sources)
                    .orderBy(sourceField.asc())
                    .fetch();

            List<String> values = new ArrayList<>();
            for (Record record : records) {
                values.add(record.get(sourceField));
            }
            return values;
        } catch (SQLException e) {
            throw new RuntimeException("getDistinctCuratedSources failed", e);
        }
    }

    /**
     * Raw search result container for V1 controllers.
     */
    public static class RawSearchResult {
        public final List<String> jsonStrings;
        public final long numFound;
        public final Map<String, Map<String, Long>> facets;

        public RawSearchResult(List<String> jsonStrings, long numFound, Map<String, Map<String, Long>> facets) {
            this.jsonStrings = jsonStrings;
            this.numFound = numFound;
            this.facets = facets;
        }
    }

    private Field<?> buildFacetField(String qualifier, String fieldName) {
        String column = OlsSearchQuery.resolveColumn(fieldName);
        return switch (OlsSearchQuery.resolveColumnType(fieldName)) {
            case BOOLEAN -> field(qualifier, column, Boolean.class);
            case TEXT_ARRAY -> field(qualifier, column, String[].class);
            case TEXT -> field(qualifier, column, String.class);
        };
    }

    private Field<String> buildFacetKeyField(String qualifier, String fieldName) {
        return switch (OlsSearchQuery.resolveColumnType(fieldName)) {
            case TEXT -> field(qualifier, OlsSearchQuery.resolveColumn(fieldName), String.class);
            case BOOLEAN, TEXT_ARRAY -> castAsText(buildFacetField(qualifier, fieldName)).as("facet_key");
        };
    }

    private List<JsonElement> readJsonResults(org.jooq.Result<? extends Record> records) throws SQLException {
        return readJsonResults(records, ENTITY_JSON);
    }

    private List<JsonElement> readJsonResults(org.jooq.Result<? extends Record> records, Field<byte[]> jsonField) throws SQLException {
        List<JsonElement> results = new ArrayList<>(records.size());
        for (Record record : records) {
            byte[] json = record.get(jsonField);
            if (json != null) {
                results.add(JsonParser.parseString(PostgresClient.decompressJson(json)));
            }
        }
        return results;
    }

    private List<String> readJsonStrings(org.jooq.Result<? extends Record> records) throws SQLException {
        List<String> results = new ArrayList<>(records.size());
        for (Record record : records) {
            results.add(PostgresClient.decompressJson(record.get(ENTITY_JSON)));
        }
        return results;
    }
}
