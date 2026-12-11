// Travailleur OCR : la même chaîne que RapidOCR 1.4.4 côté serveur (server/moteur.py), en JavaScript.
// Chargé dans un Worker du bac à sable, après opencv.js (cv), clipper.js et traitement.js.
// Les modèles tournent ailleurs (inference.js, plusieurs fils) : on leur envoie les tenseurs préparés.
// Chaque étape reprend le code Python d'origine ; les noms Python sont rappelés en commentaire.
/* global cv, ClipperLib, Traitement */
"use strict";

const REGLAGES = {
  maxCote: 2000,        // Global.max_side_len
  minCote: 30,          // Global.min_side_len
  minHauteur: 30,       // Global.min_height
  ratioLargeur: 8,      // Global.width_height_ratio
  detectionMax: 1280,   // DETECTION_MAX (moteur.py) : détection sur l'image réduite à 1280 px
  seuil: 0.3,           // Det.thresh
  seuilBoite: 0.5,      // box_thresh (passé par moteur.py)
  candidatsMax: 1000,   // Det.max_candidates
  unclip: 2.0,          // UNCLIP (moteur.py)
  tailleMin: 3,         // DBPostProcess.min_size
  hauteurRec: 48,       // Rec.rec_img_shape
  largeurRec: 320,
  lotRec: 6,            // Rec.rec_batch_num
  scoreMin: 0.5,        // SCORE_MIN (moteur.py)
};

let caracteres = null;

// ------------------------------------------------------------ arrondis Python

// round() de Python et np.round : la moitié va au nombre pair (2.5 → 2, 3.5 → 4)
function arrondiPy(x) {
  const r = Math.round(x);
  return Math.abs(x % 1) === 0.5 && r % 2 !== 0 ? r - 1 : r;
}

// int() de Python : vers zéro
const entier = Math.trunc;

// ---------------------------------------------------------------- démarrage

async function opencvPret() {
  if (cv instanceof Promise) self.cv = await cv;
  else if (!cv.Mat) await new Promise((ok) => { cv.onRuntimeInitialized = ok; });
}

async function demarrer({ listeCaracteres, mots }) {
  Traitement.chargerMots(mots);
  await opencvPret();
  // CTCLabelDecode.get_character : « blank » en tête, espace à la fin
  caracteres = ["blank", ...listeCaracteres, " "];
}

// Demande d'inférence, relayée par le bac à sable jusqu'à inference.js
let numeroDemande = 0;
const demandes = new Map();

function inferer(modele, tenseur, dims) {
  return new Promise((ok, ko) => {
    const n = ++numeroDemande;
    demandes.set(n, { ok, ko });
    self.postMessage({ inference: n, modele, donnees: tenseur.buffer, dims }, [tenseur.buffer]);
  });
}

// ------------------------------------------------------- utilitaires opencv

// Libère les Mat même en cas d'erreur
function avecMats(fn) {
  const mats = [];
  const garder = (m) => (mats.push(m), m);
  try {
    return fn(garder);
  } finally {
    for (const m of mats) if (!m.isDeleted()) m.delete();
  }
}

// Mat BGR uint8 → tenseur float32 [1, 3, h, w], (x / 255 - 0,5) / 0,5
function versTenseur(mat, largeurTotale = mat.cols) {
  const { rows: h, cols: w } = mat;
  const d = mat.data;
  const t = new Float32Array(3 * h * largeurTotale); // zéros = bourrage (resize_norm_img)
  const plan = h * largeurTotale;
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const s = (y * w + x) * 3;
      const p = y * largeurTotale + x;
      t[p] = (d[s] / 255 - 0.5) / 0.5;
      t[plan + p] = (d[s + 1] / 255 - 0.5) / 0.5;
      t[2 * plan + p] = (d[s + 2] / 255 - 0.5) / 0.5;
    }
  }
  return t;
}

// ------------------------------------------------------ 1. préparation image

