import { asArray } from "../app/util";
import { LinkedEntity } from "./LinkedEntities";
import Reified from "./Reified";
import Thing from "./Thing";

// A relation that puts an entity under a hierarchical parent. The dataload reads every
// configured hierarchical property as child → parent, so childRelationToParent is always
// there; parentRelationToChild is its inverse, there only when the ontology declares one.
export interface HierarchicalRelation {
  childRelationToParent: string;
  parentRelationToChild: string | null;
}

export default abstract class Entity extends Thing {
  abstract getParents(): Reified<any>[];
  abstract getSuperEntities(): Reified<any>[];
  abstract getEquivalents(): Reified<any>[];

  isCanonical(): boolean {
    return this.properties["isDefiningOntology"] === true;
  }

  isDeprecated(): boolean {
    return (
      this.properties["isObsolete"] === true
    );
  }

  getDeprecationVersion(): string {
    // only supports EFO for now
    return this.properties["http://www.ebi.ac.uk/efo/obsoleted_in_version"];
  }

  getDeprecationReason(): Reified<any>[] {
    return Reified.fromJson<any>(
      this.properties["http://purl.obolibrary.org/obo/IAO_0000231"]
    ).concat(
      Reified.fromJson<any>(
        this.properties["http://www.ebi.ac.uk/efo/reason_for_obsolescence"]
      )
    );
  }

  getDeprecationReplacement(): string {
    return this.properties["http://purl.obolibrary.org/obo/IAO_0100001"];
  }

  getRelatedFrom(): Reified<any>[] {
    return Reified.fromJson<any>(this.properties["relatedFrom"]);
  }

  getDescriptionAsArray(): Reified<any>[] {
    return Reified.fromJson<any>(this.properties["definition"]);
  }

  hasDirectChildren(): boolean {
    return this.properties["hasDirectChildren"] === true;
  }

  hasHierarchicalChildren(): boolean {
    return this.properties["hasHierarchicalChildren"] === true;
  }

  hasChildren(): boolean {
    return this.hasDirectChildren() || this.hasHierarchicalChildren();
  }

  hasIndividuals(): boolean {
    return this.properties["hasIndividuals"] === true;
  }

  // Trees nest rdf:type instances under their class, so a class with only
  // individuals (no subclasses) must still be expandable.
  isExpandableInTree(): boolean {
    return (
      this.hasChildren() ||
      (this.getType() === "class" && this.hasIndividuals())
    );
  }

  getAncestorIris(): string[] {
    return asArray(this.properties["ancestor"]);
  }

  getHierarchicalAncestorIris(): string[] {
    return asArray(this.properties["hierarchicalAncestor"]);
  }

  getSynonyms() {
    return Reified.fromJson<any>(this.properties["synonym"]);
  }

  getExactSynonyms(): Reified<any>[] {
    const exactSynonymTypes = [
      "http://www.geneontology.org/formats/oboInOwl#hasExactSynonym",
      "http://www.geneontology.org/formats/oboInOwl#hasSynonym",
    ];
    return Reified.fromJson<any>(this.extractSynonyms(exactSynonymTypes)) || [];
  }

  getRelatedSynonyms(): Reified<any>[] {
    return Reified.fromJson<any>(this.extractSynonyms("http://www.geneontology.org/formats/oboInOwl#hasRelatedSynonym")) || [];
  }

  getBroadSynonyms(): Reified<any>[] {
    return Reified.fromJson<any>(this.extractSynonyms("http://www.geneontology.org/formats/oboInOwl#hasBroadSynonym")) || [];
  }

  getNarrowSynonyms(): Reified<any>[] {
    return Reified.fromJson<any>(this.extractSynonyms("http://www.geneontology.org/formats/oboInOwl#hasNarrowSynonym")) || [];
  }

  getAppearsIn(): string[] {
    return (this.properties["appearsIn"] || []) as string[];
  }

  getDefinedBy(): string[] {
    return (this.properties["definedBy"] || []) as string[];
  }

  getShortForm(): string {
    return this.properties["curie"] || this.properties["shortForm"];
  }

  getDepictedBy(): Reified<string>[] {
    return Reified.fromJson<string>(
      [ ...asArray(this.properties["http://xmlns.com/foaf/0.1/depicted_by"] || []),
        ...asArray(this.properties["http://xmlns.com/foaf/0.1/depiction"] || []) ]
    );
  }

