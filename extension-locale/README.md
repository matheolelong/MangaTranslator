# MangaTranslator sans serveur

La même extension que `extension/`, mais **sans serveur** : le texte des images est lu directement
dans Chrome, sur l'ordinateur du lecteur. Pas d'URL de serveur, pas de token, aucune image envoyée.
Icône **verte** (l'extension avec serveur garde l'icône bleue).

Toutes les fonctions de l'extension avec serveur sont là : activation par site, lecture en avance
(les images proches de l'écran d'abord), webtoons très hauts découpés en tranches, bulles coupées
entre deux images, « Traduire seulement les bulles », police, Alt+T, cache de 24 h, traduction Chrome
ou DeepL.

## Installation

1. `chrome://extensions` → activer le **mode développeur**.
2. « Charger l'extension non empaquetée » → choisir le dossier **`extension-locale`**.
3. Popup (icône verte) → « Tester » : le moteur démarre (1 à 3 s) et la traduction est vérifiée.
4. Ouvrir un site de lecture → « Activer sur ce site ».

Mise à jour : `git pull`, puis ↻ sur la carte de l'extension dans `chrome://extensions`.

Les deux extensions peuvent être installées en même temps, mais il ne faut pas les activer sur le
même site : chacune poserait ses traductions par-dessus l'autre.

## Traduction

- **Chrome** (par défaut) : API Translator intégrée à Chrome 138 et plus, gratuite, sur l'ordinateur.
- **DeepL** : il faut **sa propre clé** (gratuite sur <https://www.deepl.com/pro-api>, 500 000
  caractères par mois). Sans serveur, il n'y a pas de clé à prêter. La clé est envoyée directement
  à DeepL avec le texte à traduire.

## Vitesse

Le calcul se fait sur le processeur du lecteur, en WebAssembly : environ **2 à 3 fois plus lent** que
le serveur sur le même processeur. Mesuré sur un i3-7100 (2 cœurs) : ~1,2 s pour une page normale,
~9 s pour une page très chargée (49 lignes de texte). Un PC plus récent, avec plus de cœurs, va plus
vite. Le moteur démarre dès qu'une page d'un site activé s'ouvre (1 à 3 s, pendant que la page
charge ses images), puis reste prêt.

Mémoire : environ 500 Mo pour le moteur, tant que Chrome est ouvert.

**Carte graphique (case « Utiliser la carte graphique », essai)** : les modèles tournent alors sur la
carte graphique avec WebGPU (`lib/ort.webgpu.min.js`, chargé seulement dans ce cas). S'il n'y a pas
de carte utilisable, le processeur prend le relais et « Tester » en donne la raison. Cocher ou
décocher la case redémarre le moteur. Les résultats peuvent différer très légèrement de ceux du
serveur (calculs en virgule flottante faits autrement).

Essayé sans succès : les modèles « allégés » (int8, dynamiques ou calibrés sur de vraies bulles).
Le modèle de détection n'allait pas plus vite, et le modèle de lecture se trompait sur 60 à 75 %
des lignes (espaces perdus, O lus Q, ponctuation perdue). Gardés en float32.

## Comment ça marche

```
content.js ──► background.js (file de 4, cache 24 h, DeepL)
                   │  chrome.runtime.sendMessage { cible: "moteur" }
                   ▼
               offscreen.js (document hors écran, isolé) : télécharge l'image, la décode
                   │
                   ├─ moteur/moteur.js ──► moteur/inference.js (Worker, onnxruntime-web, plusieurs fils)
                   │        ▲                    modèles de détection et de lecture
                   │        │ tenseurs
                   ▼        │
               moteur/bac-a-sable.html (page sandbox) ──► 2 Workers moteur/ocr-travail.js
                    découpe des webtoons                    opencv.js : préparation, boîtes,
                                                            redressement ; puis traitement.js
```

- **`moteur/ocr-travail.js`** : portage JavaScript exact de RapidOCR 1.4.4 tel que le serveur
  l'utilise (`server/moteur.py`) : mêmes réglages, mêmes arrondis que Python.
- **`moteur/traitement.js`** : portage de `server/traitement.py` (mots collés avec la liste de
  wordninja, regroupement en bulles, casse, couleurs, bulle ou bruitage, tranches de webtoon).
- **Pourquoi une page sandbox ?** `opencv.js` utilise `new Function`, interdit dans les pages d'une
  extension Manifest V3 sauf dans une page « sandbox ». Cette page ne voit ni les API `chrome` ni
  les réglages : elle reçoit des pixels et rend du texte.
- **Pourquoi les modèles hors du bac à sable ?** Pour utiliser plusieurs fils, onnxruntime a besoin
  d'une page isolée (`crossOriginIsolated`, voir `cross_origin_*_policy` dans le manifeste), ce
  qu'une page sandbox ne peut pas être. Un seul travailleur d'inférence : deux travailleurs
  multi-fils font planter la page (chacun réserve sa mémoire partagée).

Le résultat est **identique au serveur** (texte, positions, couleurs, champ « bulle ») sur les
21 images de test : même modèles, même chaîne de traitement.

## Fichiers embarqués

`lib/` et `modeles/` sont copiés tels quels (versions et licences : `lib/LICENCES.md`), plus
`modeles/mots.txt.gz` (liste de mots de wordninja 2.0.0, MIT) et `modeles/caracteres.json`
(alphabet du modèle de lecture). Les modèles sont les mêmes que ceux du serveur
(`server/telecharger_modeles.py`). Pour changer de version d'une bibliothèque, refaire la
comparaison avec le serveur (ci-dessous) avant de committer.

## Tests

- `test/page.html` : la même page de test que l'extension avec serveur (bulles, cadres, webtoon
  chargé pendant le défilement, bulle coupée entre deux images). La servir en http
  (`python3 -m http.server` dans `test/`) et activer l'extension sur `127.0.0.1`.
- `test/ocr.html?mode=analyser&images=URL1,URL2` (page de l'extension :
  `chrome-extension://<id>/test/ocr.html?…`) : lit les images avec le moteur local et affiche le
  résultat brut en JSON, à comparer avec la réponse de `/ocr` du serveur. `&suite=1` : une image
  après l'autre, pour mesurer le temps d'une page seule. `&gpu=1` : avec la carte graphique.
  Sans carte, Chromium peut simuler WebGPU sur le processeur (très lent, juste pour vérifier) :
  `--enable-unsafe-webgpu --enable-features=Vulkan --use-vulkan=swiftshader --use-webgpu-adapter=swiftshader`.

Confidentialité : voir `CONFIDENTIALITE.md` (rien n'est envoyé, sauf le texte à DeepL si on le choisit).
