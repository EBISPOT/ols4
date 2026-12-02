import Entity, { HierarchicalRelation } from "../../../model/Entity";

export interface DescribedRelation {
  key: string;
  label: string;
  // Read down the tree (parent → node) rather than up (node → parent)
  fromParent: boolean;
  sentence: string;
}

// The relations that put a node under its parent, other than subclass and instance of,
// worded the way the tree reads. The dataload materialises each relation from the node up
// to its parent (part of); when the ontology declares an inverse (has part) the tree reads
// it down, "↑ has part" before the node, and otherwise up, "part of ↑" after it. Either way
// the label sits between the two terms it relates, and ↑ stands for the parent.
export function describeRelations(
  entity: Entity,
  title: string,
  relations: HierarchicalRelation[],
  parentTitle = "its parent"
): DescribedRelation[] {
  return relations.map(({ childRelationToParent, parentRelationToChild }) => {
    const iri = parentRelationToChild || childRelationToParent;
    const label = entity.getLinkedEntities().getLabelForIri(iri) || iri.split(/[#/]/).pop() || iri;
    return parentRelationToChild
      ? { key: childRelationToParent, label, fromParent: true, sentence: `${parentTitle} ${label} ${title}` }
      : { key: childRelationToParent, label, fromParent: false, sentence: `${title} ${label} ${parentTitle}` };
  });
}

export function RelationLabel({ relation }: { relation: DescribedRelation }) {
  return (
    <span className="ols-tree-relation-label" title={relation.sentence}>
      {relation.fromParent && <span aria-hidden="true">↑ </span>}
      {relation.label}
      {!relation.fromParent && <span aria-hidden="true"> ↑</span>}
    </span>
  );
}
