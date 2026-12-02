import assert from 'node:assert/strict';
import { test } from 'node:test';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { Provider } from 'react-redux';
import { configureStore } from '@reduxjs/toolkit';
import reducer, { setSelectedSubsets, getSubsets, setTreeScope as initializeTreeScope, treePreferencesScopeKey } from '../src/pages/ontologies/ontologiesSlice';
import EntityTree from '../src/pages/ontologies/entities/EntityTree';
import EntityList from '../src/pages/ontologies/entities/EntityList';
import { getDirectChildrenEntities } from '../src/pages/ontologies/ontologiesSlice';
import Ontology from '../src/model/Ontology';
import { StaticRouter } from 'react-router-dom/server';
import { thingFromJsonProperties } from '../src/app/util';
import { getRootEntities, getAncestors, getTreeMemberCounts, getNodeChildren, hideCounts, showCounts, hideImported, hideRelations, showObsolete, setTreeRequestContext } from '../src/pages/ontologies/ontologiesSlice';

// Initialize the same two ownership scopes used by the mounted component.
const setTreeScope = (scopeKey: string, preferredRoots = false) => {
  const preferencesScopeKey = scopeKey.startsWith('[')
    ? treePreferencesScopeKey(...JSON.parse(scopeKey).slice(0, 2) as [string, string]) : scopeKey;
  return initializeTreeScope({ scopeKey, preferencesScopeKey, preferredRoots });
};
const subset = 'http://www.ebi.ac.uk/coho#IHCC_subset';

test('the tree renders typed numeric and boolean labels alongside text labels', () => {
  const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
  const scopeKey = JSON.stringify(['', 'native', 'classes']);
  const requestKey = JSON.stringify([scopeKey, 'en', undefined, '', false, false, true, false, []]);
  const ontology = new Ontology({ ontologyId: 'native', type: ['ontology'], preferredRoot: [] });
  s.dispatch(setTreeScope(scopeKey));
  s.dispatch(setTreeRequestContext({ scopeKey, requestKey }));
  const arg = { ontology, treeScopeKey: scopeKey, requestKey };
  const rootTerms = [42, false, 'Text label'].map((label, index) => thingFromJsonProperties({
    iri: `root-${index}`, label: [label], type: ['class'], ontologyId: 'native',
  }));
  s.dispatch(getRootEntities.pending('roots', arg));
  s.dispatch(getRootEntities.fulfilled({ rootTerms }, 'roots', arg));
  const html = renderToStaticMarkup(<Provider store={s}><EntityTree
    ontology={ontology} entityType="classes" lang="en" onNavigateToEntity={() => {}} onNavigateToOntology={() => {}}
  /></Provider>);
  assert.match(html, />42<\/a>/);
  assert.match(html, />false<\/a>/);
  assert.match(html, />Text label<\/a>/);
});

test('selected obsolete paths outside preferred roots do not overwrite display preferences', () => {
  const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
  const scopeKey = JSON.stringify(['', 'native', 'classes']);
  const ontology = new Ontology({ ontologyId: 'native', type: ['ontology'], preferredRoot: ['preferred'] });
  s.dispatch(setTreeScope(scopeKey, true));
  s.dispatch(hideImported());
  s.dispatch(hideCounts());
  const root = thingFromJsonProperties({ iri: 'outside', label: ['Outside root'], type: ['class'], ontologyId: 'native', isDefiningOntology: true, hasHierarchicalChildren: true });
  for (const obsolete of [true, false]) {
    const selectedEntity = thingFromJsonProperties({ iri: obsolete ? 'old' : 'active', label: [obsolete ? 'Old selected' : 'Active selected'],
      type: ['class'], ontologyId: 'native', isObsolete: obsolete, isDefiningOntology: true, hierarchicalParent: ['outside'] });
    // A term page may remount the tree, even within the same ontology and tab.
    s.dispatch(setTreeScope(scopeKey, true));
    const requestKey = JSON.stringify([scopeKey, 'en', selectedEntity, '', true, obsolete, false, false, []]);
    s.dispatch(setTreeRequestContext({ scopeKey, requestKey }));
    const arg = { ontology, preferredRoots: true, treeScopeKey: scopeKey, requestKey };
    s.dispatch(getAncestors.pending('ancestors', arg));
    s.dispatch(getAncestors.fulfilled([root, selectedEntity], 'ancestors', arg));
    const html = renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
      ontology={ontology} entityType="classes" selectedEntity={selectedEntity} lang="en"
      onNavigateToEntity={() => {}} onNavigateToOntology={() => {}} /></StaticRouter></Provider>);
    assert(html.includes('Outside root') && html.includes(selectedEntity.getName()));
    const obsoleteLabel = html.match(/<label\b[\s\S]*?<\/label>/g)!.find(label => label.includes('Show obsolete terms'))!;
    assert.equal(obsoleteLabel.includes('checked=""'), obsolete);
    const state = s.getState().ontologies;
    assert.equal(state.displayObsolete, false, 'obsolete selection is a local visibility override');
    assert.equal(state.preferredRoots, true);
    assert.equal(state.displayImported, false);
    assert.equal(state.displayCounts, false);
  }
});

