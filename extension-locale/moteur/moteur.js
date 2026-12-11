// Côté extension (document hors écran, page de test) : pilote le bac à sable OCR.
// MoteurOCR.analyser(image) → { width, height, blocks, slices }, comme /ocr du serveur ;
// MoteurOCR.lignes(image) → lignes brutes {x, y, w, h, text, score}, comme moteur.lignes_brutes.
/* exported MoteurOCR */
var MoteurOCR = (() => {
  const FICHIERS = ["lib/ort.wasm.min.js", "lib/opencv.js", "lib/clipper.js", "moteur/traitement.js",
    "moteur/ocr-travail.js"];
  let cadre = null;
  let demarrage = null;
  let compteur = 0;
  const attente = new Map();

  const url = (chemin) => chrome.runtime.getURL(chemin);
  const texte = async (chemin) => (await fetch(url(chemin))).text();
  const octets = async (chemin) => (await fetch(url(chemin))).arrayBuffer();
  // Liste de mots de wordninja (pour « DOYOU » → « DO YOU »), compressée dans l'extension
  const motsDe = async (chemin) => {
    const flux = (await fetch(url(chemin))).body.pipeThrough(new DecompressionStream("gzip"));
    return new Response(flux).text();
  };

  window.addEventListener("message", ({ data, source }) => {
    if (!cadre || source !== cadre.contentWindow || !data?.id) return;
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

  // Nombre de moteurs en parallèle : la moitié des cœurs, entre 1 et 4
  function nombreMoteurs() {
    return Math.max(1, Math.min(4, Math.floor((navigator.hardwareConcurrency || 2) / 2)));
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
    const [scripts, mjs, wasm, detOctets, recOctets, listeCaracteres, mots] = await Promise.all([
      Promise.all(FICHIERS.map(texte)),
      texte("lib/ort-wasm-simd-threaded.mjs"),
      octets("lib/ort-wasm-simd-threaded.wasm"),
      octets("modeles/en_det.onnx"),
      octets("modeles/en_rec.onnx"),
      fetch(url("modeles/caracteres.json")).then((r) => r.json()),
      motsDe("modeles/mots.txt.gz"),
      pret,
    ]);
    // « ; » entre les fichiers : chacun reste une instruction complète
    const code = scripts.flatMap((s) => [s, "\n;\n"]);
    await appeler({ type: "demarrer", scripts: code, mjs, wasm, detOctets, recOctets, listeCaracteres, mots,
      nombre: nombreMoteurs() });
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

  return { pret, lignes, analyser, nombreMoteurs };
})();