// RapidOCR.preprocess : reduce_max_side / increase_min_side (multiples de 32)
function redimensionnerGlobal(img, garder) {
  const h = img.rows;
  const w = img.cols;
  let ratio = 1;
  if (Math.max(h, w) > REGLAGES.maxCote) ratio = REGLAGES.maxCote / (h > w ? h : w);
  else if (Math.min(h, w) < REGLAGES.minCote) ratio = REGLAGES.minCote / (h < w ? h : w);
  else return { img, ratioH: 1, ratioW: 1 };
  const rh = arrondiPy(entier(h * ratio) / 32) * 32;
  const rw = arrondiPy(entier(w * ratio) / 32) * 32;
  if (rh <= 0 || rw <= 0) throw new Error("Image trop petite");
  const sortie = garder(new cv.Mat());
  cv.resize(img, sortie, new cv.Size(rw, rh), 0, 0, cv.INTER_LINEAR);
  return { img: sortie, ratioH: h / rh, ratioW: w / rw };
}

// RapidOCR.maybe_add_letterbox : bandes noires en haut et en bas des images très plates
function bandesNoires(img, garder) {
  const h = img.rows;
  const w = img.cols;
  if (!(h <= REGLAGES.minHauteur || w / h > REGLAGES.ratioLargeur)) return { img, haut: 0 };
  const nouvelleH = Math.max(entier(w / REGLAGES.ratioLargeur), REGLAGES.minHauteur) * 2;
  const p = entier(Math.abs(nouvelleH - h) / 2);
  const sortie = garder(new cv.Mat());
  cv.copyMakeBorder(img, sortie, p, p, 0, 0, cv.BORDER_CONSTANT, new cv.Scalar(0, 0, 0, 0));
  return { img: sortie, haut: p };
}

// ------------------------------------------------------------ 2. détection

// DetPreProcess (limit_type « max », plafonné à DETECTION_MAX par moteur.py)
function entreeDetection(img, garder) {
  const h = img.rows;
  const w = img.cols;
  let ratio = 1;
  if (Math.max(h, w) > REGLAGES.detectionMax) ratio = REGLAGES.detectionMax / (h > w ? h : w);
  const rh = arrondiPy(entier(h * ratio) / 32) * 32;
  const rw = arrondiPy(entier(w * ratio) / 32) * 32;
  if (rh <= 0 || rw <= 0) return null;
  const petite = garder(new cv.Mat());
  cv.resize(img, petite, new cv.Size(rw, rh), 0, 0, cv.INTER_LINEAR);
  return { donnees: versTenseur(petite), dims: [1, 3, rh, rw] };
}

// DBPostProcess.get_mini_boxes : rectangle d'aire minimale, coins dans l'ordre de RapidOCR
function miniBoite(contour) {
  const rect = cv.minAreaRect(contour);
  const pts = cv.RotatedRect.points(rect).map((p) => [p.x, p.y]);
  pts.sort((a, b) => a[0] - b[0]); // sorted(key=x) : tri stable
  const [i1, i4] = pts[1][1] > pts[0][1] ? [0, 1] : [1, 0];
  const [i2, i3] = pts[3][1] > pts[2][1] ? [2, 3] : [3, 2];
  return { boite: [pts[i1], pts[i2], pts[i3], pts[i4]], petitCote: Math.min(rect.size.width, rect.size.height) };
}

// DBPostProcess.box_score_fast : moyenne de la carte de probabilité dans la boîte
function scoreBoite(carte, largeur, hauteur, boite) {
  const xs = boite.map((p) => p[0]);
  const ys = boite.map((p) => p[1]);
  const borne = (v, max) => Math.min(Math.max(v, 0), max);
  const xmin = borne(Math.floor(Math.min(...xs)), largeur - 1);
  const xmax = borne(Math.ceil(Math.max(...xs)), largeur - 1);
  const ymin = borne(Math.floor(Math.min(...ys)), hauteur - 1);
  const ymax = borne(Math.ceil(Math.max(...ys)), hauteur - 1);
  const mw = xmax - xmin + 1;
  const mh = ymax - ymin + 1;
  return avecMats((garder) => {
    const masque = garder(cv.Mat.zeros(mh, mw, cv.CV_8UC1));
    const poly = garder(cv.matFromArray(4, 1, cv.CV_32SC2,
      boite.flatMap((p) => [entier(p[0] - xmin), entier(p[1] - ymin)])));
    const polys = new cv.MatVector();
    polys.push_back(poly);
    cv.fillPoly(masque, polys, new cv.Scalar(1));
    polys.delete();
    let somme = 0;
    let n = 0;
    const m = masque.data;
    for (let y = 0; y < mh; y++) {
      for (let x = 0; x < mw; x++) {
        if (m[y * mw + x]) {
          somme += carte[(ymin + y) * largeur + xmin + x];
          n++;
        }
      }
    }
    return n ? somme / n : 0;
  });
}

