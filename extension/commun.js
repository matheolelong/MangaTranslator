// Réglages et fonctions partagés (popup, service worker, content script).
/* exported MT */
var MT = (() => {
  const DEFAUTS = {
    serveur: "https://matheolelong.ddns.net:8081/manga",
    token: "",
    moteur: "chrome",          // "chrome" (API Translator intégrée) ou "deepl" (via le serveur)
    police: "Comic Sans MS",
    sites: [],                 // domaines où l'extension est activée
  };

  const POLICES = ["Comic Sans MS", "Arial", "Trebuchet MS", "Verdana", "Segoe UI", "Georgia", "Impact"];

  async function reglages() {
    const r = await chrome.storage.local.get(Object.keys(DEFAUTS));
    return { ...DEFAUTS, ...r };
  }

  function nettoyerUrl(url) {
    return String(url || "").trim().replace(/\/+$/, "");
  }

  // Domaine sans « www. » : un réglage pour www.site.com vaut aussi pour site.com
  function domaine(urlOuHote) {
    try {
      const hote = urlOuHote.includes("://") ? new URL(urlOuHote).hostname : urlOuHote;
      return hote.replace(/^www\./, "").toLowerCase();
    } catch {
      return "";
    }
  }

  return { DEFAUTS, POLICES, reglages, nettoyerUrl, domaine };
})();
