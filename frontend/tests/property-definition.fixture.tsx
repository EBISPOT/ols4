import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import EntityAnnotationsSection from "../src/pages/ontologies/entities/entityPageSections/EntityAnnotationsSection";
import EntityRelatedFromSection from "../src/pages/ontologies/entities/entityPageSections/EntityRelatedFromSection";
import Class from "../src/model/Class";
import LinkedEntities from "../src/model/LinkedEntities";

export const propertyIri = "https://example.org/semapv/crossSpeciesExactMatch";

function example(definedBy: string[]) {
  const linkedEntity = {
    iri: propertyIri,
    definedBy,
    label: "cross-species exact match",
    hasLocalDefinition: false,
    type: ["annotationProperty"],
    numAppearsIn: 1,
  }
  const linkedEntities = new LinkedEntities({ [propertyIri]: linkedEntity });
  const entity = new Class({
    iri: "https://example.org/phenotype",
    ontologyId: "upheno",
    type: ["class"],
    linkedEntities: linkedEntities.linkedEntities,
    [propertyIri]: ["matching phenotype"],
  });
  return { entity, linkedEntities };
}

export function renderAnnotations(definedBy: string[]) {
  const { entity, linkedEntities } = example(definedBy);
  return renderToStaticMarkup(
    <MemoryRouter initialEntries={["/?lang=fr"]}>
      <EntityAnnotationsSection entity={entity} linkedEntities={linkedEntities} />
    </MemoryRouter>
  );
}

export function renderRelatedFrom(defineOnLaterEntity = false) {
  const { entity, linkedEntities } = example(defineOnLaterEntity ? [] : ["semapv"]);
  const related = new Class({
    iri: "https://example.org/other",
    ontologyId: "upheno",
    type: ["class"],
    label: "Another phenotype",
    relatedTo: [{ property: propertyIri, value: entity.getIri() }],
  });
  const relatedFrom = [related];
  if (defineOnLaterEntity) {
    relatedFrom.push(new Class({
      ...related.properties,
      iri: "https://example.org/later",
      label: "Later phenotype",
      linkedEntities: example(["semapv"]).linkedEntities.linkedEntities,
    }));
  }
  return renderToStaticMarkup(
    <MemoryRouter initialEntries={["/?lang=fr"]}>
      <EntityRelatedFromSection entity={entity} relatedFrom={relatedFrom} linkedEntities={linkedEntities} />
    </MemoryRouter>
  );
}
