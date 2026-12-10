# Publier MangaTranslator sur le Chrome Web Store

Tableau de bord : <https://chrome.google.com/webstore/devconsole>. Les noms des champs peuvent varier un peu.

## Avant l'envoi

1. La politique doit s'ouvrir sans être connecté :
   <https://github.com/matheolelong/MangaTranslator/blob/main/CONFIDENTIALITE.md>
2. Sur le serveur : `sudo bash server/install.sh`, puis `sudo bash server/token-test.sh activer`.
   Garder le token affiché pour la partie « Instructions de test ». **Ne jamais l'écrire dans ce dépôt, il est public.**
3. Compte : adresse de contact vérifiée, validation en deux étapes activée.

## 1. Paquet

« Nouvel élément » → envoyer `MangaTranslator-0.3.1.zip` (refait par `bash publication/paquet.sh`).

## 2. Fiche (« Store listing »)

- **Langue** : français
- **Catégorie** : Outils (« Tools »)
- **Icône** : `extension/icones/icone128.png`
- **Captures (1280 × 800)** : `capture-1.png`, `capture-2.png`, `capture-3.png` (BD dessinée pour la fiche, traductions d'exemple)
- **Description** :

```
MangaTranslator traduit en français le texte anglais des images de manga, manhwa et webtoon, et affiche la traduction directement par-dessus le texte d'origine.

• Tu choisis les sites : l'extension ne fait rien ailleurs.
• Les images suivantes sont préparées pendant ta lecture.
• Réglage « Traduire seulement les bulles » pour garder les bruitages du dessin.
• Traduction par Chrome, sur ton ordinateur, ou par DeepL.
• Alt+T pour montrer ou cacher les traductions.

IMPORTANT : l'extension a besoin d'un serveur de lecture de texte et d'un token d'accès. Sans token, elle ne peut rien traduire. Elle est destinée aux personnes qui ont reçu un token ou qui installent leur propre serveur (code disponible sur GitHub).

DONNÉES : sur les sites que tu actives, les images de la page sont envoyées au serveur réglé dans l'extension pour en lire le texte. Si tu choisis DeepL, le texte lu lui est envoyé pour être traduit. L'extension demande ton accord avant le premier envoi. Pas de publicité, pas de vente de données.
```

## 3. Confidentialité (« Privacy »)

Textes en anglais, plus simples pour la vérification.

**Single purpose**
```
Translate the English text inside comic images (manga, manhwa, webtoon) into French and display the translation over the original text, on the sites the user enables.
```

**storage**
```
Saves the user's settings (server address, access token, translation engine, font, enabled sites) and a local cache of recognized text and translations, deleted after about 24 hours.
```

**unlimitedStorage**
```
A single chapter can contain many long images. The 24-hour local cache of recognized text and translations can exceed the default quota; it avoids sending the same image twice.
```

**alarms**
```
Runs an hourly cleanup that deletes cached text and translations older than about 24 hours.
```

**Host permission (<all_urls>)**
```
Comics are read on many different sites, and their images are often hosted on separate domains that cannot be known in advance. The extension needs access to find the images on the page, download them for text recognition and place the translation over them. It stays inactive on every site until the user explicitly enables that site in the popup, after an in-product disclosure and consent. The server address is also chosen by the user.
```

**Remote code** : « No, I am not using remote code »

**Données à cocher** (il vaut mieux en déclarer trop que pas assez) :

| Case | Pourquoi |
|---|---|
| Website content | images et texte lu |
| Web history | adresse de la page et de l'image, envoyées seulement si l'image ne peut pas être téléchargée |
| Authentication information | token du serveur et clé DeepL |
| Location | seulement si la case cite l'adresse IP : le serveur la note dans son journal |

Ne pas cocher les autres. Lire puis cocher les trois engagements (pas de vente, pas d'autre usage, pas de crédit) : ils correspondent au fonctionnement actuel.

**Privacy policy URL** : `https://github.com/matheolelong/MangaTranslator/blob/main/CONFIDENTIALITE.md`

## 4. Distribution

- Gratuit, visibilité **Privé**, testeurs de confiance.
- Ajouter les adresses Google des amis dans les paramètres du compte développeur (« Trusted testers »).
  Cette liste vaut pour tout le compte.

## 5. Instructions de test

Remplacer `TOKEN_DE_TEST` **dans le tableau de bord seulement**.

```
1. Open any web page showing a comic page with English text, as an image at least 200 px wide and high.
2. Open the extension popup. Keep the default server URL ("URL du serveur") and paste this in "Token": TOKEN_DE_TEST
3. Click "Tester la connexion": it should say "Token accepté".
4. Click "Activer sur ce site", read the disclosure, then click "J'accepte et j'active".
5. French translations appear over the English text after a few seconds. With the default "Chrome" engine, Chrome 138+ is required and a button on the page may ask you to download the language model once.
6. Check "Traduire seulement les bulles" to leave sound effects untranslated. Alt+T shows or hides translations.
```

## Après la validation

- `sudo bash server/token-test.sh couper`. Les mises à jour sont vérifiées aussi : en recréer un avant chaque envoi et changer les instructions.
- Envoyer le lien de la fiche aux amis. Ils suppriment l'ancienne extension et remettent leur token une dernière fois.
- **Mise à jour** : augmenter `version` dans `extension/manifest.json`, lancer `paquet.sh`, envoyer le nouveau ZIP sur la même fiche.
