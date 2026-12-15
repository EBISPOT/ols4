package uk.ac.ebi.spot.ols.repository;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import uk.ac.ebi.spot.ols.repository.search.OlsFacetedResultsPage;
import uk.ac.ebi.spot.ols.repository.search.OlsSearchClient;
import uk.ac.ebi.spot.ols.repository.search.OlsSearchQuery;
import uk.ac.ebi.spot.ols.repository.transforms.JsonTransformOptions;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The plain listing of active ontologies (what /ols4/ontologies pages through) is loaded once and
 * served from memory; every other ontology query still goes to Postgres. That cached pages match
 * queried pages on real data is covered in {@link OntologyRepositoryIT}.
 */
class OntologyRepositoryCatalogueCacheTest {

    private static final Map<String, Collection<String>> ACTIVE_ONLY = Map.of("isObsolete", List.of("false"));

    private OlsSearchClient searchClient;
    private OntologyRepository repository;
    private List<JsonElement> catalogue;

    @BeforeEach
    void setUp() {
        searchClient = mock(OlsSearchClient.class);
        repository = new OntologyRepository();
        repository.searchClient = searchClient;
        catalogue = IntStream.range(0, 5).mapToObj(i -> ontology("onto-" + i)).toList();
        when(searchClient.searchPaginated(any(OlsSearchQuery.class), any(Pageable.class)))
                .thenAnswer(invocation -> page(catalogue, invocation.getArgument(1), catalogue.size()));
    }

    @Test
    void servesEveryPageOfTheCatalogueFromOneLoad() throws Exception {
        assertThat(ids(listing(PageRequest.of(0, 2)))).containsExactly("onto-0", "onto-1");
        assertThat(ids(listing(PageRequest.of(2, 2)))).containsExactly("onto-4");

        ArgumentCaptor<Pageable> loaded = ArgumentCaptor.forClass(Pageable.class);
        verify(searchClient, times(1)).searchPaginated(any(OlsSearchQuery.class), loaded.capture());
        assertThat(loaded.getValue().getPageSize()).isEqualTo(OntologyRepository.CATALOGUE_LOAD_LIMIT);
    }

    @Test
    void sendsEveryOtherQueryToPostgresEveryTime() throws Throwable {
        PageRequest page = PageRequest.of(0, 2);
        List<Executable> uncacheable = List.of(
                () -> repository.find(page, "en", "efo", null, null, false, ACTIVE_ONLY, new JsonTransformOptions()),
                () -> repository.find(page, "en", null, "label", null, false, ACTIVE_ONLY, new JsonTransformOptions()),
                () -> repository.find(page, "en", null, null, "label^2", false, ACTIVE_ONLY, new JsonTransformOptions()),
                () -> repository.find(page, "en", null, null, null, true, ACTIVE_ONLY, new JsonTransformOptions()),
                () -> repository.find(page, "en", null, null, null, false, Map.of(), new JsonTransformOptions()),
                () -> repository.find(page, "en", null, null, null, false, Map.of("domain", List.of("biology")), new JsonTransformOptions()),
                () -> repository.find(page, "en", null, null, null, false, null, new JsonTransformOptions()),
                () -> repository.find(PageRequest.of(0, 2, Sort.by("ontologyId")), "en", null, null, null, false, ACTIVE_ONLY, new JsonTransformOptions()));

        for (Executable query : uncacheable) {
            clearInvocations(searchClient);
            query.execute();
            query.execute();
            ArgumentCaptor<Pageable> requested = ArgumentCaptor.forClass(Pageable.class);
            verify(searchClient, times(2)).searchPaginated(any(OlsSearchQuery.class), requested.capture());
            assertThat(requested.getAllValues()).allMatch(p -> p.getPageSize() == 2);
        }
    }

