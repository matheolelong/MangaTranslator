// Remplace l'API chrome.* des extensions par des messages vers l'app (objet mtPont
// ajouté par addWebMessageListener). Seuls les morceaux utilisés par content.js existent.
// Les réponses arrivent sous la forme { id, r } ou { id, erreur } ; l'app envoie aussi
// des événements { evenement: "stockage" | "message", … }.
function mtCreerChrome(pont) {
  let numero = 0;
  const attente = new Map();
  const ecouteursStockage = [];
  const ecouteursMessages = [];

  pont.onmessage = (e) => {
    let m;
    try {
      m = JSON.parse(e.data);
    } catch {
      return;
    }
    if (m.id !== undefined) {
      const p = attente.get(m.id);
      if (!p) return;
      attente.delete(m.id);
      if (m.erreur !== undefined) p.ko(new Error(m.erreur));
      else p.ok(m.r);
    } else if (m.evenement === "stockage") {
      for (const f of ecouteursStockage) {
        try {
          f(m.changements, "local");
        } catch (err) {
          console.error("[MangaTranslator]", err);
        }
      }
    } else if (m.evenement === "message") {
      for (const f of ecouteursMessages) {
        try {
          f(m.msg, {}, () => {});
        } catch (err) {
          console.error("[MangaTranslator]", err);
        }
      }
    }
  };

  function appel(type, donnees) {
    return new Promise((ok, ko) => {
      const id = ++numero;
      attente.set(id, { ok, ko });
      pont.postMessage(JSON.stringify({ id, type, ...donnees }));
    });
  }

  // get(null | "cle" | ["cles"] | { cle: défaut })
  function cles(arg) {
    if (arg == null) return null;
    if (typeof arg === "string") return [arg];
    if (Array.isArray(arg)) return arg;
    return Object.keys(arg);
  }

  return {
    _appel: appel, // pour mtCreerTranslator
    runtime: {
      sendMessage: (msg) => appel("message", { msg }),
      onMessage: { addListener: (f) => ecouteursMessages.push(f) },
    },
    storage: {
      local: {
        async get(arg) {
          const r = (await appel("lire", { cles: cles(arg) })) || {};
          if (arg && typeof arg === "object" && !Array.isArray(arg)) return { ...arg, ...r };
          return r;
        },
        async set(valeurs) {
          await appel("ecrire", { valeurs });
        },
      },
      onChanged: { addListener: (f) => ecouteursStockage.push(f) },
    },
  };
}

// Remplaçant de l'API Translator de Chrome (absente de la WebView), branché sur ML Kit
// dans l'app. Même forme que l'API : availability(), create({ monitor }), translate().
function mtCreerTranslator(chrome) {
  const appel = chrome._appel;
  return {
    availability: () => appel("traducteur", { action: "dispo" }),
    async create(options = {}) {
      const suivi = new EventTarget();
      options.monitor?.(suivi);
      await appel("traducteur", { action: "preparer" });
      // ML Kit ne donne pas l'avancement : un seul événement, à la fin
      const fin = new Event("downloadprogress");
      Object.defineProperty(fin, "loaded", { value: 1 });
      suivi.dispatchEvent(fin);
      return {
        translate: (texte) => appel("traducteur", { action: "traduire", texte: String(texte) }),
        destroy() {},
      };
    },
  };
}
