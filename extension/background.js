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

// 1 bis. Alléger l'image avant l'envoi : l'envoi vers le serveur est souvent le plus lent
// (connexion des lecteurs). Mêmes dimensions → les bulles restent au même endroit ;
// l'image affichée sur le site n'est pas touchée.
const ALLEGER_DES = 200 * 1024;   // en dessous, on envoie tel quel
const QUALITE_JPEG = 0.85;        // largement assez pour lire les lettres
const COTE_CANEVAS_MAX = 32767;   // limite de Chrome pour un canevas

async function alleger(blob) {
  if (blob.size <= ALLEGER_DES) return blob;
  let bitmap;
  try {
    bitmap = await createImageBitmap(blob);
  } catch {
    return blob; // format que Chrome ne sait pas décoder : le serveur se débrouillera
  }
  try {
    const { width: l, height: h } = bitmap;
    if (!l || !h || l > COTE_CANEVAS_MAX || h > COTE_CANEVAS_MAX) return blob;
    const toile = new OffscreenCanvas(l, h);
    const ctx = toile.getContext("2d");
    ctx.fillStyle = "#fff"; // fond blanc sous la transparence (le JPEG n'en a pas)
    ctx.fillRect(0, 0, l, h);
    ctx.drawImage(bitmap, 0, 0);
    const jpeg = await toile.convertToBlob({ type: "image/jpeg", quality: QUALITE_JPEG });
    return jpeg.size < blob.size ? jpeg : blob;
  } catch {
    return blob; // mémoire insuffisante, etc. : on envoie l'original
  } finally {
    bitmap.close();
  }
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
    form.append("image", await alleger(blob), "image");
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

// ------------------------------------------------- jonction entre 2 images
// Texte coupé entre deux images empilées (webtoon découpé) : on colle le bas de
// l'image du haut et le haut de celle du bas, et on lit cette bande.

const BANDE_RATIO = 0.6; // hauteur de chaque moitié de bande = 0,6 × largeur

async function bitmapDe(src) {
  const r = await fetchDelai(src, { credentials: "include", cache: "force-cache" }, 15000);
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return createImageBitmap(await r.blob());
}

async function jonctionUneFois(srcHaut, srcBas) {
  const reglages = await MT.reglages();
  const [a, b] = await Promise.all([bitmapDe(srcHaut), bitmapDe(srcBas)]);
  const W = a.width;
  const hautH = a.height; // lus avant close(), qui remet les dimensions à 0
  const basW = b.width;
  const basH = b.height;
  const echelle = W / b.width; // l'image du bas est mise à la largeur de celle du haut
  const bande = Math.round(BANDE_RATIO * W);
  const hA = Math.min(a.height, bande);
  const hB = Math.min(Math.round(b.height * echelle), bande);
  const toile = new OffscreenCanvas(W, hA + hB);
  const ctx = toile.getContext("2d");
  ctx.drawImage(a, 0, a.height - hA, W, hA, 0, 0, W, hA);
  ctx.drawImage(b, 0, 0, b.width, hB / echelle, 0, hA, W, hB);
  a.close();
  b.close();
  const form = new FormData();
  form.append("image", await toile.convertToBlob({ type: "image/jpeg", quality: QUALITE_JPEG }), "jonction.jpg");
  const res = await appelServeur(reglages, "/ocr", { method: "POST", body: form });
  // On ne garde que les bulles qui traversent la ligne de coupe, en coordonnées de l'image du haut
  const decalage = hautH - hA;
  const blocs = (res.blocks || [])
    .filter((bl) => bl.y < hA - 2 && bl.y + bl.h > hA + 2)
    .map((bl) => ({ ...bl, y: bl.y + decalage }));
  return { blocks: blocs, hautW: W, hautH, basW, basH };
}

async function jonction(srcHaut, srcBas) {
  const cle = "ocr:jonction:" + (await sha1(srcHaut + "|" + srcBas));
  const deja = (await chrome.storage.local.get(cle))[cle];
  if (deja) return { ...deja.r, cache: true };
  if (enCours.has(cle)) return enCours.get(cle);
  const promesse = avecPlace(() => jonctionUneFois(srcHaut, srcBas)).then(async (res) => {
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
// réglée dans le popup (host_permissions : pas de blocage CORS), sinon via le serveur.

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
  if (r.status === 403) throw new Error("Clé DeepL perso refusée (vérifie-la dans le popup)");
  if (r.status === 456) throw new Error("Quota DeepL du mois épuisé (clé perso)");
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
  const resultat = [];
  for (let i = 0; i < textes.length; i += 50) { // 50 textes max par appel DeepL
    const morceau = textes.slice(i, i + 50);
    if (reglages.cleDeepl) {
      resultat.push(...(await deeplDirect(reglages.cleDeepl, morceau)));
      continue;
    }
    const res = await appelServeur(reglages, "/translate", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ texts: morceau, target: "fr" }),
    });
    resultat.push(...res.translations);
  }
  return resultat;
}

// Pour tester depuis la console du service worker : await ocrImage("https://…/image.jpg")
self.ocrImage = ocrImage;

chrome.runtime.onMessage.addListener((msg, envoyeur, repondre) => {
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