for (const props of [{ id: 'efo', type: 'classes' }, { id: 'coho', type: 'individuals' }, { id: 'coho', type: 'classes', apiUrl: 'https://other.test/' }]) {
  test(`initial render hides another scope's subset options: ${JSON.stringify(props)}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
    const treeScopeKey = '["","coho","classes"]';
    s.dispatch(setTreeScope(treeScopeKey));
    s.dispatch(hideImported());
    s.dispatch(hideCounts());
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey: treeScopeKey, requestKey: 'coho' } });
    s.dispatch(setSelectedSubsets([subset]));
    const arg = { treeScopeKey, requestKey: 'coho' };
    s.dispatch(getSubsets.pending('subsets', arg));
    s.dispatch(getSubsets.fulfilled([{ iri: subset, label: 'IHCC leaked option', numMembers: 77 }], 'subsets', arg));
    const html = renderToStaticMarkup(<Provider store={s}><EntityTree
      ontology={new Ontology({ ontologyId: props.id, type: ['ontology'], preferredRoot: [] })}
      entityType={props.type as any} apiUrl={props.apiUrl} lang="en"
      onNavigateToEntity={() => {}} onNavigateToOntology={() => {}}
    /></Provider>);
    assert(!html.includes('IHCC leaked option'));
    const sharesPreferences = props.id === 'coho' && !props.apiUrl;
    for (const label of ['Show imported terms in tree', 'Show counts']) {
      const control = html.match(/<label\b[\s\S]*?<\/label>/g)!.find(value => value.includes(label))!;
      assert.equal(control.includes('checked=""'), !sharesPreferences, `${label} first render ownership`);
    }
  });
}

for (const fixture of [
  { id: 'bfo', iri: 'entity', stored: 34, native: 34 },
  { id: 'efo', iri: 'mixed-origin', stored: 99, native: 7 },
]) {
  for (const selected of [[], [subset, 'another-subset']]) {
    test(`hidden-import badges use native members and respect Show counts: ${fixture.id}, subsets=${selected.length}`, () => {
      const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
      const scopeKey = JSON.stringify(['https://widget.test/', fixture.id, 'classes']);
      const requestKey = JSON.stringify([scopeKey, 'en', undefined, '', false, false, false, false, selected]);
      const ontology = new Ontology({ ontologyId: fixture.id, type: ['ontology'], preferredRoot: [] });
      s.dispatch(setTreeScope(scopeKey));
      s.dispatch(hideImported());
      s.dispatch(setSelectedSubsets(selected));
      s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey, requestKey } });
      const arg = { ontology, ontologyId: fixture.id, entityType: 'classes', treeScopeKey: scopeKey, requestKey };
      const root = thingFromJsonProperties({ iri: fixture.iri, label: [fixture.iri], type: ['class'],
        ontologyId: fixture.id, isDefiningOntology: true, numDescendants: fixture.stored,
        numHierarchicalDescendants: fixture.stored, hasChildren: true });
      s.dispatch(getRootEntities.pending('roots', arg));
      s.dispatch(getRootEntities.fulfilled({ rootTerms: [root] }, 'roots', arg));
      const render = () => renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
        ontology={ontology} entityType="classes" apiUrl="https://widget.test/" lang="en"
        onNavigateToEntity={() => {}} onNavigateToOntology={() => {}}
      /></StaticRouter></Provider>);
      s.dispatch(getTreeMemberCounts.pending('counts', arg));
      const loadingHtml = render();
      s.dispatch(getTreeMemberCounts.fulfilled({ [fixture.iri]: fixture.native }, 'counts', arg));
      assert(render().includes(` (${fixture.native})`));
      assert(loadingHtml.includes('Descendant count loading'));
      assert(!loadingHtml.includes(` (${fixture.stored})`));
      assert(!render().includes('Descendant count loading'));
      if (fixture.stored !== fixture.native) assert(!render().includes(` (${fixture.stored})`));
      s.dispatch(hideCounts());
      assert(!render().includes(` (${fixture.native})`));
      s.dispatch(showCounts());
      assert(render().includes(` (${fixture.native})`));
    });
  }
}

test('ordinary imports-visible badges retain BFO totals and obsolete-mode restrictions', () => {
  const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
  const scopeKey = JSON.stringify(['', 'bfo', 'classes']);
  const ontology = new Ontology({ ontologyId: 'bfo', type: ['ontology'], preferredRoot: [] });
  s.dispatch(setTreeScope(scopeKey));
  const loadRoots = (obsolete: boolean) => {
    const requestKey = JSON.stringify([scopeKey, 'en', undefined, '', false, obsolete, true, false, []]);
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey, requestKey } });
    const arg = { ontology, treeScopeKey: scopeKey, requestKey };
    s.dispatch(getRootEntities.pending('roots', arg));
    s.dispatch(getRootEntities.fulfilled({ rootTerms: [thingFromJsonProperties({ iri: 'entity', label: ['entity'],
      type: ['class'], ontologyId: 'bfo', isDefiningOntology: true, numDescendants: 34, numHierarchicalDescendants: 34 })] }, 'roots', arg));
    s.dispatch(getTreeMemberCounts.pending('counts', arg));
    s.dispatch(getTreeMemberCounts.fulfilled({ entity: 34 }, 'counts', arg));
  };
  const render = () => renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
    ontology={ontology} entityType="classes" lang="en" onNavigateToEntity={() => {}} onNavigateToOntology={() => {}}
  /></StaticRouter></Provider>);
  loadRoots(false);
  assert(render().includes(' (34)'));
  s.dispatch(hideCounts());
  assert(!render().includes(' (34)'));
  s.dispatch(showCounts());
  assert(render().includes(' (34)'));
  s.dispatch(showObsolete());
  loadRoots(true);
  assert(!render().includes(' (34)'));
});

test('the tree names each relation to the parent, read down from it when the ontology declares the inverse, unless relations are hidden', () => {
  const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
  const scopeKey = JSON.stringify(['', 'native', 'classes']);
  const ontology = new Ontology({ ontologyId: 'native', type: ['ontology'], preferredRoot: [] });
  s.dispatch(setTreeScope(scopeKey));
  const OBO = 'http://purl.obolibrary.org/obo/', COHO = 'http://www.ebi.ac.uk/coho/';
  // What view=tree keeps of linkedEntities: the labels of the relations on the parent links
  const linkedEntities = Object.fromEntries(Object.entries({
    [OBO + 'BFO_0000050']: 'part of', [OBO + 'BFO_0000051']: 'has part',
    [COHO + 'has_patients_with']: 'has_patients_with', [COHO + 'isCohortOf']: 'isCohortOf', [COHO + 'hasCohort']: 'hasCohort',
  }).map(([iri, label]) => [iri, { label: [label] }]));
  const under = (...axioms: object[]) => [{ type: ['reification'], value: 'Whole', axioms }];
  const term = (iri: string, props: object = {}) => thingFromJsonProperties({
    iri, label: [iri], type: ['class'], ontologyId: 'native', isDefiningOntology: true, linkedEntities, ...props });
  const selectedEntity = term('Cohort', { type: ['individual'],
    hierarchicalParent: under({ childRelationToParent: COHO + 'has_patients_with' }) });
  const entities = [
    term('Whole', { hasHierarchicalChildren: true }),
    term('Subclass', { directParent: ['Whole'], hierarchicalParent: ['Whole'] }),
    term('Part', { hierarchicalParent: under({ childRelationToParent: OBO + 'BFO_0000050', parentRelationToChild: OBO + 'BFO_0000051' }) }),
    selectedEntity,
    // Two relations to one parent, only the second with an inverse
    term('Member', { type: ['individual'], hierarchicalParent: under({ childRelationToParent: COHO + 'has_patients_with' },
      { childRelationToParent: COHO + 'isCohortOf', parentRelationToChild: COHO + 'hasCohort' }) }),
    term('Unlabelled', { linkedEntities: {}, hierarchicalParent: under({ childRelationToParent: 'https://example.org/relations#locatedNear' }) }),
  ];
  const requestKey = JSON.stringify([scopeKey, 'en', selectedEntity, '', false, false, true, false, []]);
  s.dispatch(setTreeRequestContext({ scopeKey, requestKey }));
  const arg = { ontology, preferredRoots: false, treeScopeKey: scopeKey, requestKey };
  s.dispatch(getAncestors.pending('ancestors', arg));
  s.dispatch(getAncestors.fulfilled(entities, 'ancestors', arg));

  const member = s.getState().ontologies.nodeChildren['Whole'].find((node: any) => node.iri === 'Member');
  assert.deepEqual(member.relations, [
    { childRelationToParent: COHO + 'has_patients_with', parentRelationToChild: null },
    { childRelationToParent: COHO + 'isCohortOf', parentRelationToChild: COHO + 'hasCohort' },
  ]);
  // The first relation's summary is not paired with the second relation's inverse
  assert.equal(member.childRelationToParent, COHO + 'has_patients_with');
  assert.equal(member.parentRelationToChild, null);

  const render = (entityType: 'classes' | 'properties' = 'classes') => renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
    ontology={ontology} entityType={entityType} selectedEntity={selectedEntity} lang="en"
    onNavigateToEntity={() => {}} onNavigateToOntology={() => {}} /></StaticRouter></Provider>);
  const showRelations = (markup: string) => markup.match(/<label\b[\s\S]*?<\/label>/g)!.find(label => label.includes('Show relations'));
  const html = render();
  assert(showRelations(html)!.includes('checked=""'), 'Show relations is ticked by default');
  const down = (parent: string, label: string, child: string) => new RegExp(`<span class="ols-tree-relation-label" title="${parent} ${label} ${child}"><span aria-hidden="true">↑ </span>${label}</span>(<span[^>]*>[^<]*</span>)*<span><a [^>]*>${child}</a>`);
  const up = (child: string, label: string, parent: string) => new RegExp(`<a [^>]*>${child}</a></span>(<span[^>]*>.*?</span>)*<span class="ols-tree-relation-label" title="${child} ${label} ${parent}">${label}<span aria-hidden="true"> ↑</span></span>`);
  assert.match(html, down('Whole', 'has part', 'Part'));
  assert.match(html, up('Cohort', 'has_patients_with', 'Whole'));
  assert.match(html, down('Whole', 'hasCohort', 'Member'));
  assert.match(html, up('Member', 'has_patients_with', 'Whole'));
  // A relation OLS has no label for is named by its IRI's local name
  assert.match(html, up('Unlabelled', 'locatedNear', 'Whole'));
  assert.equal((html.match(/class="ols-tree-relation-label"/g) || []).length, 5, 'a subclass has no relation label');
  assert(!html.includes('part.svg') && !html.includes('alt="Instance of"'));

  s.dispatch(hideRelations());
  const hidden = render();
  assert(!showRelations(hidden)!.includes('checked=""'));
  assert(!hidden.includes('ols-tree-relation-label'));
  for (const child of ['Part', 'Cohort', 'Member', 'Unlabelled']) assert.match(hidden, new RegExp(`<a [^>]*>${child}</a>`));
  // A property tree has only subPropertyOf, so it offers no relations to show
  assert.equal(showRelations(render('properties')), undefined);
});

for (const counts of [{ Country: 3, Area: 3 }, {}]) {
  test(`subset badges use selected-member totals only: ${JSON.stringify(counts)}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
    const scopeKey = JSON.stringify(['', 'coho', 'individuals']);
    const requestKey = JSON.stringify([scopeKey, 'en', undefined, '', false, false, true, false, [subset]]);
    const ontology = new Ontology({ ontologyId: 'coho', type: ['ontology'], preferredRoot: [] });
    s.dispatch(setTreeScope(scopeKey));
    s.dispatch(setSelectedSubsets([subset]));
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey, requestKey } });
    const arg = { ontology, ontologyId: 'coho', entityType: 'individuals', treeScopeKey: scopeKey, requestKey };
    const roots = ['Country', 'Area'].map(iri => thingFromJsonProperties({
      iri, label: [iri], type: ['class'], ontologyId: 'coho', isDefiningOntology: true,
      numDescendants: 999, numHierarchicalDescendants: 888, hasIndividuals: true,
    }));
    s.dispatch(getRootEntities.pending('roots', arg));
    s.dispatch(getRootEntities.fulfilled({ rootTerms: roots }, 'roots', arg));
    s.dispatch(getTreeMemberCounts.pending('counts', arg));
    s.dispatch(getTreeMemberCounts.fulfilled(counts, 'counts', arg));
    const branch = { ...arg, entityIri: 'Country', absoluteIdentity: 'Country' };
    s.dispatch(getNodeChildren.pending('children', branch));
    s.dispatch(getNodeChildren.fulfilled({ entityIri: 'Country', absoluteIdentity: 'Country',
      totalElements: 7, children: [] }, 'children', branch));
    const render = () => renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
      ontology={ontology} entityType="individuals" lang="en"
      onNavigateToEntity={() => {}} onNavigateToOntology={() => {}}
    /></StaticRouter></Provider>);
    const html = render();
    assert(html.includes('Country') && html.includes('Area'));
    assert.equal((html.match(/ \(3\)/g) || []).length, 'Country' in counts ? 2 : 0);
    for (const wrong of [' (999)', ' (888)', ' (7)']) assert(!html.includes(wrong));
    s.dispatch(hideCounts());
    assert(!render().includes(' (3)'));
  });
}

