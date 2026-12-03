import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, test } from "node:test";
import { fileURLToPath, pathToFileURL } from "node:url";
import { build } from "esbuild";

const testDir = await mkdtemp(join(tmpdir(), "ols-property-definition-"));
after(() => rm(testDir, { recursive: true, force: true }));
const bundlePath = join(testDir, "property-definition.cjs");
await build({
  entryPoints: [fileURLToPath(new URL("./property-definition.fixture.tsx", import.meta.url))],
  bundle: true,
  platform: "node",
  format: "cjs",
  jsx: "automatic",
  define: { "process.env.NODE_ENV": '"production"' },
  outfile: bundlePath,
});
const { renderAnnotations, renderRelatedFrom, propertyIri } = (await import(pathToFileURL(bundlePath).href)).default;

test("links annotation headings to the defining ontology and retains the label", () => {
  const html = renderAnnotations(["semapv"]);
  const target = "/ontologies/semapv/properties/" +
    encodeURIComponent(encodeURIComponent(propertyIri)) + "?lang=fr";
  assert.ok(html.includes("cross-species exact match"));
  assert.ok(html.includes(`href="${target}"`));
  assert.ok(html.includes('aria-label="View cross-species exact match in SEMAPV"'));
  assert.ok(html.includes("matching phenotype"));
});

test("retains plain headings without definition metadata", () => {
  const html = renderAnnotations([]);
  assert.ok(html.includes("cross-species exact match"));
  assert.ok(html.includes("matching phenotype"));
  assert.ok(!html.includes("/properties/"));
});


test("links the grouped relationship heading using the current entity metadata", () => {
  const html = renderRelatedFrom();
  const target = "/ontologies/semapv/properties/" +
    encodeURIComponent(encodeURIComponent(propertyIri)) + "?lang=fr";
  assert.ok(html.includes("<i>cross-species exact match</i>"));
  assert.ok(html.includes(`href="${target}"`));
  assert.ok(html.includes("Another phenotype"));
});

test("shows each defining ontology only once", () => {
  const html = renderAnnotations(["semapv", "semapv", "example"]);
  assert.equal((html.match(/aria-label="View cross-species exact match in SEMAPV"/g) || []).length, 1);
  assert.equal((html.match(/aria-label="View cross-species exact match in EXAMPLE"/g) || []).length, 1);
});

test("uses definition metadata available on a later related entity", () => {
  const html = renderRelatedFrom(true);
  const target = "/ontologies/semapv/properties/" +
    encodeURIComponent(encodeURIComponent(propertyIri)) + "?lang=fr";
  assert.ok(html.includes(`href="${target}"`));
  assert.ok(html.includes("Another phenotype"));
  assert.ok(html.includes("Later phenotype"));
});
