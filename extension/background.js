// Service worker : télécharge les images et les envoie au serveur OCR.
importScripts("commun.js");

const MAX_SIMULTANES = 4;
const DELAI_REESSAI = 2000;
const TAILLE_MAX = 20 * 1024 * 1024;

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
    this.definitive = definitive; // inutile de réessayer (ex. token refusé)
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

// ------------------------------------------------------- étapes d'un appel

// 1. Télécharger l'image nous-mêmes (host_permissions : pas de blocage CORS)
async function telechargerImage(src) {
  const r = await fetchDelai(src, { credentials: "include", cache: "force-cache" }, 15000);
  if (r.status === 404 || r.status === 410) throw new ErreurOCR(`Image introuvable (${r.status})`, true);
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  const type = r.headers.get("content-type") || "";
  if (type && !type.startsWith("image/") && !type.startsWith("application/octet-stream")) {
    throw new Error(`pas une image (${type})`); // ex. page HTML anti-hotlink
  }
  const blob = await r.blob();
  if (blob.size > TAILLE_MAX) throw new ErreurOCR("Image trop lourde (max 20 Mo)", true);
  return blob;
}

async function reponseServeur(r) {
  if (r.ok) return r.json();
  let detail = "";
  try {
    detail = (await r.json()).detail || "";
  } catch {}
  if (r.status === 401) throw new ErreurOCR("Token refusé par le serveur (vérifie le popup)", true);
  const definitive = [400, 403, 413, 415].includes(r.status);
  throw new ErreurOCR(`Serveur : ${detail || "erreur " + r.status}`, definitive);
}

async function appelServeur(reglages, chemin, options) {
  if (!reglages.token) throw new ErreurOCR("Token non réglé (ouvre le popup)", true);
  let r;
  try {
    r = await fetchDelai(reglages.serveur + chemin, {
      ...options,
      headers: { ...(options.headers || {}), Authorization: "Bearer " + reglages.token },
    }, 60000);
  } catch (e) {
    throw new ErreurOCR(e.name === "AbortError" ? "Serveur OCR : délai dépassé" : "Serveur OCR injoignable");
  }
  return reponseServeur(r);
}

// 2. Envoyer l'image (multipart), ou à défaut l'URL + Referer pour que le serveur la télécharge
async function ocrUneFois(src, page) {
  const reglages = await MT.reglages();
  let blob = null;
  let raison = "";
  try {
    blob = await telechargerImage(src);
  } catch (e) {
    if (e instanceof ErreurOCR) throw e;
    raison = e.name === "AbortError" ? "délai dépassé" : e.message;
  }
  if (blob) {
    const form = new FormData();
    form.append("image", blob, "image");
    return { ...(await appelServeur(reglages, "/ocr", { method: "POST", body: form })), via: "envoi" };
  }
  if (!/^https?:/.test(src)) throw new ErreurOCR(`Image illisible (${raison})`, true);
  const res = await appelServeur(reglages, "/ocr", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ url: src, referer: page || undefined }),
  });
  return { ...res, via: "url", raison };
}

// ------------------------------------------------------------ point d'entrée

const enCours = new Map(); // même image demandée deux fois en même temps → un seul appel

async function ocrImage(src, page = "") {
  const cle = await cleCache(src);
  const deja = (await chrome.storage.local.get(cle))[cle];
  if (deja) return { ...deja.r, cache: true };
  if (enCours.has(cle)) return enCours.get(cle);

  const promesse = (async () => {
    let derniere;
    for (let essai = 0; essai < 2; essai++) {
      if (essai > 0) await attendre(DELAI_REESSAI);
      try {
        const res = await avecPlace(() => ocrUneFois(src, page));
        const { via, raison, ...aGarder } = res;
        if (!res.skipped) await chrome.storage.local.set({ [cle]: { r: aGarder, t: Date.now() } });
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

// Pour tester depuis la console du service worker : await ocrImage("https://…/image.jpg")
self.ocrImage = ocrImage;

chrome.runtime.onMessage.addListener((msg, envoyeur, repondre) => {
  if (msg?.type !== "ocr" || typeof msg.src !== "string") return false;
  const page = msg.page || envoyeur.tab?.url || "";
  ocrImage(msg.src, page)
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
