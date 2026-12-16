package uk.ac.ebi.spot.ols.repository.transforms;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalizationTransformTest {

    @Test
    void languageInvariantValuesDoNotPreventDefaultLiteralFallback() {
        JsonElement ontology = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    {"type": ["literal"], "value": "Adrien Barton"},
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "value": "Anoosha Sehar"}
                  ]
                }
                """);

        JsonElement expected = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    {"type": ["literal"], "value": "Adrien Barton"},
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "value": "Anoosha Sehar"}
                  ]
                }
                """);

        assertEquals(expected, LocalizationTransform.transform(ontology, "en"));
    }

    @Test
    void requestedLanguageStillTakesPrecedenceOverDefaultLiterals() {
        JsonElement ontology = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    {"type": ["literal"], "value": "Default name"},
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "lang": "fr", "value": "Nom francais"}
                  ]
                }
                """);

        JsonElement expected = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    "https://orcid.org/0000-0002-3410-4655",
                    "Nom francais"
                  ]
                }
                """);

        assertEquals(expected, LocalizationTransform.transform(ontology, "fr"));
    }

    @Test
    void defaultLiteralsStillTakePrecedenceOverEnglishFallback() {
        JsonElement ontology = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    {"type": ["literal"], "lang": "en", "value": "English name"},
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "value": "Default name"}
                  ]
                }
                """);

        JsonElement expected = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "value": "Default name"}
                  ]
                }
                """);

        assertEquals(expected, LocalizationTransform.transform(ontology, "fr"));
    }

    @Test
    void englishFallbackIsUsedWhenRequestedAndDefaultLiteralsAreMissing() {
        JsonElement ontology = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    {"type": ["literal"], "lang": "en", "value": "English name"},
                    "https://orcid.org/0000-0002-3410-4655"
                  ]
                }
                """);

        JsonElement expected = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    "English name",
                    "https://orcid.org/0000-0002-3410-4655"
                  ]
                }
                """);

        assertEquals(expected, LocalizationTransform.transform(ontology, "fr"));
    }

    @Test
    void apiTransformReturnsMixedUriAndDefaultLiteralValues() {
        JsonElement ontology = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "value": "Adrien Barton"},
                    {"type": ["literal"], "value": "Anoosha Sehar"}
                  ]
                }
                """);

        JsonElement expected = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    "https://orcid.org/0000-0002-3410-4655",
                    "Adrien Barton",
                    "Anoosha Sehar"
                  ]
                }
                """);

        assertEquals(
                expected,
                JsonTransformer.transformJson(ontology, "en", new JsonTransformOptions()));
    }

    @Test
    void nonStringInvariantValuesDoNotTriggerMixedStringArrayFallback() {
        JsonElement entity = json("""
                {
                  "type": ["entity", "individual"],
                  "searchableAnnotationValues": [
                    {"type": ["literal"], "value": "1234"},
                    false
                  ]
                }
                """);

        JsonElement expected = json("""
                {
                  "type": ["entity", "individual"],
                  "searchableAnnotationValues": [false]
                }
                """);

        assertEquals(expected, LocalizationTransform.transform(entity, "en"));
    }

    @Test
    void entityPredicateArraysPreserveUntaggedLiteralsBesideIris() {
        String predicate = "http://www.w3.org/2000/01/rdf-schema#seeAlso";
        JsonElement entity = json("""
                {
                  "type": ["entity", "property"],
                  "http://www.w3.org/2000/01/rdf-schema#seeAlso": [
                    "http://example.org/resource-one",
                    "http://example.org/resource-two",
                    {"type": ["literal"], "value": "http://example.org/default-literal"},
                    {"type": ["literal"], "lang": "fr", "value": "Voir aussi"}
                  ],
                  "negativePropertyAssertion+http://example.org/property": [
                    "http://example.org/resource-one",
                    {"type": ["literal"], "value": "Default literal"}
                  ]
                }
                """);

        var localized = LocalizationTransform.transform(entity, "en").getAsJsonObject();
        assertEquals(json("""
                [
                  "http://example.org/resource-one",
                  "http://example.org/resource-two",
                  {"type": ["literal"], "value": "http://example.org/default-literal"}
                ]
                """), localized.get(predicate));
        assertEquals(json("""
                ["http://example.org/resource-one"]
                """), localized.get("negativePropertyAssertion+http://example.org/property"));

        assertEquals(json("""
                ["http://example.org/resource-one", "http://example.org/resource-two", "Voir aussi"]
                """), LocalizationTransform.transform(entity, "fr").getAsJsonObject().get(predicate));
    }

    @Test
    void allLanguagesStillBypassesLocalization() {
        JsonElement ontology = json("""
                {
                  "type": ["ontology"],
                  "contributor": [
                    {"type": ["literal"], "value": "Default name"},
                    "https://orcid.org/0000-0002-3410-4655",
                    {"type": ["literal"], "lang": "fr", "value": "Nom francais"}
                  ]
                }
                """);

        assertEquals(ontology, LocalizationTransform.transform(ontology, "all"));
    }

    private static JsonElement json(String value) {
        return JsonParser.parseString(value);
    }
}
