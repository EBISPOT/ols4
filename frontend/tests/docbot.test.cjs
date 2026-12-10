// Build first: npm run build && npm run test:docbot
// As with scoped-entity-pagination.e2e.cjs, PLAYWRIGHT_MODULE and CHROMIUM_PATH
// can point to an external Playwright installation and browser.
const assert = require("node:assert/strict");
const { readFile } = require("node:fs/promises");
const { join } = require("node:path");
const { before, after, test } = require("node:test");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

const ols = "https://ols.test";
const host = "https://comparison.test";
const sdk = "https://docbot-64c680.gitdocs.ebi.ac.uk";
const backend = "https://www.ebi.ac.uk/docbot/api";
const backendUrl = new URL(backend);

function isDocbotUrl(url) {
  return url.origin === sdk || (
    url.origin === backendUrl.origin && (
      url.pathname === backendUrl.pathname ||
      url.pathname.startsWith(backendUrl.pathname + "/")
    )
  );
}

const termPath = "/ols4/ontologies/test/classes/TEST_1";
const term = {
  iri: "TEST_1", ontologyId: "test", type: ["class"], label: ["Example term"],
  isDefiningOntology: true, shortForm: "TEST_1",
  "http://www.w3.org/2000/01/rdf-schema#subClassOf": ["TEST_2"],
  linkedEntities: { TEST_2: { iri: "TEST_2", label: ["Parent term"], type: ["class"],
    definedBy: ["test"], hasLocalDefinition: true } },
};
const emptyPage = { elements: [], page: 0, totalPages: 0, totalElements: 0 };

// Controlled SDK: exercise the actual OLS bootstrap, with observable widget state
// and a backend request, without relying on the remote service being available.
const sdkBody = `customElements.define('docbot-modal', class extends HTMLElement {
  connectedCallback() {
    this.innerHTML = '<label>Conversation<input aria-label="Conversation"></label>';
    fetch(this.getAttribute('backendurl') + '/session').then(() => {
      this.dataset.ready = 'true';
    });
  }
});`;

let browser;
let index;
before(async () => {
  // Use the build's deployment template, including the real bootstrap and bundle,
  // under a non-root path just like production OLS.
  index = (await readFile(join(__dirname, "../dist/index.html.template"), "utf8"))
    .replaceAll("__OLS_PUBLIC_URL__", "/ols4/");
  browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
});
after(async () => { await browser?.close(); });

