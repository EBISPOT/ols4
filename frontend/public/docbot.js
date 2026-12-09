// Keep DocBot outside React so client-side navigation preserves its conversation.
// Embedded OLS pages must not load the widget or any of its remote assets.
if (window.self === window.top) {
  const stylesheet = document.createElement("link");
  stylesheet.rel = "stylesheet";
  stylesheet.href = "https://docbot-64c680.gitdocs.ebi.ac.uk/dist/Chatbot-Modal.css";
  document.head.appendChild(stylesheet);

  const modal = document.createElement("docbot-modal");
  modal.setAttribute("selectedteam", "ontology_tools");
  modal.setAttribute("backendurl", "https://www.ebi.ac.uk/docbot/api");
  modal.setAttribute("enableselector", "false");
  document.body.appendChild(modal);

  const script = document.createElement("script");
  script.type = "module";
  script.src = "https://docbot-64c680.gitdocs.ebi.ac.uk/Chatbot-Modal.web.js";
  document.head.appendChild(script);
}
