// Document hors écran : reçoit les demandes du service worker (cible « moteur »),
// télécharge l'image comme le faisait l'ancienne extension, et la fait lire par MoteurOCR.
/* global MoteurOCR */
const TAILLE_MAX = 20 * 1024 * 1024;

class ErreurOCR extends Error {
  constructor(message, definitive = false) {
    super(message);
    this.definitive = definitive; // inutile de réessayer
  }
}

async function fetchDelai(url, options = {}, ms = 15000) {
  const ctrl = new AbortController();
  const minuteur = setTimeout(() => ctrl.abort(), ms);
  try {
    return await fetch(url, { ...options, signal: ctrl.signal });
  } finally {
    clearTimeout(minuteur);
  }
}

// Télécharger l'image nous-mêmes (host_permissions : pas de blocage CORS)
async function telechargerImage(src) {
  let r;
  try {
    r = await fetchDelai(src, { credentials: "include", cache: "force-cache" });
  } catch (e) {
    throw new ErreurOCR(e.name === "AbortError" ? "Image : délai dépassé" : "Image impossible à télécharger");
  }
  if (r.status === 404 || r.status === 410) throw new ErreurOCR(`Image introuvable (${r.status})`, true);
  if (!r.ok) throw new ErreurOCR(`Image : le site a répondu ${r.status}`);
  const type = r.headers.get("content-type") || "";
  if (type && !type.startsWith("image/") && !type.startsWith("application/octet-stream")) {
    throw new ErreurOCR(`Ce n'est pas une image (${type})`, true); // ex. page HTML anti-hotlink
  }
  const blob = await r.blob();
  if (blob.size > TAILLE_MAX) throw new ErreurOCR("Image trop lourde (max 20 Mo)", true);
  return blob;
}

async function bitmapDe(src) {
  const blob = await telechargerImage(src);
  try {
    // Pixels tels quels, sans conversion de couleurs (comme le serveur)
    return await createImageBitmap(blob, { colorSpaceConversion: "none", premultiplyAlpha: "none" });
  } catch {
    throw new ErreurOCR("Fichier illisible : ce n'est pas une image", true);
  }
}

async function ocr(src) {
  const bitmap = await bitmapDe(src);
  try {
    return await MoteurOCR.analyser(bitmap);
  } finally {
    bitmap.close();
  }
}

// Jonction entre 2 images : bas de l'image du haut + haut de celle du bas, lus ensemble.
// On ne garde que les bulles qui traversent la ligne de coupe, en coordonnées de l'image du haut.
const BANDE_RATIO = 0.6; // hauteur de chaque moitié de bande = 0,6 × largeur

async function jonction(srcHaut, srcBas) {
  const [a, b] = await Promise.all([bitmapDe(srcHaut), bitmapDe(srcBas)]);
  try {
    const W = a.width;
    const hautH = a.height;
    const echelle = W / b.width; // l'image du bas est mise à la largeur de celle du haut
    const bande = Math.round(BANDE_RATIO * W);
    const hA = Math.min(a.height, bande);
    const hB = Math.min(Math.round(b.height * echelle), bande);
    const toile = new OffscreenCanvas(W, hA + hB);
    const ctx = toile.getContext("2d");
    ctx.drawImage(a, 0, a.height - hA, W, hA, 0, 0, W, hA);
    ctx.drawImage(b, 0, 0, b.width, hB / echelle, 0, hA, W, hB);
    const res = await MoteurOCR.analyser(toile);
    const decalage = hautH - hA;
    const blocs = (res.blocks || [])
      .filter((bl) => bl.y < hA - 2 && bl.y + bl.h > hA + 2)
      .map((bl) => ({ ...bl, y: bl.y + decalage }));
    return { blocks: blocs, hautW: W, hautH, basW: b.width, basH: b.height };
  } finally {
    a.close();
    b.close();
  }
}

async function etat() {
  const debut = performance.now();
  await MoteurOCR.pret();
  return { moteurs: MoteurOCR.nombreMoteurs(), ms: Math.round(performance.now() - debut) };
}

chrome.runtime.onMessage.addListener((msg, _envoyeur, repondre) => {
  if (msg?.cible !== "moteur") return false; // messages des pages pour le service worker
  let tache;
  if (msg.type === "ocr") tache = ocr(msg.src);
  else if (msg.type === "jonction") tache = jonction(msg.haut, msg.bas);
  else if (msg.type === "etat") tache = etat();
  else return false;
  tache
    .then((res) => repondre({ ok: true, res }))
    .catch((e) => repondre({ ok: false, erreur: e.message || String(e), definitive: e.definitive === true }));
  return true;
});

MoteurOCR.pret().catch(() => {}); // démarre les moteurs tout de suite (≈ 2 s)
