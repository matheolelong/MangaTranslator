// Après l'OCR : mots collés, regroupement en bulles, couleurs, tranches de webtoon.
// Portage de server/traitement.py (mêmes règles, mêmes seuils). Chargé dans le bac à sable
// (tranches, fusion) et dans chaque travailleur OCR (finaliser, qui a besoin d'opencv).
/* global cv */
/* exported Traitement */
var Traitement = (() => {
  "use strict";

  // round() de Python : la moitié va au nombre pair
  function arrondiPy(x) {
    const r = Math.round(x);
    return Math.abs(x % 1) === 0.5 && r % 2 !== 0 ? r - 1 : r;
  }

  // np.median : moyenne des deux valeurs du milieu si le nombre est pair
  function mediane(valeurs) {
    const v = Float64Array.from(valeurs).sort();
    const m = v.length >> 1;
    return v.length % 2 ? v[m] : (v[m - 1] + v[m]) / 2;
  }

  const estMaj = (c) => c !== c.toLowerCase() && c === c.toUpperCase();
  const estMin = (c) => c !== c.toUpperCase() && c === c.toLowerCase();
  // str.isupper() / islower() sur un mot fait seulement de lettres
  const toutMaj = (m) => [...m].every(estMaj);
  const toutMin = (m) => [...m].every(estMin);

  // ------------------------------------------------- mots collés (wordninja 2.0.0)

  let couts = null;    // mot → coût (loi de Zipf), comme wordninja.DEFAULT_LANGUAGE_MODEL
  let motMax = 0;

  function chargerMots(texte) {
    const mots = texte.split(/\s+/).filter(Boolean);
    couts = new Map();
    const l = Math.log(mots.length);
    motMax = 0;
    mots.forEach((m, i) => {
      couts.set(m, Math.log((i + 1) * l));
      motMax = Math.max(motMax, m.length);
    });
  }

  const SEPARATEUR_NINJA = /[^a-zA-Z0-9']+/;
  const estChiffre = (c) => c >= "0" && c <= "9";

  function ninjaMorceau(s) {
    const cout = [0];
    const meilleur = (i) => {
      let best = [Infinity, 0];
      const debut = Math.max(0, i - motMax);
      // candidates = enumerate(reversed(cost[debut:i])) ; min sur (coût, longueur)
      for (let k = 0; k < i - debut; k++) {
        const c = cout[i - 1 - k] + (couts.get(s.slice(i - k - 1, i).toLowerCase()) ?? Infinity);
        if (c < best[0] || (c === best[0] && k + 1 < best[1])) best = [c, k + 1];
      }
      return best;
    };
    for (let i = 1; i <= s.length; i++) cout.push(meilleur(i)[0]);
    const sortie = [];
    let i = s.length;
    while (i > 0) {
      const k = meilleur(i)[1];
      let nouveau = true;
      if (s.slice(i - k, i) !== "'" && sortie.length) {
        const dernier = sortie[sortie.length - 1];
        if (dernier === "'s" || (estChiffre(s[i - 1]) && estChiffre(dernier[0]))) {
          sortie[sortie.length - 1] = s.slice(i - k, i) + dernier;
          nouveau = false;
        }
      }
      if (nouveau) sortie.push(s.slice(i - k, i));
      i -= k;
    }
    return sortie.reverse();
  }

  function ninja(s) {
    return s.split(SEPARATEUR_NINJA).flatMap(ninjaMorceau);
  }

  const REPETITION = /(.{1,3})\1{2,}|(.)\2{2,}/i; // hahaha, ahhhh, kyaaaa
  const MOT = /^([^A-Za-z']*)([A-Za-z][A-Za-z']*[A-Za-z]|[A-Za-z])([^A-Za-z']*)$/;

  // « DOYOU » → « DO YOU », en gardant la casse ; rend le mot tel quel si c'est douteux
  function decouperMot(mot) {
    const lettres = mot.replaceAll("'", "");
    if (lettres.length < 5 || couts.has(mot.toLowerCase()) || REPETITION.test(mot)) return mot;
    const parties = ninja(mot);
    if (parties.length < 2 || parties.join("").toLowerCase() !== mot.toLowerCase()) return mot;
    // Une lettre seule n'est acceptée que pour « a » et « I » (évite « SUNG J IN WOO »)
    if (parties.some((p) => p.replaceAll("'", "").length === 1 && !["a", "i"].includes(p.toLowerCase()))) return mot;
    const morceaux = [];
    let i = 0;
    for (const p of parties) { // recopie la casse d'origine
      morceaux.push(mot.slice(i, i + p.length));
      i += p.length;
    }
    return morceaux.join(" ");
  }

  function separerMotsColles(texte) {
    return texte.split(/\s+/).filter(Boolean).map((jeton) => {
      const m = MOT.exec(jeton);
      if (!m) return jeton;
      return m[1] + decouperMot(m[2]) + m[3];
    }).join(" ");
  }

  // -------------------------------------------------------- tranches webtoon

  const TRANCHE_RATIO = 1.6;
  const CHEVAUCHEMENT = 120;

  // Liste des [haut, bas] à traiter : une seule si l'image n'est pas un webtoon
  function tranches(largeur, hauteur) {
    if (hauteur <= 2.5 * largeur) return [[0, hauteur]];
    const taille = arrondiPy(TRANCHE_RATIO * largeur);
    const pas = taille - CHEVAUCHEMENT;
    const res = [];
    let haut = 0;
    for (;;) {
      const bas = Math.min(haut + taille, hauteur);
      res.push([haut, bas]);
      if (bas >= hauteur) return res;
      haut += pas;
    }
  }

  // Surface commune / surface de la plus petite boîte
  function recouvrement(a, b) {
    const ix = Math.max(0, Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x));
    const iy = Math.max(0, Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y));
    const petite = Math.min(a.w * a.h, b.w * b.h) || 1;
    return (ix * iy) / petite;
  }

  // Recale les lignes de chaque tranche et supprime les doublons des chevauchements.
  // Une ligne coupée par le bord d'une tranche est jetée : elle est entière dans la voisine.
  function fusionnerTranches(parTranche, hauteur) {
    const toutes = [];
    for (const [haut, bas, lignes] of parTranche) {
      for (const l0 of lignes) {
        const l = { ...l0, y: l0.y + haut };
        const coupeeHaut = haut > 0 && l.y <= haut + 2;
        const coupeeBas = bas < hauteur && l.y + l.h >= bas - 2;
        if (!coupeeHaut && !coupeeBas) toutes.push(l);
      }
    }
    toutes.sort((a, b) => b.score - a.score);
    const gardees = [];
    for (const l of toutes) if (!gardees.some((g) => recouvrement(l, g) > 0.5)) gardees.push(l);
    return gardees;
  }

  // ------------------------------------------------------ regroupement bulles

  function memeBulle(a, b) {
    const [haut, bas] = a.y <= b.y ? [a, b] : [b, a];
    const ecart = bas.y - (haut.y + haut.h);
    const hMoy = (a.h + b.h) / 2;
    if (ecart >= 0.8 * hMoy) return false;
    if (Math.max(a.h, b.h) > 1.8 * Math.min(a.h, b.h)) return false; // tailles trop différentes
    const chevauche = Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x) > 0;
    const centreA = a.x + a.w / 2;
    const centreB = b.x + b.w / 2;
    const centreProche = Math.abs(centreA - centreB) < 0.25 * Math.max(a.w, b.w);
    return chevauche || centreProche;
  }

  // Rejoint les lignes d'une bulle ; « SOME- » + « THING » → « SOMETHING »
  function joindreLignes(textes) {
    let res = "";
    for (const t of textes) {
      if (!res) res = t;
      else if (/[A-Za-z]-$/.test(res) && /^\p{L}/u.test(t)) res = res.slice(0, -1) + t;
      else res += " " + t;
    }
    return res;
  }

  const parPosition = (a, b) => a.y - b.y || a.x - b.x;

  // Fusionne les lignes proches en bulles (union-find). 1 bloc = 1 bulle.
  function regrouper(lignes) {
    const n = lignes.length;
    const parent = Array.from({ length: n }, (_, i) => i);
    const racine = (i) => {
      while (parent[i] !== i) {
        parent[i] = parent[parent[i]];
        i = parent[i];
      }
      return i;
    };
    for (let i = 0; i < n; i++) {
      for (let j = i + 1; j < n; j++) if (memeBulle(lignes[i], lignes[j])) parent[racine(i)] = racine(j);
    }
    const groupes = new Map(); // ordre d'insertion = ordre des dict Python
    lignes.forEach((l, i) => {
      const r = racine(i);
      if (!groupes.has(r)) groupes.set(r, []);
      groupes.get(r).push(l);
    });
    const blocs = [];
    for (const membres of groupes.values()) {
      membres.sort(parPosition);
      const x1 = Math.min(...membres.map((l) => l.x));
      const y1 = Math.min(...membres.map((l) => l.y));
      const x2 = Math.max(...membres.map((l) => l.x + l.w));
      const y2 = Math.max(...membres.map((l) => l.y + l.h));
      blocs.push({ x: x1, y: y1, w: x2 - x1, h: y2 - y1, text: joindreLignes(membres.map((l) => l.text)), lines: membres.length });
    }
    return blocs.sort(parPosition);
  }

  // ------------------------------------------------------------------- casse

  // « StAY », « BEHINd », « aliVe » : ni MAJUSCULES, ni minuscules, ni Initiale
  function casseBizarre(mot) {
    return !(toutMaj(mot) || toutMin(mot) || (estMaj(mot[0]) && toutMin(mot.slice(1))));
  }

  // Lettrage tout en capitales lu « SoMething » : la bulle entière passe en MAJUSCULES
  function harmoniserCasse(texte) {
    const mots = (texte.match(/[A-Za-z]+/g) || []);
    const lettres = mots.join("");
    if (!lettres) return texte;
    const partMaj = [...lettres].filter(estMaj).length / lettres.length;
    if (partMaj >= 0.5 || mots.filter((m) => m.length >= 2).some(casseBizarre)) return texte.toUpperCase();
    return texte;
  }

  // ---------------------------------------------------------------- couleurs
  // img = { largeur, hauteur, pixels : RGBA }

  const hex = (v) => v.toString(16).padStart(2, "0");

  // bg = médiane d'un anneau de pixels autour du bloc ; fg = noir ou blanc selon bg
  function couleurs(img, bloc) {
    const { largeur, hauteur, pixels } = img;
    const marge = 3;
    const epaisseur = 5;
    const x1 = Math.max(0, bloc.x - marge - epaisseur);
    const y1 = Math.max(0, bloc.y - marge - epaisseur);
    const x2 = Math.min(largeur, bloc.x + bloc.w + marge + epaisseur);
    const y2 = Math.min(hauteur, bloc.y + bloc.h + marge + epaisseur);
    // Rectangle intérieur exclu (coordonnées dans la zone, découpage façon numpy)
    const ix1 = Math.max(0, bloc.x - marge - x1);
    const iy1 = Math.max(0, bloc.y - marge - y1);
    const ix2 = Math.max(0, bloc.x + bloc.w + marge - x1);
    const iy2 = Math.max(0, bloc.y + bloc.h + marge - y1);
    const canaux = [[], [], []];
    const tous = [[], [], []];
    for (let y = y1; y < y2; y++) {
      for (let x = x1; x < x2; x++) {
        const p = (y * largeur + x) * 4;
        const dedans = y - y1 >= iy1 && y - y1 < iy2 && x - x1 >= ix1 && x - x1 < ix2;
        for (let c = 0; c < 3; c++) {
          tous[c].push(pixels[p + c]);
          if (!dedans) canaux[c].push(pixels[p + c]);
        }
      }
    }
    const source = canaux[0].length ? canaux : tous;
    const [r, g, b] = source.map((v) => Math.trunc(mediane(v)));
    const luminance = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
    return [`#${hex(r)}${hex(g)}${hex(b)}`, luminance > 0.5 ? "#000000" : "#ffffff"];
  }

  // -------------------------------------------------------- bulle ou bruitage

  const MOTS_PHRASE = 4;      // au moins 4 mots différents : une phrase, toujours gardée
  const TOLERANCE_FOND = 28;  // écart de couleur accepté dans le fond d'une bulle
  const LARGEUR_ANALYSE = 700;

  // Vrai si le texte est dans une bulle ou un cadre de narration, faux pour un bruitage ou
  // un mot du décor. Une bulle = une zone de couleur unie, fermée et à peu près convexe.
  function estBulle(img, bloc) {
    const mots = bloc.text.toLowerCase().replaceAll("'", "").match(/[\p{L}\p{Nl}\p{No}]+/gu) || [];
    if (new Set(mots).size >= MOTS_PHRASE) return true;
    const { largeur, hauteur, pixels } = img;
    const marge = Math.trunc(Math.max(1.5 * bloc.w, 4 * bloc.h, 0.5 * largeur));
    const haut = Math.max(0, bloc.y - marge);
    const bas = Math.min(hauteur, bloc.y + bloc.h + marge);
    const mats = [];
    const garder = (m) => (mats.push(m), m);
    try {
      const rgba = garder(new cv.Mat(bas - haut, largeur, cv.CV_8UC4));
      rgba.data.set(pixels.subarray(haut * largeur * 4, bas * largeur * 4));
      let zone = garder(new cv.Mat());
      cv.cvtColor(rgba, zone, cv.COLOR_RGBA2RGB);
      const e = Math.min(1, LARGEUR_ANALYSE / largeur);
      if (e < 1) {
        const petite = garder(new cv.Mat());
        cv.resize(zone, petite, new cv.Size(0, 0), e, e, cv.INTER_AREA);
        zone = petite;
      }
      const h = zone.rows;
      const l = zone.cols;
      const z = zone.data;

      // Anneau de 4 px autour du texte : sa couleur médiane est celle du fond
      const x1 = Math.max(0, Math.trunc(bloc.x * e));
      const x2 = Math.trunc((bloc.x + bloc.w) * e);
      const y1 = Math.max(0, Math.trunc((bloc.y - haut) * e));
      const y2 = Math.trunc((bloc.y + bloc.h - haut) * e);
      const anneau = new Uint8Array(h * l);
      for (let y = Math.max(0, y1 - 4); y < Math.min(h, y2 + 4); y++) {
        for (let x = Math.max(0, x1 - 4); x < Math.min(l, x2 + 4); x++) anneau[y * l + x] = 1;
      }
      for (let y = y1; y < Math.min(h, y2); y++) {
        for (let x = x1; x < Math.min(l, x2); x++) anneau[y * l + x] = 0;
      }
      const fondCanaux = [[], [], []];
      let nbAnneau = 0;
      for (let i = 0; i < h * l; i++) {
        if (!anneau[i]) continue;
        nbAnneau++;
        for (let c = 0; c < 3; c++) fondCanaux[c].push(z[i * 3 + c]);
      }
      if (!nbAnneau) return true;
      const fond = fondCanaux.map(mediane);
      // cv2.inRange arrondit les bornes à l'entier le plus proche
      const bas8 = fond.map((f) => arrondiPy(Math.min(Math.max(f - TOLERANCE_FOND, 0), 255)));
      const haut8 = fond.map((f) => arrondiPy(Math.min(Math.max(f + TOLERANCE_FOND, 0), 255)));
      const masque = garder(new cv.Mat(h, l, cv.CV_8UC1));
      const m = masque.data;
      for (let i = 0; i < h * l; i++) {
        let dedans = 1;
        for (let c = 0; c < 3; c++) {
          const v = z[i * 3 + c];
          if (v < bas8[c] || v > haut8[c]) { dedans = 0; break; }
        }
        m[i] = dedans ? 255 : 0;
      }

      // Zone unie qui entoure le texte
      const etiquettes = garder(new cv.Mat());
      const stats = garder(new cv.Mat());
      const centres = garder(new cv.Mat());
      const nb = cv.connectedComponentsWithStats(masque, etiquettes, stats, centres, 4, cv.CV_32S);
      const et = etiquettes.data32S;
      const presents = new Int32Array(nb);
      for (let i = 0; i < h * l; i++) if (anneau[i]) presents[et[i]]++;
      presents[0] = 0;
      let k = 0;
      for (let i = 1; i < nb; i++) if (presents[i] > presents[k]) k = i;
      if (presents[k] < 0.9 * nbAnneau) return false; // dessin ou décor juste derrière le texte
      const s = stats.data32S;
      const [zx, zy, zl, zh] = [s[k * 5], s[k * 5 + 1], s[k * 5 + 2], s[k * 5 + 3]];
      if ((zy === 0 && haut > 0) || (zy + zh >= h && bas < hauteur)) return false; // fond de page
      const forme = garder(new cv.Mat(zh, zl, cv.CV_8UC1));
      const f = forme.data;
      for (let y = 0; y < zh; y++) {
        for (let x = 0; x < zl; x++) f[y * zl + x] = et[(zy + y) * l + zx + x] === k ? 1 : 0;
      }
      const contours = new cv.MatVector();
      const hierarchie = garder(new cv.Mat());
      let convexite = 0;
      try {
        cv.findContours(forme, contours, hierarchie, cv.RETR_EXTERNAL, cv.CHAIN_APPROX_SIMPLE);
        let meilleur = null;
        let aireMax = -1;
        for (let i = 0; i < contours.size(); i++) {
          const c = contours.get(i);
          const aire = cv.contourArea(c);
          if (aire > aireMax) {
            if (meilleur) meilleur.delete();
            meilleur = c;
            aireMax = aire;
          } else c.delete();
        }
        const enveloppe = garder(new cv.Mat());
        cv.convexHull(meilleur, enveloppe, false, true);
        convexite = aireMax / Math.max(1, cv.contourArea(enveloppe));
        meilleur.delete();
      } finally {
        contours.delete();
      }
      const gauche = zx === 0;
      const droite = zx + zl >= l;
      if (zl > 0.92 * l) return false; // blanc entre les cases, ou aplat large comme la case
      if (gauche || droite) return convexite >= 0.85 && Math.min(...fond) >= 240; // bulle coupée par le bord
      return convexite >= 0.75;
    } finally {
      for (const m of mats) if (!m.isDeleted()) m.delete();
    }
  }

  // --------------------------------------------------------------------- tout

  function finaliser(img, lignes) {
    for (const l of lignes) l.text = separerMotsColles(l.text);
    const blocs = regrouper(lignes);
    for (const b of blocs) {
      b.text = harmoniserCasse(b.text);
      [b.bg, b.fg] = couleurs(img, b);
      b.bulle = estBulle(img, b);
    }
    return blocs;
  }

  return { chargerMots, tranches, fusionnerTranches, finaliser, separerMotsColles };
})();
