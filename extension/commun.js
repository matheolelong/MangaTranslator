// Réglages et fonctions partagés (popup, service worker, content script).
/* exported MT */
var MT = (() => {
  const DEFAUTS = {
    serveur: "https://matheolelong.ddns.net:8081/manga",
    token: "",
    moteur: "chrome",          // "chrome" (API Translator intégrée) ou "deepl"
    cleDeepl: "",              // clé DeepL perso (vide : DeepL passe par le serveur et sa clé)
    police: "Comic Sans MS",
    bullesSeules: false,       // true : ni traduire ni recouvrir les bruitages et les mots du décor
    consentement: false,       // accord donné dans le popup avant d'activer un premier site
    sites: [],                 // domaines où l'extension est activée
  };

  // Texte lu et traductions gardés 24 h dans le cache, puis effacés (background.js)
  const CACHE_MS = 24 * 3600 * 1000;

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

  // Empreinte courte d'un texte (cyrb53), pour les clés du cache des traductions.
  // Pas cryptographique : le texte source est aussi stocké et revérifié à la lecture.
  function empreinte(texte) {
    let h1 = 0xdeadbeef;
    let h2 = 0x41c6ce57;
    for (let i = 0; i < texte.length; i++) {
      const c = texte.charCodeAt(i);
      h1 = Math.imul(h1 ^ c, 2654435761);
      h2 = Math.imul(h2 ^ c, 1597334677);
    }
    h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
    h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
    return (h2 >>> 0).toString(16).padStart(8, "0") + (h1 >>> 0).toString(16).padStart(8, "0");
  }

  // Clé gratuite (se termine par « :fx ») → api-free, sinon API Pro
  function urlDeepl(cle) {
    return /:fx$/.test(cle) ? "https://api-free.deepl.com" : "https://api.deepl.com";
  }

  return { DEFAUTS, CACHE_MS, POLICES, reglages, nettoyerUrl, domaine, empreinte, urlDeepl };
})();
