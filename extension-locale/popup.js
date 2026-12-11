// Popup : réglages, activation par site, test du moteur et des traductions, cache.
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
  const basculerSite = async () => {
    const sites = reglages.sites.includes(domaineActuel)
      ? reglages.sites.filter((s) => s !== domaineActuel)
      : [...reglages.sites, domaineActuel];
    await sauver("sites", sites);
    majBoutonSite();
    $("site-info").textContent = reglages.sites.includes(domaineActuel)
      ? "Activé : la traduction démarre sur les onglets ouverts."
      : "Désactivé : les traductions sont retirées des onglets ouverts.";
  };
  // Rien n'est envoyé tant qu'aucun site n'est activé : l'accord est demandé juste avant le premier
  $("site-bouton").addEventListener("click", () => {
    if (reglages.consentement || reglages.sites.includes(domaineActuel)) return basculerSite();
    $("consentement").hidden = false;
  });
  $("accepter").addEventListener("click", async () => {
    $("consentement").hidden = true;
    await sauver("consentement", true);
    await basculerSite();
  });
  $("refuser").addEventListener("click", () => {
    $("consentement").hidden = true;
    $("site-info").textContent = "Refusé : le site reste désactivé.";
  });
}

// ------------------------------------------------------------- réglages

function initChamps() {
  $("moteur").value = reglages.moteur;
  $("cle-deepl").value = reglages.cleDeepl;
  majBlocDeepl();
  for (const p of MT.POLICES) {
    const o = document.createElement("option");
    o.value = o.textContent = p;
    o.style.fontFamily = `"${p}"`;
    $("police").append(o);
  }
  $("police").value = reglages.police;
  $("bulles-seules").checked = reglages.bullesSeules === true;
  $("carte-graphique").checked = reglages.carteGraphique === true;

  $("moteur").addEventListener("change", () => {
    sauver("moteur", $("moteur").value);
    majBlocDeepl();
    $("moteur-info").textContent = "S'applique aux prochaines images (recharge la page pour tout retraduire).";
  });
  $("police").addEventListener("change", () => sauver("police", $("police").value));
  $("bulles-seules").addEventListener("change", () => sauver("bullesSeules", $("bulles-seules").checked));
  $("carte-graphique").addEventListener("change", async () => {
    await sauver("carteGraphique", $("carte-graphique").checked);
    await chrome.runtime.sendMessage({ type: "redemarrer-moteur" }).catch(() => {});
    tester(); // on montre tout de suite ce que le moteur utilise avec le nouveau réglage
  });
  $("cle-deepl").addEventListener("change", async () => {
    await sauver("cleDeepl", $("cle-deepl").value.trim());
    majBlocDeepl();
  });
  $("cle-deepl-voir").addEventListener("click", () => {
    $("cle-deepl").type = $("cle-deepl").type === "password" ? "text" : "password";
  });
}

function majBlocDeepl() {
  $("bloc-deepl").hidden = $("moteur").value !== "deepl";
  $("cle-deepl-info").textContent = reglages.cleDeepl
    ? "Ta clé est envoyée directement à DeepL avec le texte à traduire."
    : "Sans clé, DeepL ne peut pas traduire : la version sans serveur n'a pas de clé à prêter.";
}

// --------------------------------------------------------------- test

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

// Vérifie la clé perso avec /v2/usage (ne consomme pas de caractères)
async function etatCleDeepl(cle) {
  try {
    const r = await appeler(MT.urlDeepl(cle) + "/v2/usage", { headers: { Authorization: "DeepL-Auth-Key " + cle } });
    if (r.status === 403) return "✘ Clé DeepL refusée";
    if (!r.ok) return `✘ Clé DeepL : erreur ${r.status}`;
    const u = await r.json();
    const fmt = (n) => Number(n).toLocaleString("fr-FR");
    return `✔ Clé DeepL acceptée (${fmt(u.character_count)} / ${fmt(u.character_limit)} caractères ce mois-ci)`;
  } catch (e) {
    return "✘ DeepL injoignable : " + (e.name === "AbortError" ? "délai dépassé" : e.message);
  }
}

async function tester() {
  const bouton = $("tester");
  bouton.disabled = true;
  afficher("Test en cours… (le premier démarrage du moteur prend quelques secondes)");
  // Le champ peut ne pas avoir déclenché « change » si on clique directement
  await sauver("cleDeepl", $("cle-deepl").value.trim());
  majBlocDeepl();
  const lignes = [];
  let ok = true;
  try {
    const rep = await chrome.runtime.sendMessage({ type: "etat-moteur" });
    if (!rep?.ok) throw new Error(rep?.erreur || "pas de réponse");
    const s = (rep.res.ms / 1000).toLocaleString("fr-FR", { maximumFractionDigits: 1 });
    const fils = rep.res.fils > 1 ? `${rep.res.fils} fils de calcul` : "1 fil de calcul";
    const sur = rep.res.carteGraphique ? "carte graphique" : `processeur, ${fils}`;
    lignes.push(`✔ Moteur OCR prêt sur cet ordinateur (${sur}, ${s} s)`);
    if (rep.res.raison) lignes.push(`Carte graphique non utilisée : ${rep.res.raison}`);
  } catch (e) {
    ok = false;
    lignes.push("✘ Moteur OCR : " + e.message);
  }
  lignes.push("Traduction Chrome : " + (await etatTranslatorChrome()));
  if (reglages.cleDeepl) {
    const etat = await etatCleDeepl(reglages.cleDeepl);
    if (etat.startsWith("✘") && reglages.moteur === "deepl") ok = false;
    lignes.push(etat);
  } else if (reglages.moteur === "deepl") {
    ok = false;
    lignes.push("✘ DeepL choisi mais aucune clé : mets ta clé DeepL ci-dessus");
  }
  afficher(lignes.join("\n"), ok ? "ok" : "erreur");
  bouton.disabled = false;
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
