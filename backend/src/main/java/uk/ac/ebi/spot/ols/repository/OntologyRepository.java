
package uk.ac.ebi.spot.ols.repository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.rest.webmvc.ResourceNotFoundException;
import org.springframework.stereotype.Component;

import com.google.gson.JsonElement;

import uk.ac.ebi.spot.ols.model.v2.V2Entity;
import uk.ac.ebi.spot.ols.repository.postgres.OlsPostgresClient;
import uk.ac.ebi.spot.ols.repository.search.SearchType;
import uk.ac.ebi.spot.ols.repository.transforms.JsonTransformOptions;
import uk.ac.ebi.spot.ols.repository.transforms.JsonTransformer;
import uk.ac.ebi.spot.ols.repository.search.OlsFacetedResultsPage;
import uk.ac.ebi.spot.ols.repository.search.OlsSearchQuery;
import uk.ac.ebi.spot.ols.repository.search.OlsSearchClient;
import uk.ac.ebi.spot.ols.repository.helpers.DynamicFilterParser;
import uk.ac.ebi.spot.ols.repository.helpers.SearchFieldsParser;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;

import java.io.IOException;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import static uk.ac.ebi.ols.shared.DefinedFields.*;

@Component
public class OntologyRepository {

    @Autowired
    OlsSearchClient searchClient;

    @Autowired
    OlsPostgresClient postgresClient;

    /** The filter the controller sends unless includeObsoleteEntities=true. */
    private static final Map<String, Collection<String>> ACTIVE_ONLY = Map.of(IS_OBSOLETE.getText(), List.of("false"));

    /** Most rows the catalogue load reads; prod has ~300 ontologies. */
    static final int CATALOGUE_LOAD_LIMIT = 10_000;

    // The untransformed list of active ontologies, kept for the life of the pod: ontologies only
    // change with a dataload, and every dataload is followed by a pod restart.
    private List<JsonElement> activeCatalogue;

    public OlsFacetedResultsPage<JsonElement> find(
            Pageable pageable, String lang, String search, String searchFields, String boostFields, boolean exactMatch, Map<String, Collection<String>> properties,
            JsonTransformOptions outputOpts) throws IOException {

        Validation.validateLang(lang);

        if (isCatalogueListing(pageable, search, searchFields, boostFields, exactMatch, properties)) {
            List<JsonElement> catalogue = activeCatalogue();
            if (catalogue != null) {
                return catalogueSlice(catalogue, pageable, lang, outputOpts);
            }
        }

        return queryPage(pageable, lang, search, searchFields, boostFields, exactMatch, properties, outputOpts);
    }

