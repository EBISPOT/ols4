package uk.ac.ebi.spot.ols.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Unit coverage for {@link EmbeddingDefaults}: which model a request that names none gets. The
 * default is a setting of the deployment, and it only counts if this OLS has embeddings for it, so
 * an OLS with no embeddings (or with other models only) has no default at all.
 */
class EmbeddingDefaultsTest {

    @Test
    void theBuiltInDefaultIsHarrier() {
        assertEquals("harrier-oss-v1-27b_pca512", EmbeddingDefaults.DEFAULT_MODEL);
        assertEquals("harrier-oss-v1-27b_pca512", settingWithEnvironment(Map.of()));
    }

    @Test
    void aDeploymentSetsItsOwnDefaultWithAnEnvironmentVariable() {
        assertEquals("deployment_model",
                settingWithEnvironment(Map.of("OLS_EMBEDDING_DEFAULT_MODEL", "deployment_model")));
    }

    @Test
    void aDeploymentCanSetNoDefaultAtAll() {
        assertEquals("", settingWithEnvironment(Map.of("OLS_EMBEDDING_DEFAULT_MODEL", "")),
                "set to nothing, the built-in default must not come back");
    }

    /** {@link EmbeddingDefaults#DEFAULT_MODEL_PROPERTY} as Spring resolves it for @Value and @RequestParam. */
    private static String settingWithEnvironment(Map<String, Object> environmentVariables) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new SystemEnvironmentPropertySource("systemEnvironment", environmentVariables));
        return new PropertySourcesPropertyResolver(sources).resolvePlaceholders(EmbeddingDefaults.DEFAULT_MODEL_PROPERTY);
    }

    @Test
    void theDefaultIsTheConfiguredModelWhenThisOlsHasEmbeddingsForIt() {
        assertEquals("model-b", EmbeddingDefaults.defaultAmong("model-b", List.of("model-a", "model-b")));
        assertEquals("model-b", EmbeddingDefaults.defaultAmong(" model-b ", List.of("model-a", "model-b")),
                "whitespace around the setting is not part of the model name");
    }

    @Test
    void thereIsNoDefaultWhenThisOlsHasNoEmbeddingsForTheConfiguredModel() {
        assertNull(EmbeddingDefaults.defaultAmong("model-c", List.of("model-a", "model-b")));
        assertNull(EmbeddingDefaults.defaultAmong("model-c", List.of()), "an OLS with no embeddings has no default");
    }

    @Test
    void thereIsNoDefaultWhenNoneIsConfigured() {
        assertNull(EmbeddingDefaults.defaultAmong("", List.of("model-a")));
        assertNull(EmbeddingDefaults.defaultAmong("  ", List.of("model-a")));
        assertNull(EmbeddingDefaults.defaultAmong(null, List.of("model-a")));
    }

    @Test
    void aRequestUsesTheModelItNamesWithoutTheModelListBeingRead() {
        assertEquals("model-x", EmbeddingDefaults.resolve("model-x", "model-b", () -> fail("not needed")));
    }

    @Test
    void aRequestThatNamesNoModelUsesTheDefault() {
        assertEquals("model-b", EmbeddingDefaults.resolve(null, "model-b", () -> List.of("model-a", "model-b")));
        assertEquals("model-b", EmbeddingDefaults.resolve("", "model-b", () -> List.of("model-a", "model-b")));
        assertEquals("model-b", EmbeddingDefaults.resolve("  ", "model-b", () -> List.of("model-a", "model-b")));
    }

    @Test
    void aRequestThatNamesNoModelIsRefusedWhenThisOlsHasNoEmbeddings() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> EmbeddingDefaults.resolve(null, "model-b", List::of));

        assertEquals("No embedding model was given, and this OLS has no embeddings", refused.getMessage());
    }

    @Test
    void aRequestThatNamesNoModelIsRefusedWithTheModelsThereAreWhenThereIsNoDefault() {
        IllegalArgumentException lacksIt = assertThrows(IllegalArgumentException.class,
                () -> EmbeddingDefaults.resolve(null, "model-c", () -> List.of("model-b", "model-a")));
        IllegalArgumentException noneConfigured = assertThrows(IllegalArgumentException.class,
                () -> EmbeddingDefaults.resolve(null, "", () -> List.of("model-b", "model-a")));

        String expected = "No embedding model was given, and this OLS has no default embedding model. "
                + "It has embeddings for: model-a, model-b";
        assertEquals(expected, lacksIt.getMessage());
        assertEquals(expected, noneConfigured.getMessage());
    }
}
