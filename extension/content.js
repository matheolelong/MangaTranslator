// Content script : détection des images et affichage des traductions (étapes 7 et 8).
(async () => {
  const r = await MT.reglages();
  if (!r.sites.includes(MT.domaine(location.hostname))) return; // site non activé : ne rien faire
  console.debug("[MangaTranslator] activé sur", location.hostname);
})();