// DBPostProcess.unclip : agrandit la boîte (shapely + pyclipper, coins arrondis)
function agrandir(boite) {
  let aire = 0;
  let perimetre = 0;
  for (let i = 0; i < 4; i++) {
    const [x1, y1] = boite[i];
    const [x2, y2] = boite[(i + 1) % 4];
    aire += x1 * y2 - x2 * y1;
    perimetre += Math.hypot(x2 - x1, y2 - y1);
  }
  const distance = (Math.abs(aire) / 2) * REGLAGES.unclip / perimetre;
  const decalage = new ClipperLib.ClipperOffset(); // arcTolerance 0,25 comme pyclipper
  // pyclipper tronque les coordonnées en entiers
  decalage.AddPath(boite.map(([x, y]) => new ClipperLib.IntPoint(entier(x), entier(y))),
    ClipperLib.JoinType.jtRound, ClipperLib.EndType.etClosedPolygon);
  const solution = [];
  decalage.Execute(solution, distance);
  return solution.flat().map((p) => [p.X, p.Y]);
}

function boitesDeCarte(carte, largeur, hauteur, destW, destH) {
  return avecMats((garder) => {
    // segmentation = pred > thresh, puis dilatation 2×2
    const binaire = garder(new cv.Mat(hauteur, largeur, cv.CV_8UC1));
    const b = binaire.data;
    for (let i = 0; i < carte.length; i++) b[i] = carte[i] > REGLAGES.seuil ? 255 : 0;
    const noyau = garder(cv.Mat.ones(2, 2, cv.CV_8UC1));
    const dilate = garder(new cv.Mat());
    cv.dilate(binaire, dilate, noyau);
    const contours = new cv.MatVector();
    const hierarchie = garder(new cv.Mat());
    cv.findContours(dilate, contours, hierarchie, cv.RETR_LIST, cv.CHAIN_APPROX_SIMPLE);
    const boites = [];
    try {
      const n = Math.min(contours.size(), REGLAGES.candidatsMax);
      for (let i = 0; i < n; i++) {
        const contour = contours.get(i);
        try {
          const { boite, petitCote } = miniBoite(contour);
          if (petitCote < REGLAGES.tailleMin) continue;
          if (scoreBoite(carte, largeur, hauteur, boite) < REGLAGES.seuilBoite) continue;
          const points = agrandir(boite);
          if (points.length < 3) continue;
          const mat = garder(cv.matFromArray(points.length, 1, cv.CV_32SC2, points.flat()));
          const grande = miniBoite(mat);
          if (grande.petitCote < REGLAGES.tailleMin + 2) continue;
          boites.push(grande.boite.map(([x, y]) => [
            Math.min(Math.max(arrondiPy((x / largeur) * destW), 0), destW),
            Math.min(Math.max(arrondiPy((y / hauteur) * destH), 0), destH),
          ]));
        } finally {
          contour.delete();
        }
      }
    } finally {
      contours.delete();
    }
    return boites;
  });
}

// TextDetector.filter_tag_det_res : coins dans le sens horaire, dans l'image, pas trop petits
function filtrerBoites(boites, h, w) {
  const res = [];
  for (const boite of boites) {
    const parX = [...boite].sort((a, b) => a[0] - b[0]);
    const [tl, bl] = parX.slice(0, 2).sort((a, b) => a[1] - b[1]);
    const [tr, br] = parX.slice(2).sort((a, b) => a[1] - b[1]);
    const ordonnee = [tl, tr, br, bl].map(([x, y]) => [
      entier(Math.min(Math.max(x, 0), w - 1)),
      entier(Math.min(Math.max(y, 0), h - 1)),
    ]);
    const largeur = entier(Math.hypot(ordonnee[0][0] - ordonnee[1][0], ordonnee[0][1] - ordonnee[1][1]));
    const hauteur = entier(Math.hypot(ordonnee[0][0] - ordonnee[3][0], ordonnee[0][1] - ordonnee[3][1]));
    if (largeur <= 3 || hauteur <= 3) continue;
    res.push(ordonnee);
  }
  return res;
}

