# MangaTranslator

Extension Chrome perso qui traduit en français le texte anglais des images d'un site
(scans manga / manhwa / webtoon) et pose la traduction **par-dessus** le texte d'origine.

- **Lecture du texte (OCR)** : sur le serveur Debian, sur le processeur (RapidOCR).
- **Traduction** : dans Chrome, avec l'API Translator intégrée (gratuite, sans quota, sur le PC).
  DeepL est possible en option, via le serveur.
- Les images sont traitées en avance, les plus proches de l'écran d'abord, 4 à la fois :
  quand on fait défiler la page, les suivantes sont déjà traduites.
- Une page déjà lue s'affiche instantanément : l'extension garde ses traductions 24 h, et le
  serveur garde ses lectures en mémoire 24 h (rien n'est écrit sur son disque).

Hors périmètre : images dans un `<canvas>` ou en image de fond CSS, onomatopées très stylisées.

```
server/            serveur OCR (Python, FastAPI)
extension/         extension Chrome (Manifest V3, JavaScript simple, sans build)
extension-locale/  la même extension, sans serveur : OCR dans Chrome (icône verte)
```

**Version sans serveur** : `extension-locale/` lit le texte des images directement dans Chrome
(mêmes modèles, mêmes résultats que le serveur, en plus lent). Pas d'URL ni de token ; DeepL
demande sa propre clé. Voir [`extension-locale/README.md`](extension-locale/README.md).

---

## 1. Serveur OCR

### Installation et mise à jour

Sur le serveur, dans le dossier du dépôt :

```bash
sudo bash server/install.sh
```

Le script :

1. crée l'utilisateur système `manga-translator` ;
2. copie le code dans `/opt/manga-translator` ;
3. crée un environnement Python (venv) avec les dépendances ;
4. télécharge les modèles OCR anglais ;
5. génère un **token** aléatoire dans `/opt/manga-translator/.env` (une seule fois) ;
6. installe et démarre le service systemd `manga-translator` (port local 8790,
   redémarrage automatique) ;
7. ajoute l'accès HTTPS `/manga` dans Caddy s'il n'y est pas encore ;
8. affiche **l'URL du serveur et le token** à mettre dans l'extension.

Pour une **mise à jour** : `git pull`, puis relancer le même script. Le token et la clé DeepL
sont gardés.

### Commandes utiles

```bash
systemctl status manga-translator          # état du service
journalctl -u manga-translator -f          # logs en direct (taille, nb de bulles, temps par image)
sudo systemctl restart manga-translator    # redémarrer (après un changement de .env)
sudo systemctl stop manga-translator       # arrêter
sudo grep MT_TOKEN /opt/manga-translator/.env   # revoir le token
```

### Token de test (Chrome Web Store)

Un second token, à part, pour la personne de Google qui vérifie l'extension :

```bash
sudo bash server/token-test.sh activer   # le crée (ou en recrée un) et l'affiche
sudo bash server/token-test.sh couper    # il ne marche plus ; le token normal ne change pas
```

### DeepL (optionnel)

1. Créer un compte « DeepL API Free » sur deepl.com et copier la clé.
2. La mettre dans `/opt/manga-translator/.env` :
   ```
   DEEPL_API_KEY=ta-cle
   DEEPL_URL=https://api-free.deepl.com
   ```
   (avec une offre payante : `DEEPL_URL=https://api.deepl.com`)
3. `sudo systemctl restart manga-translator`
4. Dans le popup de l'extension, choisir le moteur « DeepL ».

Sans clé, le serveur répond « DeepL non configuré » et l'extension garde le texte anglais.

### Routes

| Route | Token | Rôle |
|---|---|---|
| `GET /health` | non | `{ok, version}` |
| `POST /ocr` | oui | image en multipart (champ `image`) ou JSON `{url, referer}` → `{width, height, blocks:[{x, y, w, h, text, bg, fg, bulle}]}` (`bulle` : faux pour un bruitage ou un mot du décor) |
| `POST /translate` | oui | `{texts:[…], target:"fr"}` → `{translations:[…]}` via DeepL |

Le token s'envoie dans l'en-tête `Authorization: Bearer <token>`.

### Tests

```bash
cd server
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt   # une seule fois
.venv/bin/python telecharger_modeles.py                               # une seule fois
.venv/bin/python -m pytest -q
```

---

## 2. Extension Chrome (sur le PC)

### Installation

1. `git clone git@github.com:matheolelong/MangaTranslator.git` (ou télécharger le dépôt).
2. Dans Chrome : `chrome://extensions` → activer le **Mode développeur** (en haut à droite).
3. **Charger l'extension non empaquetée** → choisir le dossier `extension` du dépôt.
4. Épingler l'icône MangaTranslator dans la barre d'outils.

Mise à jour : `git pull`, puis le bouton ↻ de MangaTranslator dans `chrome://extensions`,
et recharger les onglets ouverts.

### Réglages (popup)

| Réglage | Rôle |
|---|---|
| **Activer sur ce site** | l'extension ne fait rien tant que le site n'est pas activé ; s'applique tout de suite aux onglets ouverts |
| **URL du serveur** | celle affichée par `install.sh` |
| **Token** | celui affiché par `install.sh` |
| **Moteur de traduction** | Chrome (par défaut) ou DeepL ; s'applique aux images suivantes |
| **Police** | change tout de suite le texte affiché |
| **Traduire seulement les bulles** | laisse les bruitages et les mots du décor comme sur l'image (désactivé par défaut, serveur 0.3.0 ou plus récent) ; s'applique tout de suite, sauf aux pages lues avant la mise à jour du serveur (« Vider le cache » puis recharger) |
| **Tester la connexion** | vérifie que le serveur répond et que le token est accepté |
| **Vider le cache** | efface les lectures et traductions gardées par l'extension |

Raccourci **Alt+T** : montrer / cacher toutes les traductions (modifiable dans
`chrome://extensions/shortcuts`).

### Première traduction avec Chrome

La traduction Chrome demande **Chrome 138 ou plus récent**. La première fois, Chrome doit
télécharger le modèle anglais → français : un bouton bleu **« Activer la traduction
(téléchargement unique) »** apparaît en bas à droite de la page. Un clic suffit (Chrome exige
ce clic) ; la progression s'affiche, puis toutes les bulles se traduisent. Ensuite, plus besoin
de cliquer.

Si Chrome ne peut pas traduire, un message orange l'indique et le texte anglais reste affiché :
choisir DeepL dans le popup.

### Pastilles d'état

Une pastille dans le coin haut droit de chaque image indique où elle en est :

| Pastille | Signification |
|---|---|
| grise | en attente |
| bleue clignotante | lecture du texte ou traduction en cours |
| rouge | erreur : survoler pour lire le message, **cliquer pour réessayer** |
| (aucune) | terminé |

### Page de test

`extension/test/page.html` contient des images de test (bulle simple, image réduite, cadre,
conteneur flex, webtoon découpé en 7 images chargées au défilement avec une bulle coupée entre
deux images, image ajoutée après coup). L'ouvrir dans Chrome, activer « Fichiers locaux » dans
le popup (et autoriser l'accès aux URL de fichier dans les détails de l'extension).

### En cas de problème

- **Rien ne s'affiche** : le site est-il activé dans le popup ? « Tester la connexion » passe-t-il ?
- **Pastilles rouges** : survoler pour voir le message (token refusé, serveur injoignable,
  image introuvable…).
- **Console (F12)** : les messages commencent par `[MangaTranslator]` ; cocher le niveau
  « Détaillé » pour voir aussi le suivi (activation, bulles coupées entre deux images).
- **Vieux résultats** après une mise à jour : popup → « Vider le cache ».

---

## 3. App Android

Dossier `android/` : un petit navigateur (barre d'adresse + WebView, sans moteur de recherche)
dans lequel le code de l'extension sera injecté. Compilé par GitHub Actions
(`.github/workflows/android.yml`) à chaque push qui touche `android/` ou `extension/`.

- **Installer / mettre à jour** : ouvrir sur le téléphone
  <https://github.com/matheolelong/MangaTranslator/releases/download/android/MangaTranslator.apk>
- **Signature** : secrets du dépôt `MT_KEYSTORE_BASE64` et `MT_KEYSTORE_PASSWORD`
  (clé gardée sur le serveur dans `~/.config/mangatranslator/`, jamais dans le dépôt).
  Sans eux, l'APK est signé avec une clé jetable et il faut désinstaller avant chaque mise à jour.
