// Page de test : ?images=url1,url2 → lit chaque image avec le moteur local, résultat dans window.RESULTAT
(async () => {
  const sortie = document.getElementById("sortie");
  const urls = (new URLSearchParams(location.search).get("images") || "").split(",").filter(Boolean);
  const res = { moteurs: MoteurOCR.nombreMoteurs(), images: {} };
  try {
    let t = performance.now();
    await MoteurOCR.pret();
    res.demarrage = Math.round(performance.now() - t);
    res.fils = MoteurOCR.fils();
    res.info = MoteurOCR.info();
    console.log("moteur prêt en", res.demarrage, "ms :", JSON.stringify(res.info));
    // ?suite=1 : une image après l'autre (temps d'une page seule, sans file d'attente)
    if (new URLSearchParams(location.search).get("suite")) {
      const analyse = new URLSearchParams(location.search).get("mode") === "analyser";
      for (const u of urls) {
        const bitmap = await createImageBitmap(await (await fetch(u)).blob(), { colorSpaceConversion: "none", premultiplyAlpha: "none" });
        const d = performance.now();
        res.images[u] = analyse ? { ...(await MoteurOCR.analyser(bitmap)) } : { lignes: await MoteurOCR.lignes(bitmap) };
        res.images[u].ms = Math.round(performance.now() - d);
      }
      urls.length = 0;
    }
    t = performance.now();
    await Promise.all(urls.map(async (u) => {
      const blob = await (await fetch(u)).blob();
      const bitmap = await createImageBitmap(blob, { colorSpaceConversion: "none", premultiplyAlpha: "none" });
      const d = performance.now();
      const analyse = new URLSearchParams(location.search).get("mode") === "analyser";
      res.images[u] = analyse ? { ...(await MoteurOCR.analyser(bitmap)), ms: 0 } : { lignes: await MoteurOCR.lignes(bitmap), ms: 0 };
      res.images[u].ms = Math.round(performance.now() - d);
    }));
    res.total = Math.round(performance.now() - t);
  } catch (e) {
    res.erreur = e.message || String(e);
  }
  window.RESULTAT = res;
  sortie.textContent = JSON.stringify(res, null, 1);
  sortie.dataset.fini = "1";
})();
