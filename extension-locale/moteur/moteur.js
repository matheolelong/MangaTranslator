// Côté extension (document hors écran, page de test) : pilote le bac à sable OCR.
// MoteurOCR.analyser(image) → { width, height, blocks, slices }, comme /ocr du serveur ;
// MoteurOCR.lignes(image) → lignes brutes {x, y, w, h, text, score}, comme moteur.lignes_brutes.
/* exported MoteurOCR */
var MoteurOCR = (() => {
  // Scripts des travailleurs du bac à sable (les modèles tournent dans inference.js, ici)
  const FICHIERS = ["lib/opencv.js", "lib/clipper.js", "moteur/traitement.js", "moteur/ocr-travail.js"];
  let cadre = null;
  let inferences = [];      // travailleurs des modèles (plusieurs fils chacun)
  let infoInference = { fils: 1, carteGraphique: false };
  // Carte graphique demandée : ?gpu=1 dans l'adresse de la page (offscreen.html, test/ocr.html)
  const CARTE_GRAPHIQUE = new URLSearchParams(location.search).get("gpu") === "1";
  let demarrage = null;
  let compteur = 0;
  const attente = new Map();

  const url = (chemin) => chrome.runtime.getURL(chemin);
  const texte = async (chemin) => (await fetch(url(chemin))).text();
  // Liste de mots de wordninja (pour « DOYOU » → « DO YOU »), compressée dans l'extension
  const motsDe = async (chemin) => {
    const flux = (await fetch(url(chemin))).body.pipeThrough(new DecompressionStream("gzip"));
    return new Response(flux).text();
  };

  // Inférences demandées par le bac à sable : passées à inference.js, réponse renvoyée telle quelle
  let numeroInference = 0;
  const enVol = new Map(); // id → numéro de la demande du bac à sable

  function relayer({ inference: n, modele, donnees, dims }) {
    const id = ++numeroInference;
    enVol.set(id, n);
    // Le travailleur le moins chargé
    const t = inferences.reduce((a, b) => (b.charge < a.charge ? b : a));
    t.charge++;
    t.worker.postMessage({ id, modele, donnees, dims }, [donnees]);
  }

  function creerInference(fils) {
    const t = { worker: new Worker(url("moteur/inference.js")), attente: new Map(), charge: 0 };
    t.worker.onmessage = ({ data }) => {
      const n = enVol.get(data.id);
      if (n !== undefined) { // réponse à une inférence du bac à sable
        enVol.delete(data.id);
        t.charge--;
        const transfert = data.res?.donnees ? [data.res.donnees] : [];
        cadre.contentWindow.postMessage({ inference: n, ok: data.ok, res: data.res, erreur: data.erreur }, "*", transfert);
        return;
      }
      const p = t.attente.get(data.id);
      if (!p) return;
      t.attente.delete(data.id);
      data.ok ? p.ok(data.res) : p.ko(new Error(data.erreur));
    };
    t.pret = new Promise((ok, ko) => {
      const id = ++numeroInference;
      t.attente.set(id, { ok, ko });
      t.worker.postMessage({ id, type: "demarrer", fils, carteGraphique: CARTE_GRAPHIQUE });
    });
    return t;
  }

  window.addEventListener("message", ({ data, source }) => {
    if (!cadre || source !== cadre.contentWindow) return;
    if (data?.inference) return relayer(data);
    if (!data?.id) return;
    const p = attente.get(data.id);
    if (!p) return;
    attente.delete(data.id);
    data.ok ? p.ok(data.res) : p.ko(new Error(data.erreur));
  });

  function appeler(message, transfert = []) {
    return new Promise((ok, ko) => {
      const id = ++compteur;
      attente.set(id, { ok, ko });
      cadre.contentWindow.postMessage({ ...message, id }, "*", transfert);
    });
  }

  // Préparation des images et traitement des bulles (opencv, un fil chacun) : 2 travailleurs suffisent,
  // le gros du calcul est dans les modèles
  function nombreMoteurs() {
    return (navigator.hardwareConcurrency || 2) >= 4 ? 2 : 1;
  }

  // Modèles : un seul travailleur, avec tous les cœurs sauf un (pour la page), 8 fils au plus.
  // Deux travailleurs multi-fils font planter la page (mémoire partagée réservée par chacun).
  // Sans isolation (crossOriginIsolated), onnxruntime ne peut utiliser qu'un fil.
  const N_INF = 1;
  function nombreFils() {
    if (!self.crossOriginIsolated) return 1;
    return Math.max(1, Math.min(8, (navigator.hardwareConcurrency || 2) - 1));
  }

  async function demarrer() {
    const pret = new Promise((ok) => {
      const ecoute = ({ data, source }) => {
        if (cadre && source === cadre.contentWindow && data?.pret) {
          window.removeEventListener("message", ecoute);
          ok();
        }
      };
      window.addEventListener("message", ecoute);
    });
    cadre = document.createElement("iframe");
    cadre.src = url("moteur/bac-a-sable.html");
    cadre.style.display = "none";
    (document.body || document.documentElement).appendChild(cadre);
    inferences = Array.from({ length: N_INF }, () => creerInference(nombreFils()));
    const [scripts, listeCaracteres, mots] = await Promise.all([
      Promise.all(FICHIERS.map(texte)),
      fetch(url("modeles/caracteres.json")).then((r) => r.json()),
      motsDe("modeles/mots.txt.gz"),
      pret,
    ]);
    // « ; » entre les fichiers : chacun reste une instruction complète
    const code = scripts.flatMap((s) => [s, "\n;\n"]);
    const [res] = await Promise.all([
      ...inferences.map((t) => t.pret),
      appeler({ type: "demarrer", scripts: code, listeCaracteres, mots, nombre: nombreMoteurs() }),
    ]);
    infoInference = res;
  }

  function pret() {
    if (!demarrage) demarrage = demarrer().catch((e) => { demarrage = null; throw e; });
    return demarrage;
  }

  // Pixels RGBA sur fond blanc (le serveur pose aussi la transparence sur du blanc)
  function pixelsDe(source, x = 0, y = 0, l = source.width, h = source.height) {
    const toile = new OffscreenCanvas(l, h);
    const ctx = toile.getContext("2d", { willReadFrequently: true });
    ctx.fillStyle = "#fff";
    ctx.fillRect(0, 0, l, h);
    ctx.drawImage(source, x, y, l, h, 0, 0, l, h);
    return ctx.getImageData(0, 0, l, h);
  }

  async function lignes(source, zone) {
    await pret();
    const img = zone ? pixelsDe(source, zone.x, zone.y, zone.l, zone.h) : pixelsDe(source);
    const pixels = img.data.buffer;
    return appeler({ type: "lignes", largeur: img.width, hauteur: img.height, pixels }, [pixels]);
  }

  async function analyser(source) {
    await pret();
    const img = pixelsDe(source);
    const pixels = img.data.buffer;
    return appeler({ type: "analyser", largeur: img.width, hauteur: img.height, pixels }, [pixels]);
  }

  return { pret, lignes, analyser, nombreMoteurs, fils: () => infoInference.fils, info: () => infoInference };
})();
