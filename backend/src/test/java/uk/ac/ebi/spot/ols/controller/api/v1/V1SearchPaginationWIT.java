package uk.ac.ebi.spot.ols.controller.api.v1;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import uk.ac.ebi.spot.ols.config.WebConfig;
import uk.ac.ebi.spot.ols.controller.api.exception.GlobalExceptionHandler;
import uk.ac.ebi.spot.ols.repository.search.OlsSearchClient;
import uk.ac.ebi.spot.ols.repository.v1.V1OntologyRepository;
import uk.ac.ebi.spot.ols.service.PostgresClient;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({V1SearchController.class, V1SelectController.class, V1SuggestController.class})
@ContextConfiguration(classes = {
        V1SearchController.class,
        V1SelectController.class,
        V1SuggestController.class,
        OlsSearchClient.class,
        GlobalExceptionHandler.class,
        WebConfig.class
})
class V1SearchPaginationWIT {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PostgresClient postgresClient;

    @MockitoBean
    private V1OntologyRepository ontologyRepository;

    @ParameterizedTest
    @CsvSource({
            "/api/search, start",
            "/api/search, rows",
            "/api/select, start",
            "/api/select, rows",
            "/api/suggest, start",
            "/api/suggest, rows"
    })
    void rejectsNegativePaginationBeforeAccessingPostgres(String path, String parameter) throws Exception {
        mockMvc.perform(get(path).param("q", "liver").param(parameter, "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(parameter + " must be non-negative"));

        verifyNoInteractions(postgresClient);
    }
}