    @Test
    void responsesCannotAlterTheCachedRows() throws Exception {
        // lang=all localises nothing, the case most likely to hand back a cached row itself.
        JsonObject served = repository.find(PageRequest.of(0, 2), "all", null, null, null, false, ACTIVE_ONLY,
                new JsonTransformOptions()).getContent().get(0).getAsJsonObject();
        served.addProperty("leaked", true);
        served.getAsJsonArray("type").add("leaked");

        JsonObject servedAgain = repository.find(PageRequest.of(0, 2), "all", null, null, null, false, ACTIVE_ONLY,
                new JsonTransformOptions()).getContent().get(0).getAsJsonObject();

        assertThat(servedAgain.has("leaked")).isFalse();
        assertThat(servedAgain.getAsJsonArray("type")).hasSize(1);
        verify(searchClient, times(1)).searchPaginated(any(OlsSearchQuery.class), any(Pageable.class));
    }

    @Test
    void anEmptyLoadIsServedButLoadedAgainNextTime() throws Exception {
        when(searchClient.searchPaginated(any(OlsSearchQuery.class), any(Pageable.class)))
                .thenAnswer(invocation -> page(List.of(), invocation.getArgument(1), 0))
                .thenAnswer(invocation -> page(List.of(), invocation.getArgument(1), 0))
                .thenAnswer(invocation -> page(catalogue, invocation.getArgument(1), catalogue.size()));

        assertThat(listing(PageRequest.of(0, 2)).getContent()).isEmpty();
        assertThat(ids(listing(PageRequest.of(0, 2)))).containsExactly("onto-0", "onto-1");
        assertThat(ids(listing(PageRequest.of(1, 2)))).containsExactly("onto-2", "onto-3");

        // Empty load + its direct page query, then one complete load that is kept.
        verify(searchClient, times(3)).searchPaginated(any(OlsSearchQuery.class), any(Pageable.class));
    }

    @Test
    void aCatalogueLargerThanTheLoadLimitIsNeverKeptAndPagesComeFromPostgres() throws Exception {
        long oversized = OntologyRepository.CATALOGUE_LOAD_LIMIT + 1L;
        when(searchClient.searchPaginated(any(OlsSearchQuery.class), any(Pageable.class)))
                .thenAnswer(invocation -> page(catalogue, invocation.getArgument(1), oversized));

        OlsFacetedResultsPage<JsonElement> first = listing(PageRequest.of(1, 2));
        listing(PageRequest.of(1, 2));

        assertThat(ids(first)).containsExactly("onto-2", "onto-3");
        assertThat(first.getTotalElements()).isEqualTo(oversized);
        ArgumentCaptor<Pageable> requested = ArgumentCaptor.forClass(Pageable.class);
        verify(searchClient, times(4)).searchPaginated(any(OlsSearchQuery.class), requested.capture());
        assertThat(requested.getAllValues()).extracting(Pageable::getPageSize).containsExactly(
                OntologyRepository.CATALOGUE_LOAD_LIMIT, 2, OntologyRepository.CATALOGUE_LOAD_LIMIT, 2);
    }

    private OlsFacetedResultsPage<JsonElement> listing(Pageable pageable) throws Exception {
        return repository.find(pageable, "en", null, null, null, false, ACTIVE_ONLY, new JsonTransformOptions());
    }

    private static OlsFacetedResultsPage<JsonElement> page(List<JsonElement> rows, Pageable pageable, long total) {
        int from = (int) Math.min(pageable.getOffset(), rows.size());
        int to = (int) Math.min((long) from + pageable.getPageSize(), rows.size());
        return new OlsFacetedResultsPage<>(rows.subList(from, to), new LinkedHashMap<>(), pageable, total);
    }

    private static JsonElement ontology(String ontologyId) {
        JsonObject ontology = new JsonObject();
        JsonArray type = new JsonArray();
        type.add("ontology");
        ontology.add("type", type);
        ontology.addProperty("ontologyId", ontologyId);
        return ontology;
    }

    private static List<String> ids(OlsFacetedResultsPage<JsonElement> page) {
        return page.getContent().stream()
                .map(element -> element.getAsJsonObject().get("ontologyId").getAsString())
                .toList();
    }
}
