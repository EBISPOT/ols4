# Tree browsing context

V2 entity list routes and child routes accept optional `treeContext=true`.
The default is `false`; existing list filtering behavior is unchanged.
This option is intended for tree roots, expansions, and their paginated child
fallback, not counts of members.

With tree context enabled, import and obsolete filters select eligible **members**.
Optional `subsetTree` narrows those same members before ancestry is computed.
The response contains candidates on paths to at least one eligible member,
including imported or obsolete connectors needed to reach that member. Candidate
root flags, entity type, parent IRI and search text still apply to returned rows;
they do not narrow the member seeds. In particular, an individual selected by a
subset can retain its class ancestors. Paths never cross ontology boundaries.

Examples:

- Native roots: `/api/v2/ontologies/ecto/classes?hasDirectParents=false&isDefiningOntology=true&includeObsoleteEntities=false&treeContext=true`
- Native children: `/api/v2/ontologies/ecto/classes/{doubleEncodedIri}/hierarchicalChildren?includeImportedEntities=false&includeObsoleteEntities=false&treeContext=true`
- Selected subset: add `subsetTree={subsetIri}` to either request. Multiple IRIs are comma separated; the member sets are unioned and deduplicated.

The option is executed by class direct/hierarchical children, individual
hierarchical children, class individuals and property children routes, as well as
class/individual/property list routes. Property hierarchy routes preserve the
historical `includeObsoleteEntities=true` default when omitted; explicitly passing
`false` filters obsolete members, while tree context retains required connectors.
Property child `searchQuery` filters both page and total using literal,
case-insensitive label containment (blank means unfiltered; `%` and `_` are literal).

The frontend uses one context option across root, expansion and paginated child
requests. For Classes and Individuals, selected ancestry uses the additive
`/ontologies/{onto}/entities/{iri}/treeAncestors` route. It reuses complete mixed
reachability across direct/rdf:type and hierarchical edges, returns class and
individual intermediate nodes, and excludes the selected IRI itself. Results are
IRI-deduplicated (class wins punning), ordered by IRI and paged; the frontend
exhausts every page. Selected/specified-root context includes hidden imported and
obsolete connectors and is retained when no preferred root is on that path.
Ordinary public `/ancestors` and `/hierarchicalAncestors` semantics are unchanged. Optional branches still use eligible-member
selection. Root/child context does not mean imported members are shown as eligible:
a branch with only hidden members disappears unless it is needed by another
eligible member in the same selected subset set.

Descendant badges use `/entities?facetFields=treeAncestor` with ordinary native,
obsolete and direct `subset` member filters, without `treeContext`. They count
eligible members and exclude connectors. Direct-child page totals use context so
that pagination agrees with the rows being displayed.

Root and child queries first check candidates against eligible members and their
indexed ancestry. In mixed ontologies, unresolved candidates can also be matched
through a recursive closure. Selected ancestry uses `treeReachability` for the
selected IRI and count facets use its per-member mode. Tree queries share the
same eligible-member filters across roots and children.

Classes and Individuals count, expansion and table search all use
`/classes/{iri}/treeChildren`. The parent IRI may name a class or individual.
The default `memberType=all` unions direct/hierarchical classes and rdf:type/hierarchical
individuals, with class-first punning. `memberType=individual` uses only the two
individual routes and individual seed members, retaining individual identity even
for punned IRIs. Both modes deduplicate by IRI before search, count and pagination,
using stable type, case-insensitive label and IRI ordering. The legacy
`/classes/{iri}/individuals` endpoint remains rdf:type-only.

Compact expansion requests can set `view=tree&maxInlineChildren=1000` on
`treeChildren` and property `children` routes. The exact filtered total is still
returned. When it exceeds 1,000, the response omits inline rows and the frontend
opens the searchable, paginated table below any required ancestry. At exactly
1,000, the frontend loads all inline rows, even when the server caps page size.
The table requests its own pages without the inline threshold. If the API
caps the requested table size, the frontend combines the server pages
covering that table page to preserve its size and position.

The browser and embedded widget share Headless Tree for expansion, focus
and keyboard navigation. OLS supplies path-specific item IDs, source badges,
imported and obsolete context, counts, relation labels and child tables. The branch shows
the required path to the selected term above its table when reopened.

A node placed under its parent by a configured hierarchical property, rather
than by subclass or rdf:type, names that relation. The dataload reads every
hierarchical property as child → parent and records it on the reified
`hierarchicalParent` as `childRelationToParent`, with `parentRelationToChild`
when the ontology declares an `owl:inverseOf` (in either direction). With an
inverse the label reads down from the parent and precedes the node
(`↑ has part`); without one it reads up and follows it (`part of ↑`). The
tooltip spells out the statement. `view=tree` keeps the labels of those
relations in `linkedEntities`. Wide-branch tables add a Relation column, and
the Show relations option (on by default; not offered for properties) hides both.

Subset definition identity is independent of currently eligible member counts.
A selected imported-only or obsolete-only subset remains checked with count zero
when visibility hides its last member; the tree is explicitly empty. Restoring
visibility restores its members, and manually unchecking the filter can broaden
the tree. Selections reset on ontology/type/API scope changes or a successfully
loaded definition set that no longer contains them; failures and stale responses
cannot clear them.