// RapidOCR.sorted_boxes : de haut en bas, puis de gauche à droite sur une même ligne
function trierBoites(boites) {
  const b = [...boites].sort((p, q) => p[0][1] - q[0][1] || p[0][0] - q[0][0]);
  for (let i = 0; i < b.length - 1; i++) {
    for (let j = i; j >= 0; j--) {
      if (Math.abs(b[j + 1][0][1] - b[j][0][1]) < 10 && b[j + 1][0][0] < b[j][0][0]) {
        [b[j], b[j + 1]] = [b[j + 1], b[j]];
      } else break;
    }
  }
  return b;
}

async function detecter(img) {
  const tenseur = avecMats((garder) => entreeDetection(img, garder));
  if (!tenseur) return [];
  const pred = await inferer("det", tenseur.donnees, tenseur.dims);
  const [, , ph, pw] = pred.dims;
  const boites = boitesDeCarte(new Float32Array(pred.donnees), pw, ph, img.cols, img.rows);
  return trierBoites(filtrerBoites(boites, img.rows, img.cols));
}

// ----------------------------------------------------------- 3. lecture

// get_rotate_crop_image : redresse la zone de texte (perspective, bicubique)
function decouper(img, boite, garder) {
  const n = (a, b) => Math.hypot(a[0] - b[0], a[1] - b[1]);
  const lc = entier(Math.max(n(boite[0], boite[1]), n(boite[2], boite[3])));
  const hc = entier(Math.max(n(boite[0], boite[3]), n(boite[1], boite[2])));
  const src = garder(cv.matFromArray(4, 1, cv.CV_32FC2, boite.flat()));
  const dst = garder(cv.matFromArray(4, 1, cv.CV_32FC2, [0, 0, lc, 0, lc, hc, 0, hc]));
  const M = garder(cv.getPerspectiveTransform(src, dst));
  let morceau = garder(new cv.Mat());
  cv.warpPerspective(img, morceau, M, new cv.Size(lc, hc), cv.INTER_CUBIC, cv.BORDER_REPLICATE, new cv.Scalar());
  if (morceau.rows / morceau.cols >= 1.5) { // np.rot90 : quart de tour vers la gauche
    const tourne = garder(new cv.Mat());
    cv.rotate(morceau, tourne, cv.ROTATE_90_COUNTERCLOCKWISE);
    morceau = tourne;
  }
  return morceau;
}

// CTCLabelDecode : meilleur caractère à chaque pas, sans doublons ni « blank »
function decoderCTC(donnees, pas, nbClasses, indice) {
  let texte = "";
  const probas = [];
  let precedent = -1;
  for (let t = 0; t < pas; t++) {
    const base = (indice * pas + t) * nbClasses;
    let meilleur = 0;
    let max = donnees[base];
    for (let c = 1; c < nbClasses; c++) {
      if (donnees[base + c] > max) {
        max = donnees[base + c];
        meilleur = c;
      }
    }
    if (meilleur !== 0 && meilleur !== precedent) {
      texte += caracteres[meilleur];
      probas.push(max);
    }
    precedent = meilleur;
  }
  const score = probas.length ? probas.reduce((a, b) => a + b, 0) / probas.length : 0;
  return [texte, score];
}

