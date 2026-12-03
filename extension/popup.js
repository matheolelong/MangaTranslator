// Popup : réglages, activation par site, test de connexion, cache.
const $ = (id) => document.getElementById(id);

let reglages;
let domaineActuel = "";

function afficher(message, type = "") {
  const r = $("resultat");
  r.textContent = message;
  r.className = "resultat " + type;
}

async function sauver(cle, valeur) {
  reglages[cle] = valeur;
  await chrome.storage.local.set({ [cle]: valeur });
}

// ------------------------------------------------------------ site actuel

function majBoutonSite() {
  const bouton = $("site-bouton");
  const actif = reglages.sites.includes(domaineActuel);
  bouton.textContent = actif ? "Désactiver sur ce site" : "Activer sur ce site";
  bouton.classList.toggle("actif", actif);
}

async function initSite() {
  const [onglet] = await chrome.tabs.query({ active: true, currentWindow: true });
  const url = onglet?.url || "";
  if (url.startsWith("file:")) {
    domaineActuel = "fichiers-locaux"; // pour extension/test/page.html
    $("site-nom").textContent = "Fichiers locaux (file://)";
  } else if (/^https?:/.test(url)) {
    domaineActuel = MT.domaine(url);
    $("site-nom").textContent = domaineActuel;
  } else {
    $("site-nom").textContent = "Page non prise en charge";
    return;
  }
  $("site-bouton").disabled = false;
  majBoutonSite();
  $("site-bouton").addEventListener("click", async () => {
    const sites = reglages.sites.includes(domaineActuel)
      ? reglages.sites.filter((s) => s !== domaineActuel)
      : [...reglages.sites, domaineActuel];
    await sauver("sites", sites);
    majBoutonSite();
    $("site-info").textContent = reglages.sites.includes(domaineActuel)
      ? "Activé : la traduction démarre sur les onglets ouverts."
      : "Désactivé : les traductions sont retirées des onglets ouverts.";
  });
}

// ------------------------------------------------------------- réglages

function initChamps() {
  $("serveur").value = reglages.serveur;
  $("token").value = reglages.token;
  $("moteur").value = reglages.moteur;
  for (const p of MT.POLICES) {
    const o = document.createElement("option");
    o.value = o.textContent = p;
    o.style.fontFamily = `"${p}"`;
    $("police").append(o);
  }
  $("police").value = reglages.police;

  $("serveur").addEventListener("change", () => {
    const url = MT.nettoyerUrl($("serveur").value);
    $("serveur").value = url;
    sauver("serveur", url);
  });
  $("token").addEventListener("change", () => sauver("token", $("token").value.trim()));
  $("moteur").addEventListener("change", () => {
    sauver("moteur", $("moteur").value);
    $("moteur-info").textContent = "S'applique aux prochaines images (recharge la page pour tout retraduire).";
  });
  $("police").addEventListener("change", () => sauver("police", $("police").value));
  $("token-voir").addEventListener("click", () => {
    $("token").type = $("token").type === "password" ? "text" : "password";
  });
}

// ------------------------------------------------------- test connexion

async function appeler(url, options = {}) {
  const ctrl = new AbortController();
  const minuteur = setTimeout(() => ctrl.abort(), 8000);
  try {
    return await fetch(url, { ...options, signal: ctrl.signal, cache: "no-store" });
  } finally {
    clearTimeout(minuteur);
  }
}

async function etatTranslatorChrome() {
  if (!("Translator" in self)) return "absente (Chrome 138 ou plus récent requis)";
  try {
    const dispo = await Translator.availability({ sourceLanguage: "en", targetLanguage: "fr" });
    return {
      available: "prête",
      downloadable: "à télécharger (un bouton apparaîtra sur la page)",
      downloading: "téléchargement en cours",
      unavailable: "indisponible pour anglais → français",
    }[dispo] || dispo;
  } catch (e) {
    return "erreur : " + e.message;
  }
}

async function tester() {
  const bouton = $("tester");
  bouton.disabled = true;
  afficher("Test en cours…");
  // Les champs peuvent ne pas avoir déclenché « change » si on clique directement
  await sauver("serveur", MT.nettoyerUrl($("serveur").value));
  await sauver("token", $("token").value.trim());
  const base = reglages.serveur;
  const lignes = [];
  try {
    if (!/^https?:\/\//.test(base)) throw new Error("URL du serveur invalide");

    // 1. /health (sans token)
    let r;
    try {
      r = await appeler(base + "/health");
    } catch (e) {
      throw new Error(e.name === "AbortError" ? "Serveur injoignable (délai de 8 s dépassé)" : "Serveur injoignable : " + e.message);
    }
    if (!r.ok) throw new Error(`/health a répondu ${r.status}`);
    const sante = await r.json();
    lignes.push(`✔ Serveur joignable (version ${sante.version})`);

    // 2. Route protégée : 401 = mauvais token ; 400 = token accepté (requête vide volontaire)
    if (!reglages.token) throw new Error("Token vide");
    r = await appeler(base + "/ocr", {
      method: "POST",
      headers: { Authorization: "Bearer " + reglages.token, "Content-Type": "application/json" },
      body: "{}",
    });
    if (r.status === 401) throw new Error("Token refusé par le serveur");
    if (r.status !== 400) throw new Error(`/ocr a répondu ${r.status}`);
    lignes.push("✔ Token accepté");

    lignes.push("Traduction Chrome : " + (await etatTranslatorChrome()));
    afficher(lignes.join("\n"), "ok");
  } catch (e) {
    lignes.push("✘ " + e.message);
    afficher(lignes.join("\n"), "erreur");
  } finally {
    bouton.disabled = false;
  }
}

// --------------------------------------------------------------- cache

async function viderCache() {
  const tout = await chrome.storage.local.get(null);
  const cles = Object.keys(tout).filter((k) => k.startsWith("ocr:") || k.startsWith("tr:"));
  await chrome.storage.local.remove(cles);
  afficher(`Cache vidé (${cles.length} entrée${cles.length > 1 ? "s" : ""}).`, "ok");
}

// ---------------------------------------------------------------- départ

(async () => {
  reglages = await MT.reglages();
  initChamps();
  await initSite();
  $("tester").addEventListener("click", tester);
  $("vider").addEventListener("click", viderCache);
  document.body.dataset.pret = "1";
})();