for (const native of [true, false]) {
  test(`hidden obsolete connectors are visibly identified: native=${native}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
    const treeScopeKey = JSON.stringify(['', 'native', 'classes']);
    const ontology = new Ontology({ ontologyId: 'native', type: ['ontology'], preferredRoot: [] });
    s.dispatch(setTreeScope(treeScopeKey));
    s.dispatch(hideImported());
    const requestKey = JSON.stringify([treeScopeKey, 'en', undefined, '', false, false, false, false, []]);
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey: treeScopeKey, requestKey } });
    const arg = { treeScopeKey, requestKey, entityType: 'classes' };
    const connector = thingFromJsonProperties({ iri: 'K', label: ['Connector'], type: ['class'],
      ontologyId: 'native', isDefiningOntology: native, isObsolete: true });
    s.dispatch(getRootEntities.pending('roots', arg));
    s.dispatch(getRootEntities.fulfilled({ rootTerms: [connector] }, 'roots', arg));
    const html = renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
      ontology={ontology} entityType="classes" lang="en"
      onNavigateToEntity={() => {}} onNavigateToOntology={() => {}} /></StaticRouter></Provider>);
    assert(html.includes('(obsolete ancestry context)'));
    assert(!html.includes('(imported ancestry context)'));
    const connectorLink = html.match(/<a [^>]*>Connector<\/a>/)?.[0] || '';
    assert(connectorLink.includes(native ? 'class="link-default"' : 'class="link-default imported-tree-link"'));
  });
}

for (const imports of [true, false]) {
  test(`ordinary badges exclude obsolete context members: imports=${imports}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
    const scopeKey = JSON.stringify(['', 'native', 'classes']);
    const ontology = new Ontology({ ontologyId: 'native', type: ['ontology'], preferredRoot: [] });
    s.dispatch(setTreeScope(scopeKey));
    if (!imports) s.dispatch(hideImported());
    const requestKey = JSON.stringify([scopeKey, 'en', undefined, '', false, false, imports, false, []]);
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey, requestKey } });
    const arg = { ontology, treeScopeKey: scopeKey, requestKey };
    s.dispatch(getRootEntities.pending('roots', arg));
    s.dispatch(getRootEntities.fulfilled({ rootTerms: [thingFromJsonProperties({ iri: 'R', label: ['Imported root R'],
      type: ['class'], ontologyId: 'native', isDefiningOntology: false,
      numDescendants: 6, numHierarchicalDescendants: 6, hasChildren: true })] }, 'roots', arg));
    const render = () => renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityTree
      ontology={ontology} entityType="classes" lang="en" onNavigateToEntity={() => {}} onNavigateToOntology={() => {}}
    /></StaticRouter></Provider>);
    s.dispatch(getTreeMemberCounts.pending('counts', arg));
    const loadingHtml = render();
    assert(loadingHtml.includes('Descendant count loading'));
    assert(!loadingHtml.includes(' (6)'));
    assert.match(loadingHtml, /<label [^>]*title="When unchecked, imported terms are hidden[^"]*"/);
    s.dispatch(getTreeMemberCounts.fulfilled(imports ? { R: 5, D: 2, K: 2 } : { R: 3, D: 1, K: 2 }, 'counts', arg));
    assert(render().includes(imports ? ' (5)' : ' (3)'));
    assert(!render().includes(' (6)'));
    s.dispatch(hideCounts());
    assert(!render().includes(imports ? ' (5)' : ' (3)'));
  });
}


