package uk.ac.ebi.spot.ols.controller.api.v1;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.ac.ebi.spot.ols.controller.api.exception.GlobalExceptionHandler;
import uk.ac.ebi.spot.ols.testsupport.PostgresIntegrationTestSupport;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
class V1SearchControllerIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            PostgresIntegrationTestSupport.newContainer();

    private static PostgresIntegrationTestSupport.SearchClientHandle searchClientHandle;
    private static MockMvc mockMvc;

    @BeforeAll
    static void setUpApplicationPath() {
        PostgresIntegrationTestSupport.initializeClassDatabase(POSTGRES);
        searchClientHandle = PostgresIntegrationTestSupport.createSearchClient(POSTGRES);

        V1SearchController controller = new V1SearchController();
        ReflectionTestUtils.setField(controller, "searchClient", searchClientHandle.searchClient());
        mockMvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterAll
    static void closeDatabaseClient() {
        searchClientHandle.close();
    }

    @Test
    void searchesThroughTheControllerAndRealPostgresClient() throws Exception {
        mockMvc.perform(get("/api/search")
                        .param("q", "liver")
                        .param("ontology", "efo")
                        .param("type", "class")
                        .param("rows", "1"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.responseHeader.status").value(0))
                .andExpect(jsonPath("$.response.numFound").value(3))
                .andExpect(jsonPath("$.response.start").value(0))
                .andExpect(jsonPath("$.response.docs.length()").value(1))
                .andExpect(jsonPath("$.response.docs[0].iri")
                        .value("http://example.org/EFO_0001"))
                .andExpect(jsonPath("$.response.docs[0].label").value("Liver disease"))
                .andExpect(jsonPath("$.facet_counts.facet_fields.ontologyId[0]").value("efo"))
                .andExpect(jsonPath("$.facet_counts.facet_fields.ontologyId[1]").value("3"));
    }

    @Test
    void returnsOntologyBucketsEvenWhenTheRequestedOntologyHasNoMatches() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "live").param("ontology", "missing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.numFound").value(0))
                .andExpect(jsonPath("$.response.docs.length()").value(0))
                .andExpect(jsonPath("$.facet_counts.facet_fields.ontologyId", contains("efo", "4")))
                .andExpect(jsonPath("$.facet_counts.facet_fields.type").isEmpty())
                .andExpect(jsonPath("$.facet_counts.facet_fields.isObsolete").isEmpty());
    }

    @Test
    void keepsTotalAndFacetExclusionsOnAnEmptyPage() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "liver").param("ontology", "efo")
                        .param("type", "class").param("start", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.numFound").value(3))
                .andExpect(jsonPath("$.response.docs.length()").value(0))
                .andExpect(jsonPath("$.facet_counts.facet_fields.type", contains("class", "3", "individual", "1")))
                .andExpect(jsonPath("$.facet_counts.facet_fields.isObsolete", contains("false", "3", "true", "2")));
    }

    @ParameterizedTest
    @CsvSource({
            "LiVeR DiSeAsE, EFO_0001",
            "hEpAtIc DiSoRdEr, EFO_0001",
            "LIVER AILMENT, EFO_0002"
    })
    void exactSearchDefaultsToCaseInsensitiveLabelsAndSynonyms(String query, String shortForm)
            throws Exception {
        for (String queryFields : new String[] {null, "", "label,synonym"}) {
            MockHttpServletRequestBuilder request = get("/api/search")
                    .param("q", query)
                    .param("ontology", "efo")
                    .param("exact", "true");
            if (queryFields != null) {
                request.param("queryFields", queryFields);
            }
            mockMvc.perform(request)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.response.numFound").value(1))
                    .andExpect(jsonPath("$.response.docs[0].iri")
                            .value("http://example.org/" + shortForm));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "liver",
            "hepatic",
            "A disorder affecting hepatic tissue.",
            "Liver-disease",
            "livers diseases"
    })
    void exactSearchWithoutQueryFieldsExcludesPartialStemmedAndDefinitionMatches(String query)
            throws Exception {
        mockMvc.perform(get("/api/search")
                        .param("q", query)
                        .param("ontology", "efo")
                        .param("exact", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.numFound").value(0))
                .andExpect(jsonPath("$.response.docs.length()").value(0));
    }

    @Test
    void explicitQueryFieldsStillAllowExactDefinitionMatches() throws Exception {
        mockMvc.perform(get("/api/search")
                        .param("q", "A disorder affecting hepatic tissue.")
                        .param("ontology", "efo")
                        .param("exact", "true")
                        .param("queryFields", "description"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.numFound").value(1))
                .andExpect(jsonPath("$.response.docs[0].iri")
                        .value("http://example.org/EFO_0001"));
    }
}
