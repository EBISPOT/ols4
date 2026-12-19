
package uk.ac.ebi.spot.ols.repository;

import com.google.gson.JsonElement;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.rest.webmvc.ResourceNotFoundException;
import org.springframework.stereotype.Component;

import uk.ac.ebi.spot.ols.config.EmbeddingDefaults;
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

import static com.google.common.base.Strings.isNullOrEmpty;
import static uk.ac.ebi.ols.shared.DefinedFields.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class ClassRepository {

    @Autowired
    OlsSearchClient searchClient;

    @Autowired
    OlsPostgresClient postgresClient;

    @Value(EmbeddingDefaults.DEFAULT_MODEL_PROPERTY)
    String defaultEmbeddingModel = EmbeddingDefaults.DEFAULT_MODEL;

    public OlsFacetedResultsPage<JsonElement> find(
            Pageable pageable, String lang, String search, String searchFields, String boostFields, boolean exactMatch, Map<String,Collection<String>> properties,
            JsonTransformOptions outputOpts

            ) throws IOException {

        Validation.validateLang(lang);

        if(search != null && searchFields == null) {
            searchFields = LABEL.getText()+"^100 definition";
        }

        OlsSearchQuery query = new OlsSearchQuery();
        query.setSearchText(search);
        query.setExactMatch(exactMatch);
        query.addFilter("type", List.of("class"), SearchType.WHOLE_FIELD);
        SearchFieldsParser.addSearchFieldsToQuery(query, searchFields);
        SearchFieldsParser.addBoostFieldsToQuery(query, boostFields);
        DynamicFilterParser.addDynamicFiltersToQuery(query, properties);

        return searchClient.searchPaginated(query, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    public OlsFacetedResultsPage<JsonElement> findByOntologyId(
            String ontologyId, Pageable pageable, String lang, String search, String searchFields, String boostFields, boolean exactMatch, Map<String, Collection<String>> properties, JsonTransformOptions outputOpts) throws IOException {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        if(search != null && searchFields == null) {
            searchFields = LABEL.getText()+"^100 definition";
        }

        OlsSearchQuery query = new OlsSearchQuery();

        query.setSearchText(search);
        query.setExactMatch(exactMatch);
        query.addFilter("type", List.of("class"), SearchType.WHOLE_FIELD);
        query.addFilter("ontologyId", List.of(ontologyId), SearchType.CASE_INSENSITIVE_TOKENS);
        SearchFieldsParser.addSearchFieldsToQuery(query, searchFields);
        SearchFieldsParser.addBoostFieldsToQuery(query, boostFields);
        DynamicFilterParser.addDynamicFiltersToQuery(query, properties);

        return searchClient.searchPaginated(query, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    public JsonElement getByOntologyIdAndIri(String ontologyId, String iri, String lang, JsonTransformOptions outputOpts) throws ResourceNotFoundException {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        OlsSearchQuery query = new OlsSearchQuery();

        query.addFilter("type", List.of("class"), SearchType.WHOLE_FIELD);
        query.addFilter("ontologyId", List.of(ontologyId), SearchType.CASE_INSENSITIVE_TOKENS);
        query.addFilter("iri", List.of(iri), SearchType.WHOLE_FIELD);

        JsonElement result = searchClient.getFirst(query);
        if (result == null) {
            return null;
        }

        return JsonTransformer.transformJson(
                result,
                lang,
                outputOpts);
    }

    public Page<JsonElement> getChildrenByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, boolean includeImported, String search, Collection<String> subsetTree, String lang, JsonTransformOptions outputOpts) {
        return getChildrenByOntologyId(ontologyId, pageable, iri, includeObsolete, includeImported, search, subsetTree, false, lang, outputOpts);
    }

    public Page<JsonElement> getChildrenByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, boolean includeImported, String search, Collection<String> subsetTree, boolean treeContext, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+class+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, includeImported);
        if (treeContext) nodeProps.put("treeContext", "true");

        Page<JsonElement> result = this.postgresClient.getDirectChildren(
                id, nodeProps, pageable, isNullOrEmpty(search) ? null : search, subsetTree);

        return  result
                    .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                    ;
    }

    public Page<JsonElement> getTreeChildrenByOntologyId(String ontologyId, Pageable pageable, String iri,
            boolean includeObsolete, boolean includeImported, String search, Collection<String> subsetTree,
            boolean treeContext, String lang, JsonTransformOptions outputOpts) {
        return getTreeChildrenByOntologyId(ontologyId, pageable, iri, includeObsolete, includeImported,
                search, subsetTree, treeContext, false, lang, outputOpts);
    }

    public Page<JsonElement> getTreeChildrenByOntologyId(String ontologyId, Pageable pageable, String iri,
            boolean includeObsolete, boolean includeImported, String search, Collection<String> subsetTree,
            boolean treeContext, boolean individualsOnly, String lang, JsonTransformOptions outputOpts) {
        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);
        Map<String, String> props = classNodeProperties(includeObsolete, includeImported);
        props.remove("type");
        if (treeContext) props.put("treeContext", "true");
        return postgresClient.getTreeChildren(ontologyId.toLowerCase(Locale.ROOT), iri, props, pageable, search, subsetTree, individualsOnly,
                        outputOpts.getMaxInlineChildren())
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts));
    }

    public Page<JsonElement> getAncestorsByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+class+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, true);

        return this.postgresClient.getAncestors(id, nodeProps, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    public Page<JsonElement> getDescendantsByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+class+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, true);

        return this.postgresClient.getDescendants(id, nodeProps, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }
    public Page<JsonElement> getHierarchicalDescendantsByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+class+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, true);

        return this.postgresClient.getHierarchicalDescendants(id, nodeProps, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    public Page<JsonElement> getHierarchicalChildrenByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, boolean includeImported, Collection<String> subsetTree, String lang, JsonTransformOptions outputOpts) {
        return getHierarchicalChildrenByOntologyId(ontologyId, pageable, iri, includeObsolete, includeImported, subsetTree, false, lang, outputOpts);
    }

    public Page<JsonElement> getHierarchicalChildrenByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, boolean includeImported, Collection<String> subsetTree, boolean treeContext, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+class+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, includeImported);
        if (treeContext) nodeProps.put("treeContext", "true");

        return this.postgresClient.getHierarchicalChildren(id, nodeProps, pageable, subsetTree)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    public Page<JsonElement> getHierarchicalAncestorsByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, boolean includeImported, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+class+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, includeImported);

        return this.postgresClient.getHierarchicalAncestors(id, nodeProps, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    public Page<JsonElement> getIndividualAncestorsByOntologyId(String ontologyId, Pageable pageable, String iri, boolean includeObsolete, boolean includeImported, String lang, JsonTransformOptions outputOpts) {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        String id = ontologyId.toLowerCase(Locale.ROOT) + "+individual+" + iri;

        Map<String, String> nodeProps = classNodeProperties(includeObsolete, includeImported);

        return this.postgresClient.getAncestors(id, nodeProps, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }


    public Page<JsonElement> getSimilar(Pageable pageable, String iri, String lang, JsonTransformOptions outputOpts, String modelName) {

        Validation.validateLang(lang);

        if (modelName == null || modelName.isEmpty()) {
            modelName = defaultEmbeddingModel;
        }

        return this.postgresClient.getSimilar("OntologyClass", iri, pageable, modelName)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    private static Map<String, String> classNodeProperties(boolean includeObsolete, boolean includeImported) {
        Map<String, String> nodeProps = new HashMap<>();
        nodeProps.put("type", "OntologyClass");
        if (!includeObsolete) {
            nodeProps.put("isObsolete", "false");
        }
        if (!includeImported) {
            nodeProps.put("isDefiningOntology", "true");
        }
        return nodeProps;
    }

    public double getSimilarity(String iri, String iri2, String modelName) {

        if (modelName == null || modelName.isEmpty()) {
            modelName = defaultEmbeddingModel;
        }

        return this.postgresClient.getSimilarity("OntologyClass", iri, iri2, modelName);
    }

    public List<Double> getEmbeddingVector(String iri, String modelName) {

        if (modelName == null || modelName.isEmpty()) {
            modelName = defaultEmbeddingModel;
        }

        return this.postgresClient.getEmbeddingVector("OntologyClass", iri, modelName);
    }

    /**
     * Search by vector globally (all ontologies, defining classes only) or filtered by ontology.
     * When ontologyId is provided, only returns classes defined in that ontology.
     */
    public Page<JsonElement> searchByVector(String modelName, float[] vector, Pageable pageable, String lang, String ontologyId, JsonTransformOptions outputOpts) {
        return searchByVector(modelName, vector, pageable, lang, ontologyId, outputOpts, true);
    }

    public Page<JsonElement> searchByVector(String modelName, float[] vector, Pageable pageable, String lang, String ontologyId, JsonTransformOptions outputOpts, boolean includeCurations) {
        return searchByVector(modelName, vector, pageable, lang, ontologyId, outputOpts, includeCurations, false);
    }

    public Page<JsonElement> searchByVector(String modelName, float[] vector, Pageable pageable, String lang, String ontologyId, JsonTransformOptions outputOpts, boolean includeCurations, boolean includeObsoleteEntities) {
        if (ontologyId != null && !ontologyId.isEmpty()) {
            // Delegate to ontology-specific search with isDefiningOntology=true
            return searchByVectorInOntology(ontologyId, modelName, vector, pageable, lang, true, outputOpts, includeCurations, includeObsoleteEntities);
        }
        
        Validation.validateLang(lang);

        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Vector cannot be null or empty");
        }
        
        if (modelName == null || modelName.isEmpty()) {
            modelName = defaultEmbeddingModel;
        }
        
        // Convert float[] to List<Double> for Postgres
        List<Double> vectorList = new java.util.ArrayList<>(vector.length);
        for (float f : vector) {
            vectorList.add((double) f);
        }
        
        return this.postgresClient.searchByVector("OntologyClass", vectorList, pageable, modelName, includeCurations, includeObsoleteEntities)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    /**
     * Search by vector within a specific ontology.
     * If isDefiningOntology is true, only returns classes defined in this ontology.
     * If isDefiningOntology is false, includes imported classes by matching IRI.
     */
    public Page<JsonElement> searchByVectorInOntology(String ontologyId, String modelName, float[] vector, Pageable pageable, String lang, boolean isDefiningOntology, JsonTransformOptions outputOpts) {
        return searchByVectorInOntology(ontologyId, modelName, vector, pageable, lang, isDefiningOntology, outputOpts, true);
    }

    public Page<JsonElement> searchByVectorInOntology(String ontologyId, String modelName, float[] vector, Pageable pageable, String lang, boolean isDefiningOntology, JsonTransformOptions outputOpts, boolean includeCurations) {
        return searchByVectorInOntology(ontologyId, modelName, vector, pageable, lang, isDefiningOntology, outputOpts, includeCurations, false);
    }

    public Page<JsonElement> searchByVectorInOntology(String ontologyId, String modelName, float[] vector, Pageable pageable, String lang, boolean isDefiningOntology, JsonTransformOptions outputOpts, boolean includeCurations, boolean includeObsoleteEntities) {
        Validation.validateLang(lang);
        Validation.validateOntologyId(ontologyId);

        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Vector cannot be null or empty");
        }
        
        if (modelName == null || modelName.isEmpty()) {
            modelName = defaultEmbeddingModel;
        }
        
        // Convert float[] to List<Double> for Postgres
        List<Double> vectorList = new java.util.ArrayList<>(vector.length);
        for (float f : vector) {
            vectorList.add((double) f);
        }
        
        return this.postgresClient.searchByVectorInOntology("OntologyClass", vectorList, pageable, modelName, ontologyId, isDefiningOntology, includeCurations, includeObsoleteEntities)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts))
                ;
    }

    /**
     * Get classes that have a relatedTo relationship pointing to the specified class (i.e., relatedFrom).
     * This is the inverse of relatedTo - it returns classes that reference the given class in their definitions.
     *
     * @param ontologyId The ontology ID
     * @param iri The IRI of the class to find related-from classes for
     * @param pageable Pagination parameters
     * @param lang Language for localization
     * @param outputOpts JSON transformation options
     * @return Paginated list of classes that reference this class
     * @throws IOException If there's an error querying
     */
    public OlsFacetedResultsPage<JsonElement> getRelatedFrom(
            String ontologyId, String iri, Pageable pageable, String lang, JsonTransformOptions outputOpts) throws IOException {

        Validation.validateOntologyId(ontologyId);
        Validation.validateLang(lang);

        // Query for classes that have this class in their relatedTo field
        OlsSearchQuery query = new OlsSearchQuery();
        query.addFilter("type", List.of("class"), SearchType.WHOLE_FIELD);
        query.addFilter("ontologyId", List.of(ontologyId), SearchType.CASE_INSENSITIVE_TOKENS);
        query.addFilter("relatedTo", List.of(iri), SearchType.WHOLE_FIELD);

        return searchClient.searchPaginated(query, pageable)
                .map(e -> JsonTransformer.transformJson(e, lang, outputOpts));
    }
}
