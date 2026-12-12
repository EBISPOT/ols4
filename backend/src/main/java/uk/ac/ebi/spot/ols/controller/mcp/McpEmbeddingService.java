package uk.ac.ebi.spot.ols.controller.mcp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import com.google.gson.Gson;

import uk.ac.ebi.spot.ols.config.EmbeddingDefaults;
import uk.ac.ebi.spot.ols.model.mcp.McpPage;
import uk.ac.ebi.spot.ols.model.mcp.McpSearchResult;
import uk.ac.ebi.spot.ols.repository.postgres.OlsPostgresClient;
import uk.ac.ebi.spot.ols.repository.transforms.JsonTransformOptions;
import uk.ac.ebi.spot.ols.service.EmbeddingServiceClient;

@Service
public class McpEmbeddingService {

    @Autowired
    EmbeddingServiceClient embeddingServiceClient;
    
    @Autowired
    OlsPostgresClient postgresClient;

    @Value(EmbeddingDefaults.DEFAULT_MODEL_PROPERTY)
    String defaultEmbeddingModel = EmbeddingDefaults.DEFAULT_MODEL;

    Gson gson = new Gson();

    @Tool(description = "List available embedding models for LLM-based semantic search. The search tools use this server's default model when no model is given; call this to discover which other models can be used with searchWithEmbeddingModel and searchClassesWithEmbeddingModel. Returns models with their names, whether they support live embedding (can_embed) and which one is the default (is_default; none if this server has no default).")
    List<Map<String, Object>> listEmbeddingModels() {
        // Get models from embedding service (for determining which can do live embedding)
        List<String> embeddingServiceModels = embeddingServiceClient.getAvailableModels();
        Set<String> canEmbedModels = new HashSet<>(embeddingServiceModels);
        
        // Get models from Postgres (only these are usable for similarity search)
        List<String> embeddingModels = postgresClient.getEmbeddingModels();
        
        // The model used when a request names none: the deployment's default, if this OLS has it
        String defaultModel = EmbeddingDefaults.defaultAmong(defaultEmbeddingModel, embeddingModels);

        // Build response - only include models that exist in Postgres
        List<Map<String, Object>> result = new ArrayList<>();
        for (String model : embeddingModels) {
            Map<String, Object> modelInfo = new HashMap<>();
            modelInfo.put("model", model);
            modelInfo.put("can_embed", canEmbedModels.contains(model));
            modelInfo.put("is_default", model.equals(defaultModel));
            result.add(modelInfo);
        }
        
        // Sort by model name for consistent output
        result.sort((a, b) -> ((String)a.get("model")).compareTo((String)b.get("model")));
        
        return result;
    }

    @Tool(description = "Search OLS entities using semantic/embedding-based similarity. Uses vector embeddings to find semantically similar entities, which can find related concepts even when exact terms don't match. Uses this server's default embedding model unless another is given. To use another, call listEmbeddingModels first - only models with can_embed=true can be used for text search.")
    McpPage<McpSearchResult> searchWithEmbeddingModel(
        @ToolParam(description = "The natural language query to search for semantically similar entities") String query,
        @ToolParam(required=false, description = "The embedding model to use. Defaults to this server's default embedding model: the one listEmbeddingModels marks is_default. Any other model must have can_embed=true from listEmbeddingModels.") String model,
        @ToolParam(required=false, description = "Optional ontology ID to filter results") String ontologyId,
        @ToolParam(required=false, description = "If true (default), include curated text-to-term mapping embeddings in the search. If false, only search label embeddings.") Boolean includeCurations,
        @ToolParam(required=false) Integer pageNum,
        @ToolParam(required=false) Integer pageSize
    ) throws IOException {
        var pageable = PageRequest.of(
            pageNum != null ? pageNum : 0,
            pageSize != null ? pageSize : 20
        );

        JsonTransformOptions outputOpts = new JsonTransformOptions();
        outputOpts.resolveReferences = true;
        outputOpts.manchesterSyntax = true;

        final String effectiveModel = EmbeddingDefaults.resolve(model, defaultEmbeddingModel, () -> postgresClient.getEmbeddingModels());

        // Embed the query text using the embedding service
        float[] vectorArray = embeddingServiceClient.embedText(effectiveModel, query);
        
        // Convert float[] to List<Double> for Postgres
        List<Double> vectorList = new ArrayList<>(vectorArray.length);
        for (float f : vectorArray) {
            vectorList.add((double) f);
        }

        // Search all entity types using Postgres vector search
        org.springframework.data.domain.Page<com.google.gson.JsonElement> results;
        boolean curations = includeCurations == null || includeCurations;
        if (ontologyId != null && !ontologyId.isEmpty()) {
            results = postgresClient.searchByVectorInOntology("OntologyEntity", vectorList, pageable, effectiveModel, ontologyId, true, curations);
        } else {
            results = postgresClient.searchByVector("OntologyEntity", vectorList, pageable, effectiveModel, curations);
        }

        // Transform and return results
        var transformedResults = results.map(e -> 
            uk.ac.ebi.spot.ols.repository.transforms.JsonTransformer.transformJson(e, "en", outputOpts));

        return new McpPage<>(
            transformedResults.getContent().stream().map(McpSearchResult::fromJson).toList(),
            transformedResults.getNumber(),
            transformedResults.getSize(),
            transformedResults.getTotalElements(),
            transformedResults.getTotalPages()
        );
    }

}