  isPredicateFromInformalVocabulary(predicate: string): boolean {
    return predicate.startsWith("http://www.w3.org/2004/02/skos/core#") ||
        predicate.startsWith("http://purl.org/dc/terms/") ||
        predicate.startsWith("http://purl.org/dc/elements/1.1/") ||
        predicate.startsWith("http://schema.org/")
  }
  getAnnotationPredicates(): string[] {
    let definitionProperties = asArray(this.properties["definitionProperty"]);
    let synonymProperties = asArray(this.properties["synonymProperty"]);
    let annotationPredicates = new Set();

    for (let predicate of Object.keys(this.properties)) {
      // properties without an IRI are things that were added by rdf2json so should not
      // be included as annotations
      if (predicate.indexOf("://") === -1) continue;

      // this is handled explicitly in EntityPage
      if (predicate.startsWith("negativePropertyAssertion+")) continue;

      // this is handled explicitly in EntityPage
      if (predicate === "http://xmlns.com/foaf/0.1/depicted_by") continue;
      if (predicate === "http://xmlns.com/foaf/0.1/depiction") continue;

      // Object properties and data properties are not annotation properties, except in the case of informal vocabularies.
      if (!this.isPredicateFromInformalVocabulary(predicate)) {
        let linkedEntity = this.getLinkedEntities().get(predicate)
        if (linkedEntity != undefined && linkedEntity.type && linkedEntity.type.indexOf("objectProperty") !== -1) continue;
        if (linkedEntity != undefined && linkedEntity.type && linkedEntity.type.indexOf("dataProperty") !== -1) continue;
      }

      // If the value was already interpreted as definition/synonym, do
      // not include it as an annotation
      if (
        definitionProperties.indexOf(predicate) !== -1 ||
        synonymProperties.indexOf(predicate) !== -1
      ) {
        continue;
      }

      // anything in the rdf, rdfs, owl namespaces aren't displayed in the annotations section...
      if (
        predicate.startsWith("http://www.w3.org/2000/01/rdf-schema#") ||
        predicate.startsWith("http://www.w3.org/1999/02/22-rdf-syntax-ns#") ||
        predicate.startsWith("http://www.w3.org/2002/07/owl#")
      ) {
        // ...apart from these ones
        if (
          predicate !== "http://www.w3.org/2000/01/rdf-schema#comment" &&
          predicate !== "http://www.w3.org/2000/01/rdf-schema#seeAlso" &&
          // predicate !== "http://www.w3.org/2002/07/owl#hasKey" &&
          predicate !== "http://www.w3.org/2002/07/owl#disjointUnionOf"
        ) {
          continue;
        }
      }

      // while in general oboInOwl namespace properties are annotations, some
      // of them we don't want to display
      //
      if (
        //predicate === "http://www.geneontology.org/formats/oboInOwl#inSubset"
        predicate === "http://www.geneontology.org/formats/oboInOwl#id"
      ) {
        continue;
      }

      annotationPredicates.add(predicate);
    }

    // console.log("APs");
    // console.dir(Array.from(annotationPredicates));

    return Array.from(annotationPredicates) as string[];
  }

  getNumHierarchicalDescendants(): number {
    return this.properties["numHierarchicalDescendants"]
      ? this.properties["numHierarchicalDescendants"]
      : 0;
  }

  getNumDescendants(): number {
    return this.properties["numDescendants"]
      ? this.properties["numDescendants"]
      : 0;
  }

  // Every relation that puts this entity under parentIri, with its inverse. Each reified
  // axiom carries one relation, so read them one by one: Reified.getMetadata() would list
  // the relations and the inverses separately and lose which inverse belongs to which
  // relation when only some of them have one.
  getHierarchicalParentRelations(parentIri: string): HierarchicalRelation[] {
    const relations: HierarchicalRelation[] = [];
    for (const parent of Reified.fromJson<any>(this.properties["hierarchicalParent"])) {
      if (parent.value !== parentIri) continue;
      for (const axiom of parent.axioms || []) {
        const childRelationToParent = asArray<string>(axiom?.childRelationToParent)[0];
        if (!childRelationToParent || relations.some(r => r.childRelationToParent === childRelationToParent)) continue;
        relations.push({
          childRelationToParent,
          parentRelationToChild: asArray<string>(axiom.parentRelationToChild)[0] || null,
        });
      }
    }
    return relations;
  }

  extractSynonyms(synonymTypes: string | string[]): string[] {
    const result : string[] = [];
    // Check if 'synonymProperty' exists in 'this.properties'
    if (!this.properties || !this.properties.hasOwnProperty("synonymProperty")) {
      return result; // Return empty array if 'synonymProperty' doesn't exist
    }
    const synonymProperties = this.properties["synonymProperty"];
    const synonymPropsArray = Array.isArray(synonymProperties)
        ? synonymProperties
        : [synonymProperties];

    const synonymTypesArray = Array.isArray(synonymTypes)
        ? synonymTypes
        : [synonymTypes];

    synonymPropsArray.forEach((synonymProperty: string) => {
      if (synonymTypesArray.includes(synonymProperty)) {
        if (this.properties.hasOwnProperty(synonymProperty)) {
          const synonyms = this.properties[synonymProperty];
          if (synonyms) {
            result.push(...(Array.isArray(synonyms) ? synonyms : [synonyms]));
          }
        }
      }
    });

    return result;
  }

  getDescriptionsFromProperties(): { property: string; descriptions: Reified<any>[] }[] {
    const result: { property: string; descriptions: Reified<any>[] }[] = [];
    // Check if 'definitionProperty' exists in 'this.properties'
    if (!this.properties || !this.properties.hasOwnProperty("definitionProperty")) {
      return result; // Return empty array if 'definitionProperty' doesn't exist
    }

    const definitionProperties = this.properties["definitionProperty"];
    const definitionPropsArray = Array.isArray(definitionProperties)
        ? definitionProperties
        : [definitionProperties];

    definitionPropsArray.forEach((definitionProperty: string) => {
      if (this.properties.hasOwnProperty(definitionProperty)) {
        const descriptions = this.properties[definitionProperty];
        if (descriptions) {
          const reifiedDescriptions = Reified.fromJson(
              Array.isArray(descriptions) ? descriptions : [descriptions]
          );

          if (reifiedDescriptions.length > 0) {
            // Get property short name for display
            const propertyName = this.getPropertyShortName(definitionProperty);
            result.push({
              property: propertyName,
              descriptions: reifiedDescriptions
            });
          }
        }
      }
    });

    return result;
  }

  private getPropertyShortName(propertyIri: string): string {
    // Special case for IAO_0000115
    if (propertyIri === "http://purl.obolibrary.org/obo/IAO_0000115") {
      return "Definition";
    }

    // Extract the last part of the IRI for display
    const parts = propertyIri.split(/[/#]/);
    const lastPart = parts[parts.length - 1];

    return lastPart
        .replace(/^./, str => str.toUpperCase()) // Capitalize first letter
        .trim();
  }
}
