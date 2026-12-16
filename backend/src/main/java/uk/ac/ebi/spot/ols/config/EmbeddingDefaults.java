package uk.ac.ebi.spot.ols.config;

import java.util.Collection;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Default embedding model used by the llm_* endpoints and the MCP embedding tools when the caller
 * does not specify one.
 *
 * It is a setting of the deployment: the {@code ols.embedding.default-model} property (env var
 * OLS_EMBEDDING_DEFAULT_MODEL), and {@link #DEFAULT_MODEL} where that is not set. The value must
 * match an {@code embeddings_<model>} column on {@code ols_entities}.
 *
 * Not every OLS has that model, or any embeddings at all. Semantic search takes the setting through
 * {@link #resolve}, for which a default this OLS has no embeddings for is no default: a search that
 * names no model is then refused, not run against a model that is not there.
 */
public class EmbeddingDefaults {

    public static final String DEFAULT_MODEL = "harrier-oss-v1-27b_pca512";

    // Spring placeholder, usable in annotation attributes such as @Value and @RequestParam(defaultValue)
    public static final String DEFAULT_MODEL_PROPERTY = "${ols.embedding.default-model:" + DEFAULT_MODEL + "}";

    /**
     * The deployment's default model if this OLS has embeddings for it, otherwise null: no default.
     *
     * @param configuredDefault the value of {@link #DEFAULT_MODEL_PROPERTY}; empty for no default
     * @param models            the models this OLS has embeddings for
     */
    public static String defaultAmong(String configuredDefault, Collection<String> models) {
        if (configuredDefault == null) {
            return null;
        }
        String model = configuredDefault.trim();
        return !model.isEmpty() && models.contains(model) ? model : null;
    }

    /**
     * The model a request uses: the one it names, otherwise the deployment's default.
     *
     * @param models the models this OLS has embeddings for; only asked for when the request names none
     * @throws IllegalArgumentException (HTTP 400) when the request names no model and there is no default
     */
    public static String resolve(String requested, String configuredDefault,
            Supplier<? extends Collection<String>> models) {
        if (requested != null && !requested.isBlank()) {
            return requested;
        }
        Collection<String> available = models.get();
        String model = defaultAmong(configuredDefault, available);
        if (model != null) {
            return model;
        }
        if (available.isEmpty()) {
            throw new IllegalArgumentException("No embedding model was given, and this OLS has no embeddings");
        }
        throw new IllegalArgumentException(
                "No embedding model was given, and this OLS has no default embedding model. It has embeddings for: "
                        + available.stream().sorted().collect(Collectors.joining(", ")));
    }
}