for (const status of ['loading', 'failed', 'empty'] as const) {
  test(`tree request state is accessible and unambiguous: ${status}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
    const scopeKey = JSON.stringify(['', 'native', 'classes']);
    const ontology = new Ontology({ ontologyId: 'native', type: ['ontology'], preferredRoot: [] });
    s.dispatch(setTreeScope(scopeKey));
    const requestKey = JSON.stringify([scopeKey, 'en', undefined, '', false, false, true, false, []]);
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey, requestKey } });
    const arg = { ontology, treeScopeKey: scopeKey, requestKey };
    s.dispatch(getRootEntities.pending('roots', arg));
    if (status === 'failed') s.dispatch(getRootEntities.rejected(new Error('offline'), 'roots', arg));
    if (status === 'empty') s.dispatch(getRootEntities.fulfilled({ rootTerms: [] }, 'roots', arg));
    const render = () => renderToStaticMarkup(<Provider store={s}><EntityTree ontology={ontology} entityType="classes" lang="en"
      onNavigateToEntity={() => {}} onNavigateToOntology={() => {}} /></Provider>);
    const html = render();
    assert.equal(html.includes('Loading tree'), status === 'loading');
    assert.equal(html.includes('role="alert"'), status === 'failed');
    assert.equal(html.includes('Retry tree'), status === 'failed');
    assert.equal(html.includes('No terms match the current tree settings.'), status === 'empty');
    s.dispatch(getTreeMemberCounts.pending('counts', arg));
    s.dispatch(getTreeMemberCounts.rejected(new Error('counts unavailable'), 'counts', arg));
    assert(render().includes('Unable to load descendant counts.') && render().includes('Retry counts'));
    s.dispatch(hideCounts());
    assert(!render().includes('Retry counts'));
  });
}


for (const status of ['loading', 'failed', 'empty'] as const) {
  test(`embedded table keeps search controls visible during ${status}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
    const treeScopeKey = 'paging';
    const requestKey = 'current';
    s.dispatch(setTreeScope(treeScopeKey));
    s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey: treeScopeKey, requestKey } });
    const arg = { treeScopeKey, requestKey, entityIri: 'A', tableKey: 'A' };
    s.dispatch(getDirectChildrenEntities.pending('table', arg));
    if (status === 'failed') s.dispatch(getDirectChildrenEntities.rejected(new Error('offline'), 'table', arg));
    if (status === 'empty') s.dispatch(getDirectChildrenEntities.fulfilled({ elements: [], totalElements: 0 } as any, 'table', arg));
    const html = renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityList
      ontologyId="paging" entityType="classes" parentEntityIri="A" tableKey="A" treeScopeKey={treeScopeKey} requestKey={requestKey}
    /></StaticRouter></Provider>);
    assert(html.includes('placeholder="Search children..."'));
    assert(!/\shidden(?:=|\s|>)/.test(html), 'search controls must never be inside a hidden request-state wrapper');
    assert(!html.includes('<tbody>'), 'loading, failure and empty statuses replace result rows only');
    assert.equal(html.includes('Loading direct children'), status === 'loading');
    assert.equal(html.includes('Retry direct children'), status === 'failed');
    assert.equal(html.includes('No direct children match the current settings.'), status === 'empty');
  });
}

