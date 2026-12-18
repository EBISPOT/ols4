import { asArray } from "../app/util";
import Reified from "./Reified";
import Thing from "./Thing";

export default class Ontology extends Thing {
  getOntologyId(): string {
    return this.properties["ontologyId"];
  }
  getName(): string {
    let names = Reified.fromJson<string>(
      this.properties["label"] || this.properties["title"] || ""
    );
    return (names[0] && names[0].value) || this.getOntologyId();
  }
  getDescription(): string {
    let descriptions = Reified.fromJson<string>(
      this.properties["definition"] || this.properties["description"] || ""
    );
    return (descriptions[0] && descriptions[0].value) || "";
  }
  getSourceFileTimestamp(): string {
    return this.properties["sourceFileTimestamp"];
  }
  getNumEntities(): number {
    return parseInt(this.properties["numberOfEntities"]);
  }
  getNumClasses(): number {
    return parseInt(this.properties["numberOfClasses"]);
  }
  getNumProperties(): number {
    return parseInt(this.properties["numberOfProperties"]);
  }
  getNumIndividuals(): number {
    return parseInt(this.properties["numberOfIndividuals"]);
  }
  getLogoURL(): string {
    // depicted_by comes from OBO Foundry configs, logo from other configs or the ontology header
    return this.properties["depicted_by"] || this.properties["logo"] || undefined;
  }
  // alternate formats of the ontology (dcterms:hasFormat), e.g. a CSV rendering
  getHasFormats(): string[] {
    return asArray(this.properties["http://purl.org/dc/terms/hasFormat"] || []);
  }
  getDepictedBy(): Reified<string>[] {
    return Reified.fromJson<string>([
      ...asArray(this.properties["http://xmlns.com/foaf/0.1/depicted_by"] || []),
      ...asArray(this.properties["http://xmlns.com/foaf/0.1/depiction"] || []),
    ]);
  }
  getOntologyPurl(): string {
    return this.properties["ontologyPurl"];
  }
  getHomepage(): string {
    return this.properties["homepage"];
  }
  getMailingList(): string {
    return this.properties["mailingList"];
  }
  getTracker(): string {
    return this.properties["tracker"];
  }
  getVersionIri(): string {
    return this.properties["http://www.w3.org/2002/07/owl#versionIRI"];
  }
  getVersion(): string {
    return this.properties["http://www.w3.org/2002/07/owl#versionInfo"];
  }
  getVersionFromIri(): string {
    const versionIri =
      this.properties["http://www.w3.org/2002/07/owl#versionIRI"];
    if (!versionIri) return "";
    const versionFromDate = versionIri.match(/\d{4}-\d{2}-\d{2}/);

    if (versionFromDate && versionFromDate.length > 0) {
      return versionFromDate[0];
    } else {
      const versionFromNumber = versionIri.match(/\/v[d.].*\//);
      return versionFromNumber
        ? versionFromNumber[0].replaceAll("/", "").replace("v", "")
        : "";
    }
  }
  getLoaded(): string {
    return this.properties["loaded"];
  }
  getAnnotationPredicates(): string[] {
    let annotationPredicates = new Set();

    for (let predicate of Object.keys(this.properties)) {
      // properties without an IRI are things that were added by rdf2json so should not
      // be included as annotations
      if (predicate.indexOf("://") === -1) continue;

      if (predicate === "http://purl.obolibrary.org/obo/IAO_0000700") {
        // "has preferred root term"
        continue;
      }

      // anything in the rdf, rdfs, owl namespaces aren't considered annotations
      if (
        !(
          predicate.startsWith("http://www.w3.org/2000/01/rdf-schema#") ||
          predicate.startsWith("http://www.w3.org/1999/02/22-rdf-syntax-ns#") ||
          predicate.startsWith("http://www.w3.org/2002/07/owl#")
        )
      ) {
        annotationPredicates.add(predicate);
      }
    }

    return Array.from(annotationPredicates) as string[];
  }
  getPreferredRoots(): string[] {
    return asArray(this.properties["preferredRoot"]);
  }
  getLanguages(): string[] {
    return asArray(this.properties["language"]);
  }
  getImportsFrom(): string[] {
    return asArray(this.properties["importsFrom"]);
  }
  getExportsTo(): string[] {
    return asArray(this.properties["exportsTo"]);
  }
  getAllowDownload(): string {
    return this.properties["allowDownload"];
  }
  isFallback(): boolean {
    return this.properties["is_fallback"] === true;
  }
  isDeprecated(): boolean {
    return this.properties["is_deprecated"] === true;
  }
  getTags(): string[] {
    return asArray(this.properties["tags"]);
  }
  getDomain(): string {
    const domain = this.properties["domain"];
    if (Array.isArray(domain)) return domain[0] || "";
    return domain || "";
  }
  isFoundry(): boolean {
    return this.properties["is_foundry"] === true;
  }
}