    /** One page straight from Postgres, bypassing the catalogue cache. */
    OlsFacetedResultsPage<JsonElement> queryPage(
            Pageable pageable, String lang, String search, String searchFields, String boostFields, boolean exactMatch, Map<String, Collection<String>> properties,
            JsonTransformOptions outputOpts) {

        return searchClient.searchPaginated(buildQuery(search, searchFields, boostFields, exactMatch, properties), pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    private static OlsSearchQuery buildQuery(
            String search, String searchFields, String boostFields, boolean exactMatch, Map<String, Collection<String>> properties) {

        if(search != null && searchFields == null) {
            searchFields = LABEL.getText() + "^100 ontologyId^100 " + DEFINITION.getText();
        }

        OlsSearchQuery query = new OlsSearchQuery();

        query.setSearchText(search);
        query.setExactMatch(exactMatch);
        query.addFilter("type", List.of("ontology"), SearchType.WHOLE_FIELD);
        SearchFieldsParser.addSearchFieldsToQuery(query, searchFields);
        SearchFieldsParser.addBoostFieldsToQuery(query, boostFields);
        DynamicFilterParser.addDynamicFiltersToQuery(query, properties);
        return query;
    }

    /** A plain listing of active ontologies, ordered by id; anything else could change the rows or their order. */
    private static boolean isCatalogueListing(
            Pageable pageable, String search, String searchFields, String boostFields, boolean exactMatch,
            Map<String, Collection<String>> properties) {
        return pageable.isPaged() && pageable.getSort().isUnsorted()
                && search == null && searchFields == null && boostFields == null && !exactMatch
                && ACTIVE_ONLY.equals(properties);
    }

    /** Loads on first use, one request at a time; null, and loaded again next time, if the load is empty or cut short. */
    private synchronized List<JsonElement> activeCatalogue() {
        if (activeCatalogue == null) {
            OlsFacetedResultsPage<JsonElement> loaded = searchClient.searchPaginated(
                    buildQuery(null, null, null, false, ACTIVE_ONLY), PageRequest.of(0, CATALOGUE_LOAD_LIMIT));
            if (!loaded.isEmpty() && loaded.getNumberOfElements() == loaded.getTotalElements()) {
                activeCatalogue = loaded.getContent();
            }
        }
        return activeCatalogue;
    }

    private static OlsFacetedResultsPage<JsonElement> catalogueSlice(
            List<JsonElement> catalogue, Pageable pageable, String lang, JsonTransformOptions outputOpts) {
        // No copy needed: JsonTransformer builds new objects and arrays and never changes its input.
        List<JsonElement> content = catalogue.stream()
                .skip(pageable.getOffset())
                .limit(pageable.getPageSize())
                .map(row -> JsonTransformer.transformJson(row, lang, outputOpts))
                .toList();
        return new OlsFacetedResultsPage<>(content, new LinkedHashMap<>(), pageable, catalogue.size());
    }

    public Map<String, List<V2Entity>> getGroupedByField(
            String fieldName, String lang, JsonTransformOptions outputOpts) throws IOException {

        Validation.validateLang(lang);

        OlsSearchQuery query = new OlsSearchQuery();
        query.addFilter("type", List.of("ontology"), SearchType.WHOLE_FIELD);
        query.addFacetField(fieldName);

        // Fetch all ontologies
        OlsFacetedResultsPage<JsonElement> page = searchClient.searchPaginated(
                query, org.springframework.data.domain.PageRequest.of(0, 1000));

        // Group ontologies by the field values
        Map<String, List<V2Entity>> grouped = new LinkedHashMap<>();

        // First, populate keys from facet counts to get proper ordering
        Map<String, Long> facetCounts = page.facetFieldToCounts.get(fieldName);
        if (facetCounts != null) {
            for (String key : facetCounts.keySet()) {
                grouped.put(key, new ArrayList<>());
            }
        }

        for (JsonElement element : page.getContent()) {
            JsonElement transformed = JsonTransformer.transformJson(element, lang, outputOpts);
            JsonObject obj = transformed.getAsJsonObject();

            if (obj.has(fieldName)) {
                JsonArray values;
                if (obj.get(fieldName).isJsonArray()) {
                    values = obj.getAsJsonArray(fieldName);
                } else {
                    values = new JsonArray();
                    values.add(obj.get(fieldName));
                }
                for (int i = 0; i < values.size(); i++) {
                    String value = values.get(i).getAsString();
                    grouped.computeIfAbsent(value, k -> new ArrayList<>()).add(new V2Entity(transformed));
                }
            }
        }

        return grouped;
    }

    public V2Entity getById(String ontologyId, String lang,
            JsonTransformOptions outputOpts) throws ResourceNotFoundException {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        OlsSearchQuery query = new OlsSearchQuery();

        query.addFilter("type", List.of("ontology"), SearchType.WHOLE_FIELD);
        query.addFilter("ontologyId", List.of(ontologyId), SearchType.CASE_INSENSITIVE_TOKENS);

        JsonElement result = searchClient.getFirst(query);
        if (result == null) {
            return null;
        }

        return new V2Entity(
            JsonTransformer.transformJson(
                result,
                lang,
                outputOpts));
    }


}



