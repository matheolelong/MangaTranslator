# Politique de confidentialité de MangaTranslator

*Dernière mise à jour : 10 décembre 2026. [English version below](#privacy-policy-english).*

MangaTranslator est une extension Chrome qui traduit en français le texte anglais des images
(manga, manhwa, webtoon) sur les sites que tu choisis. Elle ne fait rien sur les autres sites.
Avant d'activer un premier site, l'extension explique ce qu'elle envoie et demande ton accord.

## Ce qui est envoyé, et à qui

| Donnée | Destinataire | Pourquoi |
|---|---|---|
| Images des pages des sites activés | le serveur réglé dans l'extension | lire le texte |
| Adresse de l'image et de la page, seulement si l'extension n'arrive pas à télécharger l'image | le même serveur, qui télécharge l'image sur le site d'origine en lui indiquant l'adresse de la page | lire le texte |
| Token d'accès | le même serveur | vérifier que tu as le droit de l'utiliser |
| Texte lu dans les images, seulement avec le moteur DeepL | DeepL, directement avec ta propre clé, sinon en passant par le serveur | traduire |
| Ta clé DeepL, si tu en as mis une | DeepL | utiliser ton compte DeepL |

Avec le moteur « Chrome », la traduction se fait sur ton ordinateur. DeepL traite les textes selon
[sa propre politique](https://www.deepl.com/privacy). Le serveur prérempli est joint en HTTPS.

## Ce qui est gardé

- **Dans ton navigateur** : tes réglages (dont le token et la clé DeepL), et pendant environ 24 heures
  le texte lu, les traductions et l'adresse des images. « Vider le cache » efface ces textes ;
  désinstaller l'extension efface tout.
- **Sur le serveur prérempli** : les images ne sont pas enregistrées. Le texte lu est gardé en mémoire
  vive environ 24 heures pour ne pas relire deux fois la même image, jamais sur le disque.
  Le journal technique contient la date, l'adresse IP, la taille des images et les temps de calcul,
  mais ni les images, ni leur texte. Il sert au dépannage et à la sécurité, et les anciennes entrées
  sont effacées automatiquement quand il atteint sa taille limite.

Si tu règles un autre serveur, c'est la personne qui le gère qui est responsable de ces données.

## Ce qui n'est pas fait

Pas de publicité, pas de statistiques d'usage, pas de profilage, pas de vente de données. Les données ne
servent qu'à lire et traduire le texte des images, et personne ne consulte les images ou les textes.

L'utilisation des données respecte le règlement du Chrome Web Store sur les données utilisateur,
y compris les exigences d'utilisation limitée (« Limited Use »).

## Tes choix

Tu peux désactiver un site à tout moment dans l'extension : plus rien n'est envoyé depuis ce site.
Question ou demande : <https://github.com/matheolelong/MangaTranslator/issues> (page publique :
n'y mets ni token, ni information personnelle).

---

# Privacy policy (English)

*Last updated: December 10, 2026.*

MangaTranslator is a Chrome extension that translates English text in images (manga, manhwa, webtoon)
into French on the sites you choose. It does nothing on other sites. Before the first site is enabled,
the extension explains what it sends and asks for your consent.

## What is sent, and to whom

| Data | Recipient | Purpose |
|---|---|---|
| Images on the pages of enabled sites | the server set in the extension | reading the text (OCR) |
| Image address and page address, only when the extension cannot download the image itself | the same server, which downloads the image from the original site and passes it the page address | reading the text |
| Access token | the same server | checking that you may use it |
| Text read from the images, only with the DeepL engine | DeepL, directly with your own key, otherwise through the server | translation |
| Your DeepL key, if you entered one | DeepL | using your DeepL account |

With the "Chrome" engine, translation runs on your computer. DeepL handles text under
[its own policy](https://www.deepl.com/privacy). The default server is reached over HTTPS.

## What is kept

- **In your browser**: your settings (including the token and DeepL key) and, for about 24 hours, the text
  read, the translations and the image addresses. "Vider le cache" deletes these texts; uninstalling the
  extension deletes everything.
- **On the default server**: images are not stored. The text read is kept in RAM for about 24 hours so the
  same image is not read twice, never on disk. The technical log holds the date, IP address, image size and
  processing times, but neither the images nor their text. It is used for troubleshooting and security, and
  old entries are deleted automatically when it reaches its size limit.

If you set another server, whoever runs it is responsible for that data.

## What is not done

No advertising, no analytics, no profiling, no sale of data. Data is used only to read and translate the text
in images, and nobody looks at the images or texts.

The use of data complies with the Chrome Web Store User Data Policy, including the Limited Use requirements.

## Your choices

You can disable a site at any time in the extension: nothing more is sent from that site.
Questions or requests: <https://github.com/matheolelong/MangaTranslator/issues> (public page: do not post
tokens or personal information there).
