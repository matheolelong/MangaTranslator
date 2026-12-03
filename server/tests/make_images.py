"""Génère les images de test dans server/tests/images/ (+ attendu.json).

Lancer : .venv/bin/python tests/make_images.py
"""
import json
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

DOSSIER = Path(__file__).resolve().parent / "images"
POLICE = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def police(taille):
    return ImageFont.truetype(POLICE, taille)


def fond_manga(largeur, hauteur, graine):
    """Fond gris avec trame et traits, pour ressembler à une case de manga."""
    rnd = random.Random(graine)
    img = Image.new("RGB", (largeur, hauteur), (205, 205, 205))
    d = ImageDraw.Draw(img)
    for y in range(0, hauteur, 6):  # trame
        for x in range((y // 6) % 2 * 3, largeur, 6):
            d.ellipse([x, y, x + 2, y + 2], fill=(150, 150, 150))
    for _ in range(25):  # traits de décor
        x1, y1 = rnd.randrange(largeur), rnd.randrange(hauteur)
        d.line([x1, y1, x1 + rnd.randint(-200, 200), y1 + rnd.randint(-200, 200)], fill=(40, 40, 40), width=3)
    return img


def bulle(img, cx, cy, lignes, taille=30, fond=(255, 255, 255), encre=(0, 0, 0)):
    """Dessine une bulle ovale centrée en (cx, cy) avec des lignes de texte centrées."""
    d = ImageDraw.Draw(img)
    f = police(taille)
    interligne = int(taille * 1.25)
    largeurs = [d.textlength(l, font=f) for l in lignes]
    lw, lh = max(largeurs), interligne * len(lignes)
    rx, ry = lw / 2 + taille * 1.6, lh / 2 + taille * 1.4
    d.ellipse([cx - rx, cy - ry, cx + rx, cy + ry], fill=fond, outline=(0, 0, 0), width=4)
    d.polygon([(cx - 20, cy + ry - 6), (cx + 15, cy + ry - 6), (cx - 40, cy + ry + 50)], fill=fond, outline=(0, 0, 0))
    y = cy - lh / 2
    for ligne, lg in zip(lignes, largeurs):
        d.text((cx - lg / 2, y), ligne, font=f, fill=encre)
        y += interligne
    return {"x": int(cx - lw / 2), "y": int(cy - lh / 2), "w": int(lw), "h": int(lh), "lignes": lignes}


def main():
    DOSSIER.mkdir(parents=True, exist_ok=True)
    attendu = {}

    # 1. Bulle de manga classique, 3 lignes
    img = fond_manga(900, 1300, 1)
    b = bulle(img, 450, 420, ["I CAN'T BELIEVE", "YOU CAME ALL", "THIS WAY ALONE."])
    img.save(DOSSIER / "bulle.png")
    attendu["bulle.png"] = {"bulles": [b]}

    # 2. Majuscules avec mots collés (comme l'OCR les lit souvent)
    img = fond_manga(900, 1300, 2)
    b1 = bulle(img, 450, 330, ["DOYOU REALLY", "THINKYOU'RE SAFE", "HERE?"])
    b2 = bulle(img, 430, 900, ["WHATAREYOU", "LOOKING AT?"], fond=(20, 20, 20), encre=(255, 255, 255))
    img.save(DOSSIER / "majuscules.png")
    attendu["majuscules.png"] = {"bulles": [b1, b2]}

    # 3. Webtoon 800 × 8000 : bulles réparties, dont une à cheval sur une zone de chevauchement
    #    (tranches de 1,6 × 800 = 1280 px, pas de 1160 px → chevauchements 1160-1280, 2320-2440…)
    img = Image.new("RGB", (800, 8000), (250, 246, 240))
    d = ImageDraw.Draw(img)
    for y in range(0, 8000, 1000):
        d.rectangle([40, y + 620, 760, y + 960], fill=(120, 160, 200))  # cases dessinées
    textes = [
        (400, 300, ["WHERE ARE WE?"]),
        (400, 1220, ["THIS PLACE", "LOOKS STRANGE."]),   # à cheval sur 1160-1280
        (400, 2380, ["STAY BEHIND ME."]),                 # à cheval sur 2320-2440
        (400, 3300, ["I HEARD", "SOMETHING..."]),
        (400, 4500, ["RUN!"]),
        (400, 5600, ["WE MADE IT", "OUT ALIVE."]),
        (400, 6980, ["SEE YOU", "TOMORROW."]),            # à cheval sur 6960-7080
        (400, 7700, ["THE END"]),
    ]
    bulles = [bulle(img, cx, cy, lignes, taille=28) for cx, cy, lignes in textes]
    img.save(DOSSIER / "webtoon.png")
    attendu["webtoon.png"] = {"bulles": bulles}

    # 4. Image trop petite (doit être ignorée)
    Image.new("RGB", (150, 600), "white").save(DOSSIER / "petite.png")
    attendu["petite.png"] = {"bulles": []}

    # 5. Même bulle en JPEG flou (plus proche d'un vrai scan)
    Image.open(DOSSIER / "bulle.png").filter(ImageFilter.GaussianBlur(0.8)).save(DOSSIER / "bulle.jpg", quality=80)
    attendu["bulle.jpg"] = attendu["bulle.png"]

    # 6. Webtoon découpé en images de 1200 px (comme beaucoup de sites) :
    #    la bulle « THIS PLACE LOOKS STRANGE » (y≈1185-1250) est coupée entre la 1re et la 2e image
    web = Image.open(DOSSIER / "webtoon.png")
    morceaux = []
    for i, haut in enumerate(range(0, 8000, 1200)):
        nom = f"webtoon-{i + 1}.png"
        web.crop((0, haut, 800, min(haut + 1200, 8000))).save(DOSSIER / nom)
        morceaux.append(nom)

    (DOSSIER / "attendu.json").write_text(json.dumps(attendu, indent=1, ensure_ascii=False))
    for nom in attendu:
        print(nom, Image.open(DOSSIER / nom).size)
    page_de_test(["bulle.png", "majuscules.png"] + morceaux)


def page_de_test(noms):
    """Écrit extension/test/images.js : les images en data: URL (une page file:// ne
    permet pas à l'extension de télécharger des fichiers image locaux)."""
    import base64
    sortie = Path(__file__).resolve().parents[2] / "extension" / "test" / "images.js"
    sortie.parent.mkdir(exist_ok=True)
    lignes = ["// Généré par server/tests/make_images.py : ne pas modifier à la main.", "window.IMAGES_TEST = {"]
    for nom in noms:
        type_mime = "image/jpeg" if nom.endswith(".jpg") else "image/png"
        donnees = base64.b64encode((DOSSIER / nom).read_bytes()).decode()
        lignes.append(f'  "{nom}": "data:{type_mime};base64,{donnees}",')
    lignes.append("};")
    sortie.write_text("\n".join(lignes) + "\n")
    print("page de test :", sortie, f"{sortie.stat().st_size // 1024} Ko")


if __name__ == "__main__":
    main()