// TextRecognizer : par lots de 6, triés par largeur ; tout le lot à la largeur du plus large
async function lire(morceaux) {
  const H = REGLAGES.hauteurRec;
  const ratios = morceaux.map((m) => m.cols / m.rows);
  const ordre = ratios.map((r, i) => i).sort((a, b) => ratios[a] - ratios[b]);
  const res = new Array(morceaux.length).fill(["", 0]);
  for (let debut = 0; debut < morceaux.length; debut += REGLAGES.lotRec) {
    const lot = ordre.slice(debut, debut + REGLAGES.lotRec);
    let ratioMax = REGLAGES.largeurRec / H;
    for (const i of lot) ratioMax = Math.max(ratioMax, ratios[i]);
    const L = entier(H * ratioMax);
    const tenseur = new Float32Array(lot.length * 3 * H * L);
    avecMats((garder) => {
      lot.forEach((i, k) => {
        const m = morceaux[i];
        const lr = Math.ceil(H * (m.cols / m.rows)) > L ? L : entier(Math.ceil(H * (m.cols / m.rows)));
        const petite = garder(new cv.Mat());
        cv.resize(m, petite, new cv.Size(lr, H), 0, 0, cv.INTER_LINEAR);
        tenseur.set(versTenseur(petite, L), k * 3 * H * L);
      });
    });
    const p = await inferer("rec", tenseur, [lot.length, 3, H, L]);
    const [, pas, nbClasses] = p.dims;
    const probas = new Float32Array(p.donnees);
    lot.forEach((i, k) => { res[i] = decoderCTC(probas, pas, nbClasses, k); });
  }
  return res;
}

// ------------------------------------------------------------------- tout

// moteur.lignes_brutes : image RGBA (fond déjà blanc) → lignes {x, y, w, h, text, score}
async function lignesBrutes({ largeur, hauteur, pixels }) {
  const mats = [];
  const garder = (m) => (mats.push(m), m);
  try {
    const rgba = garder(new cv.Mat(hauteur, largeur, cv.CV_8UC4));
    rgba.data.set(new Uint8Array(pixels));
    const bgr = garder(new cv.Mat());
    cv.cvtColor(rgba, bgr, cv.COLOR_RGBA2BGR); // RapidOCR travaille en BGR, comme OpenCV
    const { img: img1, ratioH, ratioW } = redimensionnerGlobal(bgr, garder);
    const { img, haut } = bandesNoires(img1, garder);
    const boites = await detecter(img);
    if (!boites.length) return [];
    const morceaux = boites.map((b) => decouper(img, b, garder));
    const lus = await lire(morceaux);

    const lignes = [];
    boites.forEach((boite, i) => {
      const [texteBrut, score] = lus[i];
      if (score < REGLAGES.scoreMin) return; // filter_result (text_score)
      // _get_origin_points : retire les bandes noires, revient à la taille d'origine
      const pts = boite.map(([x, y]) => [
        Math.min(Math.max((x - 0) * ratioW, 0), largeur),
        Math.min(Math.max((y - haut) * ratioH, 0), hauteur),
      ]);
      const texte = texteBrut.trim();
      if ([...texte].filter((c) => /\p{L}/u.test(c)).length < 2) return;
      const xs = pts.map((p) => Math.fround(p[0]));
      const ys = pts.map((p) => Math.fround(p[1]));
      const x = Math.min(...xs);
      const y = Math.min(...ys);
      lignes.push({
        x: arrondiPy(x), y: arrondiPy(y),
        w: arrondiPy(Math.max(...xs) - x), h: arrondiPy(Math.max(...ys) - y),
        text: texte, score: arrondiPy(score * 1000) / 1000,
      });
    });
    return lignes;
  } finally {
    for (const m of mats) if (!m.isDeleted()) m.delete();
  }
}

self.onmessage = async ({ data }) => {
  if (data.inference) { // réponse à une demande d'inférence
    const d = demandes.get(data.inference);
    demandes.delete(data.inference);
    if (d) data.ok ? d.ok(data.res) : d.ko(new Error(data.erreur));
    return;
  }
  const { id, type } = data;
  try {
    let res;
    if (type === "demarrer") res = await demarrer(data);
    else if (type === "lignes") res = await lignesBrutes(data);
    else if (type === "finaliser") {
      await opencvPret();
      const img = { largeur: data.largeur, hauteur: data.hauteur, pixels: new Uint8Array(data.pixels) };
      res = Traitement.finaliser(img, data.lignes);
    }
    else throw new Error("Message inconnu : " + type);
    self.postMessage({ id, ok: true, res });
  } catch (e) {
    self.postMessage({ id, ok: false, erreur: e?.message || String(e) });
  }
};
