// Service worker : file d'attente, cache 24 h, DeepL. La lecture des images (OCR) se fait
// dans le document hors écran (offscreen.js), sans serveur.
importScripts("commun.js");

const MAX_SIMULTANES = 4;
const DELAI_REESSAI = 2000;

// ------------------------------------------------- limite à 4 appels à la fois

let actifs = 0;
const attente = [];

async function avecPlace(tache) {
  if (actifs >= MAX_SIMULTANES) await new Promise((ok) => attente.push(ok));
  actifs++;
  try {
    return await tache();
  } finally {
    actifs--;
    attente.shift()?.();
  }
}

// ------------------------------------------------------------- utilitaires

class ErreurOCR extends Error {
  constructor(message, definitive = false) {
    super(message);
    this.definitive = definitive; // inutile de réessayer (ex. image introuvable)
  }
}

async function sha1(texte) {
  const octets = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(texte));
  return [...new Uint8Array(octets)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function cleCache(src) {
  // Les data: URL peuvent faire des Mo : on les remplace par leur empreinte
  return "ocr:" + (src.startsWith("data:") ? "data:" + (await sha1(src)) : src);
}

function attendre(ms) {
  return new Promise((ok) => setTimeout(ok, ms));
}

async function fetchDelai(url, options = {}, ms = 30000) {
  const ctrl = new AbortController();
  const minuteur = setTimeout(() => ctrl.abort(), ms);
  try {
    return await fetch(url, { ...options, signal: ctrl.signal });
  } finally {
    clearTimeout(minuteur);
  }
}

// ------------------------------------------------- moteur OCR (hors écran)
// Les Workers OCR ne peuvent pas vivre dans un service worker : ils tournent dans un
// document hors écran, créé dès qu'une page d'un site activé s'ouvre (préchauffage) ou à la
// première image, puis gardé. Le réglage « carte graphique » passe dans son adresse (?gpu=1).

let creation = null;

async function documentExiste() {
  const existants = await chrome.runtime.getContexts({ contextTypes: ["OFFSCREEN_DOCUMENT"] });
  return existants.length > 0;
}

async function documentHorsEcran() {
  if (creation) return creation;
  if (await documentExiste()) return;
  creation = (async () => {
    const { carteGraphique } = await MT.reglages();
    await chrome.offscreen.createDocument({
      url: carteGraphique ? "offscreen.html?gpu=1" : "offscreen.html",
      reasons: ["WORKERS"],
      justification: "Lire le texte des images (OCR) sur l'ordinateur, sans serveur",
    });
  })().finally(() => { creation = null; });
  await creation;
}

// Case « carte graphique » changée (popup) : on ferme le moteur, il repart avec le nouveau
// réglage à la demande suivante. Une image en cours de lecture est relancée (ocrImage réessaie).
async function redemarrerMoteur() {
  if (creation) await creation.catch(() => {});
  if (await documentExiste()) await chrome.offscreen.closeDocument().catch(() => {});
}

async function moteur(message) {
  await documentHorsEcran();
  let rep;
  try {
    rep = await chrome.runtime.sendMessage({ cible: "moteur", ...message });
  } catch (e) {
    throw new ErreurOCR("Moteur OCR injoignable : " + (e.message || e));
  }
  if (!rep) throw new ErreurOCR("Moteur OCR sans réponse");
  if (!rep.ok) throw new ErreurOCR(rep.erreur, rep.definitive);
  return rep.res;
}

// ------------------------------------------------------------ point d'entrée

const enCours = new Map(); // même image demandée deux fois en même temps → un seul appel

async function ocrImage(src) {
  const cle = await cleCache(src);
  const deja = (await chrome.storage.local.get(cle))[cle];
  if (deja) return { ...deja.r, cache: true };
  if (enCours.has(cle)) return enCours.get(cle);

  const promesse = (async () => {
    let derniere;
    for (let essai = 0; essai < 2; essai++) {
      if (essai > 0) await attendre(DELAI_REESSAI);
      try {
        const res = await avecPlace(() => moteur({ type: "ocr", src }));
        if (!res.skipped) await chrome.storage.local.set({ [cle]: { r: res, t: Date.now() } });
        return res;
      } catch (e) {
        derniere = e;
        if (e.definitive) break;
      }
    }
    throw derniere;
  })();
  enCours.set(cle, promesse);
  try {
    return await promesse;
  } finally {
    enCours.delete(cle);
  }
}

// ------------------------------------------------- jonction entre 2 images
// Texte coupé entre deux images empilées (webtoon découpé) : lu dans offscreen.js.

async function jonction(srcHaut, srcBas) {
  const cle = "ocr:jonction:" + (await sha1(srcHaut + "|" + srcBas));
  const deja = (await chrome.storage.local.get(cle))[cle];
  if (deja) return { ...deja.r, cache: true };
  if (enCours.has(cle)) return enCours.get(cle);
  const promesse = avecPlace(() => moteur({ type: "jonction", haut: srcHaut, bas: srcBas })).then(async (res) => {
    await chrome.storage.local.set({ [cle]: { r: res, t: Date.now() } });
    return res;
  });
  enCours.set(cle, promesse);
  try {
    return await promesse;
  } finally {
    enCours.delete(cle);
  }
}

// ------------------------------------------------------ traduction DeepL
// Les traductions Chrome se font dans le content script (l'API Translator
// n'existe pas dans le service worker). DeepL : appel direct avec la clé perso
// réglée dans le popup (host_permissions : pas de blocage CORS). Pas de serveur ici.

async function deeplDirect(cle, textes) {
  let r;
  try {
    r = await fetchDelai(MT.urlDeepl(cle) + "/v2/translate", {
      method: "POST",
      headers: { Authorization: "DeepL-Auth-Key " + cle, "Content-Type": "application/json" },
      body: JSON.stringify({ text: textes, source_lang: "EN", target_lang: "FR" }),
    }, 30000);
  } catch (e) {
    throw new Error(e.name === "AbortError" ? "DeepL : délai dépassé" : "DeepL injoignable");
  }
  if (r.status === 403) throw new Error("Clé DeepL refusée (vérifie-la dans le popup)");
  if (r.status === 456) throw new Error("Quota DeepL du mois épuisé");
  if (r.status === 429) throw new Error("DeepL : trop de requêtes, réessaie plus tard");
  if (!r.ok) throw new Error(`DeepL : erreur ${r.status}`);
  const res = await r.json();
  if (!Array.isArray(res.translations) || res.translations.length !== textes.length) {
    throw new Error("DeepL : réponse incomplète");
  }
  return res.translations.map((t) => t.text);
}

async function traduireDeepL(textes) {
  const reglages = await MT.reglages();
  if (!reglages.cleDeepl) throw new Error("Clé DeepL manquante : mets ta clé dans le popup, ou choisis la traduction Chrome");
  const resultat = [];
  for (let i = 0; i < textes.length; i += 50) { // 50 textes max par appel DeepL
    const morceau = textes.slice(i, i + 50);
    resultat.push(...(await deeplDirect(reglages.cleDeepl, morceau)));
  }
  return resultat;
}

// Pour tester depuis la console du service worker : await ocrImage("https://…/image.jpg")
self.ocrImage = ocrImage;

chrome.runtime.onMessage.addListener((msg, _envoyeur, repondre) => {
  if (msg?.type === "jonction" && typeof msg.haut === "string" && typeof msg.bas === "string") {
    jonction(msg.haut, msg.bas)
      .then((res) => repondre({ ok: true, res }))
      .catch((e) => repondre({ ok: false, erreur: e.message || String(e) }));
    return true;
  }
  if (msg?.type === "traduire" && Array.isArray(msg.textes)) {
    traduireDeepL(msg.textes)
      .then((traductions) => repondre({ ok: true, traductions }))
      .catch((e) => repondre({ ok: false, erreur: e.message || String(e) }));
    return true;
  }
  if (msg?.type === "redemarrer-moteur") {
    redemarrerMoteur().then(() => repondre({ ok: true }));
    return true;
  }
  if (msg?.type === "prechauffer") {
    documentHorsEcran().catch(() => {}); // le moteur démarre à l'ouverture du document
    return false;
  }
  if (msg?.type === "etat-moteur") {
    moteur({ type: "etat" })
      .then((res) => repondre({ ok: true, res }))
      .catch((e) => repondre({ ok: false, erreur: e.message || String(e) }));
    return true;
  }
  if (msg?.type !== "ocr" || typeof msg.src !== "string") return false;
  ocrImage(msg.src)
    .then((res) => repondre({ ok: true, res }))
    .catch((e) => repondre({ ok: false, erreur: e.message || String(e) }));
  return true; // réponse asynchrone
});

// Alt+T : relayé au content script de l'onglet actif
chrome.commands.onCommand.addListener(async (commande) => {
  if (commande !== "basculer") return;
  const [onglet] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (onglet?.id) chrome.tabs.sendMessage(onglet.id, { type: "basculer" }).catch(() => {});
});

// ------------------------------------------------- nettoyage du cache (24 h)
// Résultats d'OCR (ocr:… { r, t: date }) et traductions (tr:… { s, t, d: date }) de plus
// de MT.CACHE_MS : effacés au démarrage du navigateur, à l'installation, puis toutes les heures.

async function purgerCache() {
  const limite = Date.now() - MT.CACHE_MS;
  const tout = await chrome.storage.local.get(null);
  const vieux = Object.keys(tout).filter((k) => {
    if (k.startsWith("ocr:")) return !(tout[k]?.t >= limite);
    if (k.startsWith("tr:")) return !(tout[k]?.d >= limite); // sans date (ancienne version) : effacé
    return false;
  });
  if (vieux.length) await chrome.storage.local.remove(vieux);
  return vieux.length;
}
self.purgerCache = purgerCache; // pour tester depuis la console du service worker

chrome.runtime.onStartup.addListener(() => purgerCache());
chrome.runtime.onInstalled.addListener(() => purgerCache());
// Chrome peut oublier les alarmes au redémarrage : recréée à chaque réveil si besoin
chrome.alarms.get("purge-cache").then((a) => a || chrome.alarms.create("purge-cache", { periodInMinutes: 60 }));
chrome.alarms.onAlarm.addListener((a) => {
  if (a.name === "purge-cache") purgerCache();
});
