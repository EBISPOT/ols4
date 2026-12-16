package uk.ac.ebi.spot.ols.controller.api.v2;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import uk.ac.ebi.spot.ols.config.WebConfig;
import uk.ac.ebi.spot.ols.controller.api.exception.GlobalExceptionHandler;
import uk.ac.ebi.spot.ols.repository.ClassRepository;
import uk.ac.ebi.spot.ols.repository.PropertyRepository;
import uk.ac.ebi.spot.ols.repository.postgres.OlsPostgresClient;
import uk.ac.ebi.spot.ols.service.EmbeddingServiceClient;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web-integration coverage for the default embedding model as a setting of the deployment
 * ({@code ols.embedding.default-model}, env var OLS_EMBEDDING_DEFAULT_MODEL): the model
 * {@link V2LLMController} uses for a text search that names none, and marks in {@code /llm_models}.
 * {@link V2LLMControllerWIT} covers a deployment that does not set it (the built-in default), and
 * {@code EmbeddingDefaultsTest} how the setting is read, including one set to nothing.
 */
@WebMvcTest(V2LLMController.class)
@TestPropertySource(properties = "ols.embedding.default-model=deployment_model")
@ContextConfiguration(classes = {
        V2LLMController.class,
        GlobalExceptionHandler.class,
        WebConfig.class
})
class V2LLMControllerDefaultModelWIT {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    ClassRepository classRepository;

    @MockitoBean
    PropertyRepository propertyRepository;

    @MockitoBean
    EmbeddingServiceClient embeddingServiceClient;

    @MockitoBean
    OlsPostgresClient postgresClient;

    @Test
    void aTextSearchThatNamesNoModelUsesTheDeploymentsModel() throws Exception {
        when(postgresClient.getEmbeddingModels())
                .thenReturn(List.of("harrier-oss-v1-27b_pca512", "deployment_model"));
        when(embeddingServiceClient.embedText(any(), any())).thenReturn(new float[] {1.0f});
        when(postgresClient.searchByVector(any(), any(), any(), any(), anyBoolean()))
                .thenReturn(new PageImpl<>(List.<JsonElement>of(JsonParser.parseString("{}"))));

        mockMvc.perform(get("/api/v2/entities/llm_search").param("q", "liver"))
                .andExpect(status().isOk());

        verify(embeddingServiceClient).embedText("deployment_model", "liver");
        verify(postgresClient).searchByVector(
                eq("OntologyEntity"), eq(List.of(1.0)), any(), eq("deployment_model"), eq(true));
    }

    @Test
    void aTextSearchThatNamesNoModelIsRefusedWhenThisOlsLacksTheDeploymentsModel() throws Exception {
        when(postgresClient.getEmbeddingModels()).thenReturn(List.of("harrier-oss-v1-27b_pca512"));

        mockMvc.perform(get("/api/v2/entities/llm_search").param("q", "liver"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "No embedding model was given, and this OLS has no default embedding model. "
                                + "It has embeddings for: harrier-oss-v1-27b_pca512"));

        verify(embeddingServiceClient, never()).embedText(any(), any());
    }

    @Test
    void llmModelsMarksTheDeploymentsModelNotTheBuiltInOne() throws Exception {
        when(embeddingServiceClient.getAvailableModels()).thenReturn(List.of());
        when(postgresClient.getEmbeddingModels())
                .thenReturn(List.of("harrier-oss-v1-27b_pca512", "deployment_model"));

        mockMvc.perform(get("/api/v2/llm_models"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].model").value("deployment_model"))
                .andExpect(jsonPath("$[0].is_default").value(true))
                .andExpect(jsonPath("$[1].model").value("harrier-oss-v1-27b_pca512"))
                .andExpect(jsonPath("$[1].is_default").value(false));
    }
}
