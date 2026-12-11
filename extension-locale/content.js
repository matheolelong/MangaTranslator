// Content script : détecte les images, demande l'OCR au service worker,
// et pose le texte par-dessus les bulles.
(() => {
  const COTE_MIN = 200;        // px, affichés ET réels
  const PARALLELE = 4;         // images traitées en même temps
  const AGRANDISSEMENT = 1.06; // bloc agrandi de 6 %
  const LOG = (...a) => console.debug("[MangaTranslator]", ...a);

  let actif = false;
  let reglages = null;
  let visible = true;
  const etats = new Map(); // img → { src, statut, calque, pastille, morceaux, … }
  const file = new Set();  // images en attente
  let enCours = 0;
  let observateurMutations = null;
  let observateurTaille = null;

  // ------------------------------------------------------------ activation

  function domaineActuel() {
    return location.protocol === "file:" ? "fichiers-locaux" : MT.domaine(location.hostname);
  }

  async function verifierActivation() {
    reglages = await MT.reglages();
    const doitEtreActif = reglages.sites.includes(domaineActuel());
    if (doitEtreActif && !actif) demarrer();
    else if (!doitEtreActif && actif) arreter();
  }

  function demarrer() {
    actif = true;
    LOG("activé sur", domaineActuel());
    // Préchauffage : le moteur OCR démarre pendant que la page charge ses images
    chrome.runtime.sendMessage({ type: "prechauffer" }).catch(() => {});
    observateurTaille = new ResizeObserver((entrees) => {
      for (const e of entrees) placer(e.target);
    });
    observateurMutations = new MutationObserver(surMutations);
    observateurMutations.observe(document.documentElement, {
      childList: true, subtree: true, attributes: true,
      attributeFilter: ["src", "srcset", "data-src", "style", "class"],
    });
    document.addEventListener("load", surChargement, true); // « load » des <img> (ne remonte pas : capture)
    window.addEventListener("resize", replacerTout);
    for (const img of document.images) examiner(img);
  }

  function arreter() {
    actif = false;
    observateurMutations?.disconnect();
    observateurTaille?.disconnect();
    document.removeEventListener("load", surChargement, true);
    window.removeEventListener("resize", replacerTout);
    for (const etat of etats.values()) etat.calque?.remove();
    etats.clear();
    // Un bouton d'activation encore affiché ne servirait plus : on le retire et on repartira de zéro
    if (bouton) {
      bouton.remove();
      bouton = null;
      traducteur = null;
    }
    file.clear();
    // Les jonctions seront relues : sinon, à la réactivation, elles passeraient pour déjà faites
    jonctionsFaites = new Map();
    LOG("désactivé");
  }

  // ------------------------------------------------------------- détection

  function surChargement(e) {
    if (e.target instanceof HTMLImageElement) examiner(e.target);
  }

  // Nos propres éléments (calques, mesureur) ne doivent pas relancer de travail
  function estANous(noeud) {
    const el = noeud instanceof Element ? noeud : noeud?.parentElement;
    return !!el?.closest?.(".mt-calque, .mt-mesure, .mt-bouton");
  }

  let replacementPrevu = false;
  function surMutations(mutations) {
    let utile = false;
    for (const m of mutations) {
      if (estANous(m.target)) continue;
      if (m.type === "attributes") {
        utile = true;
        if (m.target instanceof HTMLImageElement) examiner(m.target);
        continue;
      }
      for (const n of m.addedNodes) {
        if (estANous(n)) continue;
        utile = true;
        if (n instanceof HTMLImageElement) examiner(n);
        else if (n.querySelectorAll) for (const img of n.querySelectorAll("img")) examiner(img);
      }
      for (const n of m.removedNodes) if (!estANous(n)) utile = true;
    }
    // La mise en page a pu bouger : on replace les calques (au plus une fois par image affichée)
    if (utile && !replacementPrevu) {
      replacementPrevu = true;
      requestAnimationFrame(() => {
        replacementPrevu = false;
        replacerTout();
      });
    }
  }

  function eligible(img) {
    return img.isConnected && img.complete && img.naturalWidth >= COTE_MIN && img.naturalHeight >= COTE_MIN
      && img.offsetWidth >= COTE_MIN && img.offsetHeight >= COTE_MIN;
  }

  function examiner(img) {
    if (!actif) return;
    const etat = etats.get(img);
    const src = img.currentSrc || img.src;
    if (etat && etat.src === src) return; // déjà vue avec cette image
    if (!src || !eligible(img)) return;   // pas encore chargée ou trop petite : on attendra « load »
    if (etat) oublier(img);               // currentSrc a changé : on recommence
    const nouvel = { src, statut: "", calque: null };
    etats.set(img, nouvel);
    changerStatut(img, nouvel, "attente");
    file.add(img);
    pomper();
  }

  function oublier(img) {
    etats.get(img)?.calque?.remove();
    etats.delete(img);
    file.delete(img);
    observateurTaille.unobserve(img);
  }

  // ------------------------------------------------------ pastilles d'état

  const TITRES = {
    attente: "MangaTranslator : en attente",
    "en-cours": "MangaTranslator : lecture du texte…",
    traduction: "MangaTranslator : traduction…",
  };

  // Calque posé sur l'image dès sa détection : il porte la pastille, puis les bulles traduites
  function calqueDe(img, etat) {
    if (etat.calque) return etat.calque;
    const calque = document.createElement("div");
    calque.className = "mt-calque" + (visible ? "" : " mt-cache");
    calque.setAttribute("aria-hidden", "true");
    const pastille = document.createElement("div");
    pastille.className = "mt-pastille";
    // Seule une pastille rouge est cliquable (voir content.css) : un clic relance l'image
    pastille.addEventListener("click", (e) => {
      if (etats.get(img) !== etat || etat.statut !== "erreur") return;
      e.preventDefault();
      e.stopPropagation();
      oublier(img);
      examiner(img);
    });
    calque.append(pastille);
    etat.calque = calque;
    etat.pastille = pastille;
    etat.position = null;
    img.after(calque); // même parent : le calque défile avec l'image
    placer(img);
    observateurTaille.observe(img);
    return calque;
  }

  function changerStatut(img, etat, statut, erreur = "") {
    etat.statut = statut;
    etat.erreur = erreur;
    calqueDe(img, etat);
    etat.pastille.dataset.statut = statut;
    etat.pastille.title = statut === "erreur"
      ? `MangaTranslator : ${erreur}\nCliquer pour réessayer`
      : TITRES[statut] || "";
  }

  // --------------------------------------------- file de priorité (écran d'abord)

  function distanceEcran(img) {
    const r = img.getBoundingClientRect();
    if (r.bottom < 0) return -r.bottom;               // au-dessus
    if (r.top > innerHeight) return r.top - innerHeight; // en dessous
    return 0;                                          // visible
  }

  function prochaine() {
    let meilleure = null;
    let dMin = Infinity;
    for (const img of file) {
      if (!img.isConnected) {
        file.delete(img);
        continue;
      }
      const d = distanceEcran(img);
      if (d < dMin) {
        dMin = d;
        meilleure = img;
      }
    }
    return meilleure;
  }

  function pomper() {
    while (actif && enCours < PARALLELE && file.size) {
      const img = prochaine();
      if (!img) return;
      file.delete(img);
      enCours++;
      traiter(img).finally(() => {
        enCours--;
        pomper();
      });
    }
  }

  // ------------------------------------------------------------- traitement

  async function srcEnvoyable(src) {
    // Une URL blob: n'existe que dans la page : on la convertit en data: URL
    if (!src.startsWith("blob:")) return src;
    const blob = await (await fetch(src)).blob();
    return new Promise((ok, ko) => {
      const lecteur = new FileReader();
      lecteur.onload = () => ok(lecteur.result);
      lecteur.onerror = () => ko(lecteur.error);
      lecteur.readAsDataURL(blob);
    });
  }

  async function traiter(img) {
    const etat = etats.get(img);
    if (!etat) return;
    changerStatut(img, etat, "en-cours");
    try {
      const src = await srcEnvoyable(etat.src);
      etat.srcEnvoye = src;
      const rep = await chrome.runtime.sendMessage({ type: "ocr", src, page: location.href });
      if (etats.get(img) !== etat) return; // image changée entre-temps
      if (!rep?.ok) throw new Error(rep?.erreur || "pas de réponse du service worker");
      etat.W = rep.res.width;
      etat.H = rep.res.height;
      changerStatut(img, etat, "traduction");
      // Pas attendu : la traduction (qui peut attendre un clic sur le bouton d'activation)
      // ne doit pas bloquer l'OCR des images suivantes
      afficherTraduction(img, etat, rep.res.blocks);
    } catch (e) {
      if (etats.get(img) !== etat) return;
      changerStatut(img, etat, "erreur", e.message);
      console.warn("[MangaTranslator] erreur sur", etat.src.slice(0, 120), ":", e.message);
    }
  }

  async function afficherTraduction(img, etat, blocks) {
    etat.aTraduire = blocks;
    etat.morceaux = [];
    await traduireBlocs(etat);
    if (etats.get(img) !== etat) return; // image changée ou extension désactivée entre-temps
    changerStatut(img, etat, "fini");
    rendre(img);
    chercherToutesJonctions();
  }

  // Réglage « seulement les bulles ». Un bloc sans « bulle » (ne devrait pas arriver) : gardé.
  function aGarder(bloc) {
    return !reglages.bullesSeules || bloc.bulle !== false;
  }

  // Traduit les blocs voulus par le réglage ; les autres attendent qu'on le désactive
  async function traduireBlocs(etat) {
    const blocs = etat.aTraduire.filter(aGarder);
    if (!blocs.length) return;
    etat.aTraduire = etat.aTraduire.filter((b) => !blocs.includes(b));
    const textes = await traduire(blocs.map((b) => b.text));
    etat.morceaux.push(...blocs.map((b, i) => morceau(b, textes[i], etat.W, etat.H)).filter(Boolean));
  }

  // Réglage changé dans le popup : on met à jour la page sans relire les images
  function changerBullesSeules() {
    for (const [img, etat] of etats) {
      rendre(img);
      if (etat.aTraduire?.some(aGarder)) traduireBlocs(etat).then(() => rendre(img));
    }
  }

  // ------------------------------------------------------------ traduction

  // « I CAN'T BELIEVE IT. YOU CAME! » → « I can't believe it. You came! »
  // (le traducteur comprend mal un texte tout en capitales)
  function cassePhrase(texte) {
    if (!/[A-Z]/.test(texte) || /[a-z]/.test(texte)) return texte; // pas tout en majuscules
    let majuscule = true;
    let res = "";
    for (const c of texte.toLowerCase()) {
      if (majuscule && c.toLowerCase() !== c.toUpperCase()) {
        res += c.toUpperCase();
        majuscule = false;
      } else {
        res += c;
      }
      if (".!?".includes(c)) majuscule = true;
    }
    return res.replace(/\bi\b/g, "I"); // « i », « i'm », « i'll » → « I »…
  }

  const avertis = new Set();
  function avertir(message) {
    if (avertis.has(message)) return;
    avertis.add(message);
    console.warn("[MangaTranslator]", message);
  }

  // Renvoie les traductions françaises (le texte anglais en cas d'échec, pour ne rien perdre)
  async function traduire(textes) {
    const moteur = reglages.moteur === "deepl" ? "deepl" : "chrome";
    const sources = textes.map(cassePhrase);
    const cles = sources.map((t) => `tr:${moteur}:${MT.empreinte(t)}`);
    const cache = await chrome.storage.local.get(cles);
    const resultat = sources.map((t, i) => (cache[cles[i]]?.s === t ? cache[cles[i]].t : null));
    const manquants = [...new Set(sources.filter((t, i) => resultat[i] === null && t.trim()))];
    if (manquants.length) {
      try {
        const traductions = moteur === "deepl" ? await viaDeepL(manquants) : await viaChrome(manquants);
        const parTexte = new Map(manquants.map((t, i) => [t, traductions[i]]));
        const aStocker = {};
        sources.forEach((t, i) => {
          if (resultat[i] !== null || !parTexte.get(t)) return;
          resultat[i] = parTexte.get(t);
          aStocker[cles[i]] = { s: t, t: resultat[i], d: Date.now() }; // d : date, pour le nettoyage du cache
        });
        await chrome.storage.local.set(aStocker);
      } catch (e) {
        avertir(`traduction ${moteur === "deepl" ? "DeepL" : "Chrome"} impossible, texte anglais affiché : ${e.message}`);
      }
    }
    return resultat.map((t, i) => t ?? sources[i]);
  }

  async function viaDeepL(textes) {
    const rep = await chrome.runtime.sendMessage({ type: "traduire", textes });
    if (!rep?.ok) throw new Error(rep?.erreur || "pas de réponse du service worker");
    return rep.traductions;
  }

  async function viaChrome(textes) {
    const t = await traducteurChrome();
    return Promise.all(textes.map((x) => t.translate(x)));
  }

  // --- API Translator intégrée à Chrome (138+) : un seul traducteur pour la page
  const LANGUES = { sourceLanguage: "en", targetLanguage: "fr" };
  let traducteur = null; // promesse
  let bouton = null;

  function traducteurChrome() {
    traducteur ||= creerTraducteur();
    return traducteur;
  }

  async function creerTraducteur() {
    if (!("Translator" in self)) {
      avis("Traduction Chrome indisponible (Chrome 138 ou plus récent requis). Choisis DeepL dans le popup ou mets Chrome à jour.");
      throw new Error("API Translator absente de ce Chrome");
    }
    const dispo = await Translator.availability(LANGUES);
    LOG("Translator.availability :", dispo);
    if (dispo === "available") return Translator.create(LANGUES);
    if (dispo === "unavailable") {
      avis("Chrome ne sait pas traduire de l'anglais vers le français sur cet ordinateur. Choisis DeepL dans le popup.");
      throw new Error("anglais → français indisponible dans Chrome");
    }
    // « downloadable » ou « downloading » : le premier create() exige un clic
    return new Promise((ok) => boutonActivation(ok));
  }

  function boutonActivation(ok) {
    bouton = document.createElement("button");
    bouton.type = "button";
    bouton.className = "mt-bouton";
    bouton.textContent = "Activer la traduction (téléchargement unique)";
    const b = bouton;
    b.addEventListener("click", async () => {
      if (b.disabled) return;
      b.disabled = true;
      b.textContent = "Téléchargement du modèle de traduction…";
      try {
        const t = await Translator.create({
          ...LANGUES,
          monitor(m) {
            m.addEventListener("downloadprogress", (e) => {
              b.textContent = `Téléchargement du modèle de traduction… ${Math.round(e.loaded * 100)} %`;
            });
          },
        });
        b.remove();
        if (bouton === b) bouton = null;
        ok(t);
      } catch (e) {
        b.disabled = false;
        b.textContent = "Échec du téléchargement, cliquer pour réessayer";
        avertir("Translator.create : " + e.message);
      }
    });
    document.documentElement.append(b);
  }

  // Message flottant, fermé d'un clic
  function avis(texte) {
    if (avertis.has(texte)) return;
    avertis.add(texte);
    const a = document.createElement("button");
    a.type = "button";
    a.className = "mt-bouton mt-avis";
    a.textContent = texte + " ✕";
    a.addEventListener("click", () => a.remove());
    document.documentElement.append(a);
  }

  // -------------------------------------------------------------- affichage

  let mesureur = null;
  function mesurer() {
    if (!mesureur || !mesureur.isConnected) {
      mesureur = document.createElement("div");
      mesureur.className = "mt-mesure";
      document.documentElement.append(mesureur);
    }
    return mesureur;
  }

  // Plus grande police (en px de l'image d'origine) qui fait tenir le texte dans le bloc
  function taillePolice(texte, largeur, hauteur) {
    // scrollWidth/scrollHeight sont des entiers : on mesure dans une boîte entière
    largeur = Math.floor(largeur);
    hauteur = Math.floor(hauteur);
    const m = mesurer();
    m.style.setProperty("font-family", `"${reglages.police}", sans-serif`, "important");
    m.style.setProperty("width", largeur + "px", "important");
    m.textContent = texte;
    let bas = 4;
    let haut = Math.max(bas, Math.min(hauteur, 200));
    for (let i = 0; i < 9 && haut - bas > 0.5; i++) {
      const milieu = (bas + haut) / 2;
      m.style.setProperty("font-size", milieu + "px", "important");
      if (m.scrollHeight <= hauteur && m.scrollWidth <= largeur) bas = milieu;
      else haut = milieu;
    }
    return bas;
  }

  // Un « morceau » = un bloc prêt à afficher, en pixels de l'image d'origine (W × H).
  // brut = la boîte lue par l'OCR (sert à retirer les doublons des jonctions).
  function morceau(b, texte, W, H) {
    if (!texte) return null;
    const w = b.w * AGRANDISSEMENT;
    const h = b.h * AGRANDISSEMENT;
    const x = b.x - (w - b.w) / 2;
    const y = b.y - (h - b.h) / 2;
    const police = taillePolice(texte, w, h);
    return { x, y, w, h, W, H, texte, cqw: (police / W) * 100, bg: b.bg, fg: b.fg, brut: b };
  }

  function recouvrement(a, b) {
    const ix = Math.max(0, Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x));
    const iy = Math.max(0, Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y));
    return (ix * iy) / Math.max(1, a.w * a.h);
  }

  function rendre(img) {
    const etat = etats.get(img);
    if (!etat || etat.statut !== "fini") return;
    const exclusions = etat.exclusions || [];
    // Les blocs lus dans l'image mais coupés par une jonction sont remplacés par la bulle entière
    const propres = etat.morceaux.filter((m) => !exclusions.some((z) => recouvrement(m.brut, z) > 0.3));
    const tous = [...propres, ...(etat.morceauxJonction || [])].filter((m) => aGarder(m.brut));

    const calque = calqueDe(img, etat);
    for (const ancien of calque.querySelectorAll(".mt-bloc")) ancien.remove();
    for (const m of tous) {
      const div = document.createElement("div");
      div.className = "mt-bloc";
      div.lang = "fr";
      div.textContent = m.texte;
      const s = div.style;
      s.setProperty("left", (m.x / m.W) * 100 + "%", "important");
      s.setProperty("top", (m.y / m.H) * 100 + "%", "important");
      s.setProperty("width", (m.w / m.W) * 100 + "%", "important");
      s.setProperty("height", (m.h / m.H) * 100 + "%", "important");
      s.setProperty("font-size", m.cqw + "cqw", "important"); // suit la largeur affichée
      s.setProperty("font-family", `"${reglages.police}", sans-serif`, "important");
      s.setProperty("background", m.bg, "important");
      s.setProperty("color", m.fg, "important");
      calque.append(div);
    }
  }

  // Nouvelle police choisie dans le popup : on recalcule les tailles et on réaffiche
  function changerPolice() {
    const tous = [];
    for (const e of etats.values()) {
      if (e.statut === "fini") tous.push(...e.morceaux, ...(e.morceauxJonction || []));
    }
    for (const m of tous) if (!m.jumeau) m.cqw = (taillePolice(m.texte, m.w, m.h) / m.W) * 100;
    for (const m of tous) if (m.jumeau) m.cqw = m.jumeau.cqw; // les 2 moitiés d'une bulle coupée
    for (const img of etats.keys()) rendre(img);
  }

  // ------------------------------------------- texte coupé entre deux images

  // Images terminées collées l'une sous l'autre (même largeur, même position horizontale) :
  // on les trie par position verticale et on compare chaque image à la suivante.
  function chercherToutesJonctions() {
    const finies = [];
    for (const [img, etat] of etats) {
      if (etat.statut !== "fini" || !img.isConnected) continue;
      const r = img.getBoundingClientRect();
      if (r.height > 0) finies.push({ img, r });
    }
    finies.sort((a, b) => a.r.top - b.r.top);
    for (let i = 0; i < finies.length; i++) {
      const a = finies[i];
      for (let j = i + 1; j < finies.length && finies[j].r.top <= a.r.bottom + 3; j++) {
        const b = finies[j];
        if (Math.abs(a.r.left - b.r.left) <= 3 && Math.abs(a.r.width - b.r.width) <= 3
          && Math.abs(b.r.top - a.r.bottom) <= 3) {
          lireJonction(a.img, b.img);
        }
      }
    }
  }

  let jonctionsFaites = new Map(); // clé → "en-cours" | "faite" | nombre d'échecs (remise à zéro par arreter())

  function nomImage(img) {
    const i = [...document.images].indexOf(img);
    return `image n°${i + 1}${img.alt ? ` (${img.alt})` : ""}`;
  }

  async function lireJonction(haut, bas) {
    const eH = etats.get(haut);
    const eB = etats.get(bas);
    const cle = eH.src + "|" + eB.src;
    // Une réponse arrivée après une désactivation s'inscrit dans l'ancienne liste, pas dans la nouvelle
    const faites = jonctionsFaites;
    const deja = faites.get(cle);
    if (deja === "en-cours" || deja === "faite" || deja >= 2) return;
    faites.set(cle, "en-cours");
    let rep;
    try {
      rep = await chrome.runtime.sendMessage({ type: "jonction", haut: eH.srcEnvoye, bas: eB.srcEnvoye });
    } catch (e) {
      rep = { ok: false, erreur: e.message };
    }
    if (!rep?.ok) {
      const echecs = (typeof deja === "number" ? deja : 0) + 1;
      faites.set(cle, echecs);
      console.warn(`[MangaTranslator] jonction ${nomImage(haut)} / ${nomImage(bas)} illisible (essai ${echecs}/2) :`, rep?.erreur);
      if (echecs < 2) setTimeout(chercherToutesJonctions, 3000);
      return;
    }
    faites.set(cle, "faite");
    LOG(`jonction ${nomImage(haut)} / ${nomImage(bas)} : ${rep.res.blocks.length} bulle(s) coupée(s)`);
    if (etats.get(haut) !== eH || etats.get(bas) !== eB || !rep.res.blocks.length) return;
    const { blocks, hautW, hautH, basW, basH } = rep.res;
    const echelle = hautW / basW;
    const textes = await traduire(blocks.map((b) => b.text));
    blocks.forEach((b, i) => {
      // Bulle entière en pixels de l'image du haut (elle dépasse en dessous)
      const m = morceau(b, textes[i], hautW, hautH);
      if (!m) return;
      // La même bulle vue depuis l'image du bas (y négatif : elle dépasse au-dessus)
      const conv = (r) => ({ x: r.x / echelle, y: (r.y - hautH) / echelle, w: r.w / echelle, h: r.h / echelle });
      const mBas = { ...m, ...conv(m), W: basW, H: basH, jumeau: m };
      (eH.morceauxJonction ||= []).push(m);
      (eB.morceauxJonction ||= []).push(mBas);
      (eH.exclusions ||= []).push(b);
      (eB.exclusions ||= []).push(conv(b));
    });
    rendre(haut);
    rendre(bas);
  }

  // Place le calque exactement sur la zone de contenu de l'image
  function placer(img) {
    const etat = etats.get(img);
    const calque = etat?.calque;
    if (!calque) return;
    if (!img.isConnected) {
      calque.remove();
      etats.delete(img);
      return;
    }
    if (calque.previousSibling !== img) img.after(calque);
    const cs = getComputedStyle(img);
    const gauche = parseFloat(cs.borderLeftWidth) + parseFloat(cs.paddingLeft);
    const haut = parseFloat(cs.borderTopWidth) + parseFloat(cs.paddingTop);
    const droite = parseFloat(cs.borderRightWidth) + parseFloat(cs.paddingRight);
    const bas = parseFloat(cs.borderBottomWidth) + parseFloat(cs.paddingBottom);
    const z = parseInt(cs.zIndex, 10);
    const position = [
      img.offsetLeft + gauche, img.offsetTop + haut,
      img.offsetWidth - gauche - droite, img.offsetHeight - haut - bas,
      Number.isFinite(z) ? z + 1 : 1,
    ];
    const cle = position.join(",");
    if (etat.position === cle) return; // rien n'a bougé : on ne touche pas au DOM
    etat.position = cle;
    const s = calque.style;
    s.setProperty("left", position[0] + "px", "important");
    s.setProperty("top", position[1] + "px", "important");
    s.setProperty("width", position[2] + "px", "important");
    s.setProperty("height", position[3] + "px", "important");
    s.setProperty("z-index", String(position[4]), "important");
  }

  function replacerTout() {
    for (const img of etats.keys()) placer(img);
    // Des images trop petites ou cachées ont pu devenir visibles
    for (const img of document.images) if (!etats.has(img)) examiner(img);
    // La mise en page a pu coller deux images l'une sous l'autre
    chercherToutesJonctions();
  }

  // ------------------------------------------------------------- messages

  chrome.runtime.onMessage.addListener((msg) => {
    if (msg?.type === "basculer" && actif) {
      visible = !visible;
      for (const etat of etats.values()) etat.calque?.classList.toggle("mt-cache", !visible);
    }
  });

  chrome.storage.onChanged.addListener((changements, zone) => {
    if (zone !== "local") return;
    if (changements.sites) verifierActivation();
    if (changements.police && reglages) {
      reglages.police = changements.police.newValue;
      if (actif) changerPolice();
    }
    if (changements.bullesSeules && reglages) {
      reglages.bullesSeules = changements.bullesSeules.newValue === true;
      if (actif) changerBullesSeules();
    }
    if (changements.moteur && reglages) reglages.moteur = changements.moteur.newValue;
  });

  verifierActivation();
})();