async function setup(t) {
  const context = await browser.newContext();
  context.setDefaultTimeout(10000);
  t.after(() => context.close());
  const requests = [];
  const errors = [];
  context.on("request", request => {
    if (isDocbotUrl(new URL(request.url()))) {
      requests.push({ url: request.url(), frame: request.frame() });
    }
  });
  context.on("page", page => page.on("pageerror", error => errors.push(error.message)));
  await context.route("**/*", async route => {
    const url = new URL(route.request().url());
    if (url.href === sdk + "/Chatbot-Modal.web.js") {
      return route.fulfill({ contentType: "text/javascript", body: sdkBody,
        headers: { "access-control-allow-origin": "*" } });
    }
    if (url.origin === sdk) return route.fulfill({ contentType: "text/css", body: "" });
    if (isDocbotUrl(url)) return route.fulfill({ json: {},
      headers: { "access-control-allow-origin": "*" } });
    if (url.origin === host) {
      const count = Number(url.searchParams.get("frames"));
      return route.fulfill({ contentType: "text/html", body: `<!doctype html>
        <docbot-modal backendurl="${backend}" selectedteam="ontology_tools" enableselector="false"></docbot-modal>
        <script type="module" src="${sdk}/Chatbot-Modal.web.js"></script>
        ${Array.from({ length: count }, (_, i) => `<iframe name="term-${i}" src="${ols}${termPath}"></iframe>`).join("")}
        <a href="${ols}${termPath}" target="_blank">Open term in OLS</a>` });
    }
    if (url.origin !== ols) return route.abort();
    const path = url.pathname.replace(/^\/ols4\//, "");
    if (path === "runtime-config.js") {
      return route.fulfill({ contentType: "text/javascript", body:
        `window.__OLS_RUNTIME_CONFIG__ = ${JSON.stringify({ PUBLIC_URL: "/ols4/", REACT_APP_APIURL: ols + "/ols4/" })}` });
    }
    if (path.startsWith("api/")) {
      const json = path === "api/v2/ontologies/test"
        ? { ontologyId: "test", type: ["ontology"], label: ["Test ontology"], languages: ["en"] }
        : /^api\/v2\/ontologies\/test\/(classes|entities)\/TEST_1$/.test(path)
          ? term : /^api\/v2\/ontologies\/test\/(classes|entities)\/TEST_2$/.test(path)
            ? { ...term, iri: "TEST_2", shortForm: "TEST_2", label: ["Parent term"] }
            : path === "api/v2/llm_models" ? []
            : path.endsWith("entityFacets") ? {} : emptyPage;
      return route.fulfill({ json });
    }
    if (route.request().resourceType() === "document") {
      return route.fulfill({ contentType: "text/html", body: index });
    }
    return route.fulfill({ path: join(__dirname, "../dist", path) });
  });
  return { context, requests, errors };
}

async function termRendered(frame) {
  await frame.getByText("Example term", { exact: true }).first().waitFor();
}

async function navigateAndBack(frame) {
  // A real React Router link, followed by browser history, must keep the document.
  await frame.evaluate(() => { window.originalDocument = document; });
  await frame.getByRole("link", { name: "Parent term", exact: true }).click();
  await frame.waitForURL("**/classes/TEST_2?lang=en");
  await frame.locator("main .text-2xl").filter({ hasText: "Parent term" }).waitFor();
  await frame.evaluate(() => history.back());
  await frame.waitForURL("**" + termPath);
  await termRendered(frame);
  assert.equal(await frame.evaluate(() => document === window.originalDocument), true);
}

async function assertWidget(frame) {
  await frame.locator('docbot-modal[data-ready="true"]').waitFor();
  assert.equal(await frame.locator("docbot-modal").count(), 1);
  assert.deepEqual(await frame.locator("docbot-modal").evaluate(el => ({
    team: el.getAttribute("selectedteam"), backend: el.getAttribute("backendurl"),
    selector: el.getAttribute("enableselector"), outsideReact: !document.querySelector("#root").contains(el),
  })), { team: "ontology_tools", backend, selector: "false", outsideReact: true });
}

test("DocBot URL matching requires exact origins and backend path boundaries", () => {
  for (const url of [sdk + "/Chatbot-Modal.web.js", sdk + "/dist/Chatbot-Modal.css",
    backend, backend + "?team=ontology_tools", backend + "/session"]) {
    assert.equal(isDocbotUrl(new URL(url)), true, url);
  }
  for (const url of [sdk + ".example.com/widget.js", sdk + "@example.com/widget.js",
    "https://www.ebi.ac.uk.example.com/docbot/api/session", backend + "-other/session",
    "https://www.ebi.ac.uk/other/api", "http://www.ebi.ac.uk/docbot/api/session"]) {
    assert.equal(isDocbotUrl(new URL(url)), false, url);
  }
});

test("top-level OLS retains one configured DocBot and conversation across React navigation", async t => {
  const { context, requests, errors } = await setup(t);
  const page = await context.newPage();
  await page.goto(ols + termPath);
  await termRendered(page);
  await assertWidget(page);
  await page.getByRole("textbox", { name: "Conversation" }).fill("Keep this conversation");
  await page.evaluate(() => { window.originalDocbot = document.querySelector("docbot-modal"); });
  await navigateAndBack(page);
  await assertWidget(page);
  assert.equal(await page.evaluate(() => window.originalDocbot === document.querySelector("docbot-modal")), true);
  assert.equal(await page.getByRole("textbox", { name: "Conversation" }).inputValue(), "Keep this conversation");
  assert.deepEqual(requests.map(r => r.url).sort(), [
    sdk + "/Chatbot-Modal.web.js", sdk + "/dist/Chatbot-Modal.css", backend + "/session",
  ].sort());
  assert.deepEqual(errors, []);
});

for (const count of [1, 2]) {
  test(`${count} cross-origin OLS frame(s) load no DocBot, including navigation and reload`, async t => {
    const { context, requests, errors } = await setup(t);
    const page = await context.newPage();
    await page.goto(`${host}/?frames=${count}`);
    await page.locator('docbot-modal[data-ready="true"]').waitFor();
    for (let i = 0; i < count; i++) {
      const frame = page.frame({ name: `term-${i}` });
      await termRendered(frame);
      assert.equal(await frame.evaluate(() => window.self === window.top), false);
      await navigateAndBack(frame);
      await frame.goto(ols + termPath);
      await termRendered(frame);
      assert.equal(await frame.locator("docbot-modal").count(), 0);
      assert.equal(await frame.locator(`script[src^="${sdk}"], link[href^="${sdk}"]`).count(), 0);
    }
    assert.equal(await page.locator("docbot-modal").count(), 1, "Only the parent widget remains");
    assert.deepEqual(requests.filter(r => r.frame !== page.mainFrame()), []);

    const [tab] = await Promise.all([
      context.waitForEvent("page"), page.getByRole("link", { name: "Open term in OLS" }).click(),
    ]);
    await termRendered(tab);
    await assertWidget(tab);
    assert.deepEqual(errors, []);
  });
}