test('a wide branch table names each row\'s relation to the parent when relations are shown', () => {
  const s = configureStore({ reducer: { ontologies: reducer }, middleware: g => g({ serializableCheck: false }) });
  s.dispatch(setTreeScope('paging'));
  s.dispatch({ type: 'ontologies_set_tree_request_context', payload: { scopeKey: 'paging', requestKey: 'current' } });
  const RO = 'http://purl.obolibrary.org/obo/', COHO = 'http://www.ebi.ac.uk/coho/';
  // Full documents, as the table requests them: linkedEntities labels every IRI they mention
  const linkedEntities = { [RO + 'RO_0001025']: { label: ['located in'] }, [RO + 'RO_0001015']: { label: ['location of'] },
    [COHO + 'has_data_collection_location']: { label: ['has_data_collection_location'] } };
  const row = (iri: string, type: string, axioms: object[]) => thingFromJsonProperties({ iri, label: [iri], type: [type],
    ontologyId: 'coho', linkedEntities, hierarchicalParent: [{ type: ['reification'], value: 'Europe', axioms }] });
  const rows = [
    row('Armenia', 'individual', [{ childRelationToParent: RO + 'RO_0001025', parentRelationToChild: RO + 'RO_0001015' }]),
    row('UK Biobank', 'individual', [{ childRelationToParent: COHO + 'has_data_collection_location' }]),
  ];
  const arg = { treeScopeKey: 'paging', requestKey: 'current', entityIri: 'Europe', tableKey: 'Europe' };
  s.dispatch(getDirectChildrenEntities.pending('table', arg));
  s.dispatch(getDirectChildrenEntities.fulfilled({ elements: rows, totalElements: 2 } as any, 'table', arg));
  const render = (showRelations: boolean) => renderToStaticMarkup(<Provider store={s}><StaticRouter location="/"><EntityList
    ontologyId="coho" entityType="classes" parentEntityIri="Europe" tableKey="Europe" treeScopeKey="paging" requestKey="current"
    showRelations={showRelations} parentTitle="Europe" /></StaticRouter></Provider>);
  const shown = render(true);
  assert(shown.includes('>Relation</td>'));
  assert(shown.includes('title="Europe location of Armenia"><span aria-hidden="true">↑ </span>location of</span>'));
  assert(shown.includes('title="UK Biobank has_data_collection_location Europe">has_data_collection_location<span aria-hidden="true"> ↑</span>'));
  const hidden = render(false);
  assert(!hidden.includes('>Relation</td>') && !hidden.includes('ols-tree-relation-label'));
});

for (const hosted of [false, true]) {
  test(`callback-driven embedded table renders without requiring a Router: hosted=${hosted}`, () => {
    const s = configureStore({ reducer: { ontologies: reducer } });
    const list = <EntityList ontologyId="paging" entityType="classes" parentEntityIri="A"
      onNavigateToEntity={() => {}} />;
    const html = renderToStaticMarkup(<Provider store={s}>{hosted ? <StaticRouter location="/">{list}</StaticRouter> : list}</Provider>);
    assert(html.includes('Search children...'));
  });
}
