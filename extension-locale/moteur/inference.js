// Travailleur d'inférence : fait tourner les deux modèles (détection, lecture) avec onnxruntime-web,
// sur plusieurs fils. Il vit dans le document hors écran (isolé, donc SharedArrayBuffer permis),
// pas dans le bac à sable : là-bas, un seul fil est possible. Les travailleurs du bac à sable lui
// envoient des tenseurs déjà préparés et reçoivent la sortie brute du modèle.
/* global ort */
importScripts("../lib/ort.wasm.min.js");

const sessions = {};

async function demarrer({ fils }) {
  ort.env.wasm.numThreads = fils;
  ort.env.wasm.wasmPaths = new URL("../lib/", self.location.href).href;
  const options = { executionProviders: ["wasm"], graphOptimizationLevel: "all" };
  const charger = async (nom) => {
    const octets = await (await fetch(new URL(`../modeles/en_${nom}.onnx`, self.location.href))).arrayBuffer();
    sessions[nom] = await ort.InferenceSession.create(new Uint8Array(octets), options);
  };
  await Promise.all([charger("det"), charger("rec")]);
  return { fils: ort.env.wasm.numThreads };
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

// Une inférence à la fois : chacune utilise déjà tous les fils
let file = Promise.resolve();

self.onmessage = ({ data }) => {
  const { id, type } = data;
  const tache = type === "demarrer" ? demarrer(data) : (file = file.then(() => inferer(data), () => inferer(data)));
  tache
    .then((res) => self.postMessage({ id, ok: true, res }, res?.donnees ? [res.donnees] : []))
    .catch((e) => self.postMessage({ id, ok: false, erreur: e?.message || String(e) }));
};
