// Service worker : téléchargement des images + appels au serveur OCR (étape 6).
importScripts("commun.js");

// Alt+T : relayé au content script de l'onglet actif
chrome.commands.onCommand.addListener(async (commande) => {
  if (commande !== "basculer") return;
  const [onglet] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (onglet?.id) chrome.tabs.sendMessage(onglet.id, { type: "basculer" }).catch(() => {});
});
