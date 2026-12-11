// Travailleur d'inférence : fait tourner les deux modèles (détection, lecture) avec onnxruntime-web,
// sur plusieurs fils. Il vit dans le document hors écran (isolé, donc SharedArrayBuffer permis),
// pas dans le bac à sable : là-bas, un seul fil est possible. Les travailleurs du bac à sable lui
// envoient des tenseurs déjà préparés et reçoivent la sortie brute du modèle.
//
// Carte graphique (réglage « carteGraphique ») : version WebGPU d'onnxruntime, chargée seulement
// dans ce cas (fichier de ~26 Mo). Sans carte utilisable, retour automatique au processeur.
/* global ort */

const sessions = {};

// Pourquoi la carte graphique ne peut pas servir (texte pour le popup), ou null si elle peut
async function obstacleCarteGraphique() {
  if (!self.navigator?.gpu) return "WebGPU absent de ce navigateur";
  try {
    const adaptateur = await navigator.gpu.requestAdapter({ powerPreference: "high-performance" });
    return adaptateur ? null : "aucune carte graphique utilisable";
  } catch (e) {
    return "WebGPU : " + (e?.message || e);
  }
}

async function creerSessions(fournisseurs) {
  const options = { executionProviders: fournisseurs, graphOptimizationLevel: "all" };
  const charger = async (nom) => {
    const octets = await (await fetch(new URL(`../modeles/en_${nom}.onnx`, self.location.href))).arrayBuffer();
    sessions[nom] = await ort.InferenceSession.create(new Uint8Array(octets), options);
  };
  // L'un après l'autre : avec WebGPU, onnxruntime refuse deux créations de session en même temps
  await charger("det");
  await charger("rec");
}

async function demarrer({ fils, carteGraphique }) {
  let raison = null;
  if (carteGraphique) raison = await obstacleCarteGraphique();
  const gpu = carteGraphique && !raison;
  importScripts(gpu ? "../lib/ort.webgpu.min.js" : "../lib/ort.wasm.min.js");
  ort.env.wasm.numThreads = fils;
  ort.env.wasm.wasmPaths = new URL("../lib/", self.location.href).href;
  if (gpu) {
    try {
      await creerSessions(["webgpu"]);
      return { fils: ort.env.wasm.numThreads, carteGraphique: true };
    } catch (e) {
      // Carte présente mais refusée par onnxruntime : on reste sur le processeur (même fichier)
      raison = "onnxruntime : " + String(e?.message || e).split("\n")[0].slice(0, 120);
    }
  }
  await creerSessions(["wasm"]);
  return { fils: ort.env.wasm.numThreads, carteGraphique: false, raison: carteGraphique ? raison : null };
}

async function inferer({ modele, donnees, dims }) {
  const s = sessions[modele];
  if (!s) throw new Error("Modèle inconnu : " + modele);
  const sortie = await s.run({ [s.inputNames[0]]: new ort.Tensor("float32", new Float32Array(donnees), dims) });
  const t = sortie[s.outputNames[0]];
  // Copie : le tableau rendu par onnxruntime peut pointer dans sa mémoire interne
  const copie = new Float32Array(t.data);
  return { donnees: copie.buffer, dims: t.dims };
}

// Une inférence à la fois : chacune utilise déjà tous les fils (ou la carte graphique)
let file = Promise.resolve();

self.onmessage = ({ data }) => {
  const { id, type } = data;
  const tache = type === "demarrer" ? demarrer(data) : (file = file.then(() => inferer(data), () => inferer(data)));
  tache
    .then((res) => self.postMessage({ id, ok: true, res }, res?.donnees ? [res.donnees] : []))
    .catch((e) => self.postMessage({ id, ok: false, erreur: e?.message || String(e) }));
};
