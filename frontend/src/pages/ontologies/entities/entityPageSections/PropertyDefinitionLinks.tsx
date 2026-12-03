import { ExternalLink } from "lucide-react";
import { Link, useSearchParams } from "react-router-dom";
import type { LinkedEntity } from "../../../../model/LinkedEntities";

export default function PropertyDefinitionLinks({
  property,
  iri,
  label,
}: {
  property: LinkedEntity | undefined;
  iri: string;
  label: string;
}) {
  const [searchParams] = useSearchParams();
  const lang = encodeURIComponent(searchParams.get("lang") || "en");
  const encodedIri = encodeURIComponent(encodeURIComponent(property?.iri || iri));

  return (
    <>
      {Array.from(new Set(property?.definedBy)).map((ontologyId) => {
        const description = `View ${label} in ${ontologyId.toUpperCase()}`;
        return (
          <Link
            key={ontologyId}
            className="link-ontology ml-1 inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-sm text-white uppercase"
            to={`/ontologies/${encodeURIComponent(ontologyId)}/properties/${encodedIri}?lang=${lang}`}
            title={description}
            aria-label={description}
          >
            {ontologyId}
            <ExternalLink size={12} aria-hidden="true" />
          </Link>
        );
      })}
    </>
  );
}
