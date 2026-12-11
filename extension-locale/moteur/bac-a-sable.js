// Bac à sable : crée les travailleurs OCR et leur distribue les images, un à la fois chacun.
// Les scripts (opencv, clipper, traitement, ocr-travail) arrivent en texte depuis la page parente,
// car une page sandbox n'a pas le droit de lire les fichiers de l'extension elle-même.
// Les inférences demandées par les travailleurs sont relayées à la page parente (inference.js).
"use strict";

let travailleurs = [];
const file = [];
let compteur = 0;

function envoyer(t, message, transfert = []) {
  return new Promise((ok, ko) => {
    const id = ++compteur;
    t.attente.set(id, { ok, ko });
    t.worker.postMessage({ ...message, id }, transfert);
  });
}

function creer(code, init) {
  const url = URL.createObjectURL(new Blob(code, { type: "text/javascript" }));
  const t = { worker: new Worker(url), attente: new Map(), libre: false };
  t.worker.onmessage = ({ data }) => {
    if (data.inference) return relayerInference(t, data);
    const p = t.attente.get(data.id);
    if (!p) return;
    t.attente.delete(data.id);
    data.ok ? p.ok(data.res) : p.ko(new Error(data.erreur));
  };
  t.worker.onerror = (e) => {
    for (const p of t.attente.values()) p.ko(new Error(e.message || "Erreur du moteur OCR"));
    t.attente.clear();
  };
  t.pret = envoyer(t, { type: "demarrer", ...init }).then(() => { t.libre = true; });
  return t;
}

// Inférence : travailleur → ici → page parente → inference.js, puis le chemin inverse
let numeroRelais = 0;
const relais = new Map();

function relayerInference(t, { inference, modele, donnees, dims }) {
  const n = ++numeroRelais;
  relais.set(n, { t, inference });
  window.parent.postMessage({ inference: n, modele, donnees, dims }, "*", [donnees]);
}

function reponseInference({ inference, ok, res, erreur }) {
  const r = relais.get(inference);
  if (!r) return;
  relais.delete(inference);
  r.t.worker.postMessage({ inference: r.inference, ok, res, erreur }, res?.donnees ? [res.donnees] : []);
}

function suivant() {
  for (const t of travailleurs) {
    if (!t.libre || !file.length) continue;
    const tache = file.shift();
    t.libre = false;
    envoyer(t, tache.message, tache.transfert)
      .then(tache.ok, tache.ko)
      .finally(() => { t.libre = true; suivant(); });
  }
}

async function demarrer({ scripts, listeCaracteres, mots, nombre }) {
  const init = { listeCaracteres, mots };
  travailleurs = Array.from({ length: nombre }, () => creer(scripts, init));
  await Promise.all(travailleurs.map((t) => t.pret));
  suivant();
}

function tache(type, message, transfert) {
  return new Promise((ok, ko) => {
    // La finition passe devant : elle termine une image déjà lue au lieu d'en commencer une autre
    const t = { message: { type, ...message }, transfert, ok, ko };
    if (type === "finaliser") file.unshift(t);
    else file.push(t);
    suivant();
  });
}

const COTE_MIN = 200; // comme le serveur : en dessous, ce n'est pas une page

// main.analyser du serveur : OCR (par tranches si webtoon, lues en parallèle) + regroupement en bulles
async function analyser({ largeur, hauteur, pixels }) {
  if (largeur < COTE_MIN || hauteur < COTE_MIN) return { width: largeur, height: hauteur, blocks: [], skipped: true };
  const tout = new Uint8Array(pixels);
  const zones = Traitement.tranches(largeur, hauteur);
  const resultats = await Promise.all(zones.map(([haut, bas]) => {
    const morceau = tout.slice(haut * largeur * 4, bas * largeur * 4).buffer;
    return tache("lignes", { largeur, hauteur: bas - haut, pixels: morceau }, [morceau]);
  }));
  const lignes = zones.length === 1 ? resultats[0]
    : Traitement.fusionnerTranches(zones.map(([haut, bas], i) => [haut, bas, resultats[i]]), hauteur);
  const blocks = await tache("finaliser", { largeur, hauteur, pixels: tout.buffer, lignes }, [tout.buffer]);
  return { width: largeur, height: hauteur, blocks, slices: zones.length };
}

window.addEventListener("message", async ({ data, source }) => {
  if (source !== window.parent) return;
  if (data?.inference) return reponseInference(data);
  if (!data?.id) return;
  const repondre = (contenu) => window.parent.postMessage({ id: data.id, ...contenu }, "*");
  try {
    let res;
    if (data.type === "demarrer") res = await demarrer(data);
    else if (data.type === "analyser") res = await analyser(data);
    else if (data.type === "lignes") res = await tache("lignes", data, [data.pixels]);
    else throw new Error("Message inconnu : " + data.type);
    repondre({ ok: true, res });
  } catch (e) {
    repondre({ ok: false, erreur: e?.message || String(e) });
  }
});
window.parent.postMessage({ pret: true }, "*");
