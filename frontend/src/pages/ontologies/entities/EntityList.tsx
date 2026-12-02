import { useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { useAppDispatch, useAppSelector } from "../../../app/hooks";
import DataTable, { Column } from "../../../components/DataTable";
import Entity from "../../../model/Entity";
import { getEntities, getDirectChildrenEntities, directChildrenTableKey } from "../ontologiesSlice";
import Individual from "../../../model/Individual";
import Property from "../../../model/Property";
import { describeRelations, RelationLabel } from "./TreeRelations";

type EntityListProps = {
  ontologyId: string;
  entityType: "entities" | "classes" | "properties" | "individuals";
  parentEntityIri?: string;
  tableKey?: string;
  lang?: string;
  showObsoleteEnabled?: boolean;
  subsetTree?: string[];
  apiUrl?: string;
  showImportedEnabled?: boolean;
  // For a tree's direct children: show each row's relation to the parent, titled parentTitle
  showRelations?: boolean;
  parentTitle?: string;
  treeScopeKey?: string;
  requestKey?: string;
  onNavigateToEntity?: (ontologyId: string, entity: Entity) => void;
  title?: string;
};

export default function EntityList(props: EntityListProps) {
  return props.onNavigateToEntity
    ? <EntityListContent {...props} />
    : <RoutedEntityList {...props} />;
}

function RoutedEntityList(props: EntityListProps) {
  const navigate = useNavigate();
  return <EntityListContent {...props} onNavigateToEntity={(ontologyId, row) => {
    const termUrl = encodeURIComponent(encodeURIComponent(row.properties.iri));
    navigate(`/ontologies/${ontologyId}/${row.getTypePlural()}/${termUrl}`);
  }} />;
}

function EntityListContent({
  ontologyId,
  entityType,
  parentEntityIri,
  tableKey,
  lang,
  showObsoleteEnabled,
  subsetTree,
  apiUrl,
  showImportedEnabled,
  showRelations,
  parentTitle,
  treeScopeKey,
  requestKey,
  onNavigateToEntity,
  title,
}: EntityListProps) {
  const dispatch = useAppDispatch();
  

  const [attempt, retry] = useState(0);
  const [page, setPage] = useState<number>(0);
  const [rowsPerPage, setRowsPerPage] = useState<number>(10);
  const [search, setSearch] = useState<string>("");

  const tableId = directChildrenTableKey({ tableKey, entityType, entityIri: parentEntityIri });
  const table = useAppSelector(state => state.ontologies.directChildrenTables[tableId]);
  const failed = useAppSelector(state => state.ontologies.treeRequestErrors[`ontologies_direct_children_entities:${tableId}`]);
  const listEntities = useAppSelector(state => state.ontologies.entities);
  const listTotal = useAppSelector(state => state.ontologies.totalEntities);
  const entities = parentEntityIri ? table?.elements || [] : listEntities;
  const totalEntities = parentEntityIri ? table?.totalElements || 0 : listTotal;

  useEffect(() => {
    if (parentEntityIri) {
      // Fetch direct children using the specific API endpoint
      const promise = dispatch(
        getDirectChildrenEntities({
          ontologyId,
          entityIri: parentEntityIri,
          tableKey: tableId,
          entityType,
          page,
          size: rowsPerPage,
          search,
          lang,
          showObsoleteEnabled,
          subsetTree,
          apiUrl,
          showImportedEnabled,
          treeScopeKey,
          requestKey,
        })
      );
      return () => promise.abort();
    } else {
      // Use regular entities endpoint for general browsing
      const searchParam = search ? `*${search}*` : search;
      const params: any = { 
        ontologyId, 
        entityType, 
        page, 
        rowsPerPage, 
        search: searchParam 
      };
      
      if (lang) params.lang = lang;
      if (showObsoleteEnabled !== undefined) params.includeObsoleteEntities = showObsoleteEnabled;
      
      dispatch(getEntities(params));
    }
  }, [dispatch, ontologyId, entityType, page, rowsPerPage, search, parentEntityIri, lang, showObsoleteEnabled, JSON.stringify(subsetTree), apiUrl, showImportedEnabled, treeScopeKey, requestKey, tableId, attempt]);

  useEffect(() => {
    setPage(0);
  }, [entityType, parentEntityIri]);

  // Reset page when search changes
  useEffect(() => {
    setPage(0);
  }, [search]);

  // base columns are shown for all entity types.
  const baseColumns: readonly Column[] = [
    {
      name: "Name",
      sortable: true,
      selector: (entity: Entity) => entity.getName(),
    },
    {
      name: "ID",
      sortable: true,
      selector: (entity: Entity) => entity.getShortForm(),
    },
  ];

  // If the entity type is "individuals", add a "associated class" column.
  const individualTypeColumn: Column = {
    name: "Associated Class",
    sortable: true,
    selector: (entity: Entity) => {
      if(entity instanceof Individual) {
        const types = entity.getIndividualTypes();
        const linkedEntities = entity.getLinkedEntities();
        if (types && types.length > 0) {
          return types
              .map((val: any) => {
                if (!(typeof val === "object" && !Array.isArray(val))) {
                  return (
                      linkedEntities.getLabelForIri(val) ||
                      val.split("/").pop() ||
                      val
                  );
                }
                if (typeof val === "object" && !Array.isArray(val)) {
                  // If the object has the "someValuesFrom" property, use the custom format.
                  if (val["http://www.w3.org/2002/07/owl#someValuesFrom"]) {
                    const someValuesFromIri = val["http://www.w3.org/2002/07/owl#someValuesFrom"];
                    const onPropertyIri = val["http://www.w3.org/2002/07/owl#onProperty"];
                    const someValuesLabel =
                        linkedEntities.getLabelForIri(someValuesFromIri) ||
                        (typeof someValuesFromIri === "string" && someValuesFromIri.split("/").pop()) ||
                        someValuesFromIri;
                    const propertyLabel =
                        linkedEntities.getLabelForIri(onPropertyIri) ||
                        (typeof onPropertyIri === "string" && onPropertyIri.split("/").pop()) ||
                        onPropertyIri;
                    return `${propertyLabel} some ${someValuesLabel}`;
                  }
                }
              })
              .join(", ");
        }
      }
      return "";
    },
  };

  // Define domain column for properties
  const domainColumn: Column = {
    name: "Domain",
    sortable: true,
    selector: (entity: Entity) => {
      if(entity instanceof Property) {
        const domains = entity.getDomain();
        if (domains && domains.length > 0) {
          const linkedEntities = entity.getLinkedEntities();
          return domains
              .map((domain: any) => {
                // Handle string IRIs
                if (typeof domain === "string") {
                  return formatIri(domain, linkedEntities);
                }

                // Handle array (could be a list of domains)
                if (Array.isArray(domain)) {
                  return domain.map((item: any) => {
                    if (typeof item === "string") {
                      return formatIri(item, linkedEntities);
                    }
                    if (typeof item === "object") {
                      // Handle unionOf inside an object in the array
                      if (item["http://www.w3.org/2002/07/owl#unionOf"] &&
                          Array.isArray(item["http://www.w3.org/2002/07/owl#unionOf"])) {

                        const unionOf = item["http://www.w3.org/2002/07/owl#unionOf"];
                        return unionOf.map((unionItem: any) => {
                          if (typeof unionItem === "string") {
                            return formatIri(unionItem, linkedEntities);
                          }
                          if (typeof unionItem === "object" &&
                              unionItem["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                              unionItem["http://www.w3.org/2002/07/owl#onProperty"]) {
                            return formatRestriction(unionItem, linkedEntities);
                          }
                          return "";
                        }).filter(Boolean).join(" or ");
                      }
                    }
                    return "";
                  }).filter(Boolean).join(", ");
                }

                // Handle complex domain objects
                if (typeof domain === "object" && !Array.isArray(domain)) {
                  // Check for someValuesFrom restriction
                  if (domain["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                      domain["http://www.w3.org/2002/07/owl#onProperty"]) {
                    return formatRestriction(domain, linkedEntities);
                  }

                  // Check for unionOf
                  const unionOf = domain["http://www.w3.org/2002/07/owl#unionOf"];
                  if (unionOf && Array.isArray(unionOf)) {
                    return unionOf.map((item: any) => {
                      if (typeof item === "string") {
                        return formatIri(item, linkedEntities);
                      }
                      if (typeof item === "object" &&
                          item["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                          item["http://www.w3.org/2002/07/owl#onProperty"]) {
                        return formatRestriction(item, linkedEntities);
                      }
                      return "";
                    }).filter(Boolean).join(" or ");
                  }

                  // Check for owl:intersectionOf
                  const intersectionOf = domain["http://www.w3.org/2002/07/owl#intersectionOf"];
                  if (intersectionOf && Array.isArray(intersectionOf)) {
                    return intersectionOf.map((item: any) => {
                      // Handle string IRIs in the intersection
                      if (typeof item === "string") {
                        return formatIri(item, linkedEntities);
                      }

                      // Handle objects in the intersection, particularly looking for owl:oneOf
                      if (typeof item === "object" && !Array.isArray(item)) {
                        // Handle restriction in intersection
                        if (item["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                            item["http://www.w3.org/2002/07/owl#onProperty"]) {
                          return formatRestriction(item, linkedEntities);
                        }

                        // Handle oneOf in intersection
                        const oneOf = item["http://www.w3.org/2002/07/owl#oneOf"];
                        if (oneOf && Array.isArray(oneOf)) {
                          // Format the oneOf elements as a comma-separated list inside curly braces
                          return `{${oneOf.join(", ")}}`;
                        }
                      }

                      return "";
                    }).filter(Boolean).join(" and ");
                  }
                }

                return "";
              })
              .filter(Boolean)
              .join(", ");
        }
      }
      return "";
    },
  };

  // Define range column for properties
  const rangeColumn: Column = {
    name: "Range",
    sortable: true,
    selector: (entity: Entity) => {
      if(entity instanceof Property) {
        const ranges = entity.getRange();
        if (ranges && ranges.length > 0) {
          const linkedEntities = entity.getLinkedEntities();
          return ranges
              .map((range: any) => {
                // Handle string IRIs
                if (typeof range === "string") {
                  return formatIri(range, linkedEntities);
                }

                // Handle array (could be a list of ranges)
                if (Array.isArray(range)) {
                  return range.map((item: any) => {
                    if (typeof item === "string") {
                      return formatIri(item, linkedEntities);
                    }
                    if (typeof item === "object") {
                      // Handle unionOf inside an object in the array
                      if (item["http://www.w3.org/2002/07/owl#unionOf"] &&
                          Array.isArray(item["http://www.w3.org/2002/07/owl#unionOf"])) {

                        const unionOf = item["http://www.w3.org/2002/07/owl#unionOf"];
                        return unionOf.map((unionItem: any) => {
                          if (typeof unionItem === "string") {
                            return formatIri(unionItem, linkedEntities);
                          }
                          if (typeof unionItem === "object" &&
                              unionItem["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                              unionItem["http://www.w3.org/2002/07/owl#onProperty"]) {
                            return formatRestriction(unionItem, linkedEntities);
                          }
                          return "";
                        }).filter(Boolean).join(" or ");
                      }
                    }
                    return "";
                  }).filter(Boolean).join(", ");
                }

                // Handle complex range objects
                if (typeof range === "object" && !Array.isArray(range)) {
                  // Check for someValuesFrom restriction
                  if (range["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                      range["http://www.w3.org/2002/07/owl#onProperty"]) {
                    return formatRestriction(range, linkedEntities);
                  }

                  // Check for unionOf
                  const unionOf = range["http://www.w3.org/2002/07/owl#unionOf"];
                  if (unionOf && Array.isArray(unionOf)) {
                    return unionOf.map((item: any) => {
                      if (typeof item === "string") {
                        return formatIri(item, linkedEntities);
                      }
                      if (typeof item === "object" &&
                          item["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                          item["http://www.w3.org/2002/07/owl#onProperty"]) {
                        return formatRestriction(item, linkedEntities);
                      }
                      return "";
                    }).filter(Boolean).join(" or ");
                  }

                  // Check for owl:intersectionOf
                  const intersectionOf = range["http://www.w3.org/2002/07/owl#intersectionOf"];
                  if (intersectionOf && Array.isArray(intersectionOf)) {
                    return intersectionOf.map((item: any) => {
                      // Handle string IRIs in the intersection
                      if (typeof item === "string") {
                        return formatIri(item, linkedEntities);
                      }

                      // Handle objects in the intersection, particularly looking for owl:oneOf
                      if (typeof item === "object" && !Array.isArray(item)) {
                        // Handle restriction in intersection
                        if (item["http://www.w3.org/2002/07/owl#someValuesFrom"] &&
                            item["http://www.w3.org/2002/07/owl#onProperty"]) {
                          return formatRestriction(item, linkedEntities);
                        }

                        // Handle oneOf in intersection
                        const oneOf = item["http://www.w3.org/2002/07/owl#oneOf"];
                        if (oneOf && Array.isArray(oneOf)) {
                          // Format the oneOf elements as a comma-separated list inside curly braces
                          return `{${oneOf.join(", ")}}`;
                        }
                      }

                      return "";
                    }).filter(Boolean).join(" and ");
                  }
                }
                return "";
              })
              .filter(Boolean)
              .join(", ");
        }
      }
      return "";
    },
  };

  // Helper function to format someValuesFrom restrictions
  const formatRestriction = (restriction: any, linkedEntities: any) => {
    const someValuesFromIri = restriction["http://www.w3.org/2002/07/owl#someValuesFrom"];
    const onPropertyIri = restriction["http://www.w3.org/2002/07/owl#onProperty"];

    if (!someValuesFromIri || !onPropertyIri) return "";

    const someValuesLabel =
        linkedEntities.getLabelForIri(someValuesFromIri) ||
        (typeof someValuesFromIri === "string" && someValuesFromIri.split("/").pop()) ||
        someValuesFromIri;

    const propertyLabel =
        linkedEntities.getLabelForIri(onPropertyIri) ||
        (typeof onPropertyIri === "string" && onPropertyIri.split("/").pop()) ||
        onPropertyIri;

    return `${propertyLabel} some ${someValuesLabel}`;
  };

  // Helper function to format IRIs
  const formatIri = (iri: string, linkedEntities: any) => {
    return linkedEntities.getLabelForIri(iri) || iri.split("/").pop() || iri;
  };

  // The relations, other than subclass and instance of, that put each direct child under
  // the parent, as the tree shows them on the rows it lists inline
  const rowRelations = (entity: Entity) => parentEntityIri && showRelations && entity.getType() !== "property"
    ? describeRelations(entity, String(entity.getName() ?? entity.getIri()),
        entity.getHierarchicalParentRelations(parentEntityIri), parentTitle)
    : [];
  const relationColumn: Column = {
    name: "Relation",
    sortable: false,
    selector: (entity: Entity) => {
      const relations = rowRelations(entity);
      return relations.length
        ? relations.map(relation => <RelationLabel key={relation.key} relation={relation} />)
        : "—";
    },
  };

  // Merge columns based on the entity type.
  let columns = [...baseColumns];

  if (entities.some(entity => rowRelations(entity).length > 0)) {
    columns.push(relationColumn);
  }
  if (entityType === "individuals") {
    columns.push(individualTypeColumn);
  } else if (entityType === "properties") {
    columns.push(domainColumn, rangeColumn);
  }

  return (
    <div className={parentEntityIri ? "mt-4 p-3 bg-gray-50 rounded-lg whitespace-normal" : "mt-2"}>
      {title && (
        <div className="mb-3">
          <h4 className="text-lg font-semibold text-gray-700">
            {title}
          </h4>
          <p className="text-sm text-gray-600">
            This node has more than 1000 direct children. Use the list below to browse them.
          </p>
        </div>
      )}
      
      <DataTable
        wrapControls={!!parentEntityIri}
        resultStatus={parentEntityIri ? (
          failed ? <div role="alert">Unable to load direct children. <button type="button" className="link-default" onClick={() => retry(n => n + 1)}>Retry direct children</button></div>
          : table?.loading ? <p role="status">Loading direct children…</p>
          : table && totalEntities === 0 ? <p role="status">No direct children match the current settings.</p>
          : undefined
        ) : undefined}
        columns={columns}
        data={entities}
        dataCount={totalEntities}
        placeholder={parentEntityIri && entityType === "classes" ? "Search children..." : `Search ${entityType}...`}
        page={page}
        rowsPerPage={rowsPerPage}
        onPageChange={(pg: number) => {
          setPage(pg);
        }}
        onRowsPerPageChange={(rows: number) => {
          setRowsPerPage((prev) => {
            if (rows !== prev) setPage(0);
            return rows;
          });
        }}
        onSelectRow={(row) => {
          if (onNavigateToEntity) {
            onNavigateToEntity(ontologyId, row);
          }
        }}
        onFilter={(searchTerm: string) => {
          setPage(0);
          setSearch(searchTerm);
        }}
      />
    </div>
  );
}
