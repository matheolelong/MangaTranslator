"""Tests unitaires du traitement (sans OCR)."""
from PIL import Image, ImageDraw

import traitement as t


def ligne(x, y, w, h, text, score=0.9):
    return {"x": x, "y": y, "w": w, "h": h, "text": text, "score": score}


def test_mots_colles():
    assert t.separer_mots_colles("DOYOU") == "DO YOU"
    assert t.separer_mots_colles("DOYOU REALLY") == "DO YOU REALLY"
    assert t.separer_mots_colles("THINKYOU'RE SAFE") == "THINK YOU'RE SAFE"
    assert t.separer_mots_colles("WHATAREYOU") == "WHAT ARE YOU"
    assert t.separer_mots_colles("doYou?") == "do You?"  # casse gardée


def test_mots_colles_ponctuation():
    assert t.separer_mots_colles('"DOYOU?!"') == '"DO YOU?!"'
    assert t.separer_mots_colles("...WHATAREYOU...") == "...WHAT ARE YOU..."


def test_mots_a_ne_pas_toucher():
    for mot in ["TOMORROW", "SOMETHING", "BELIEVE", "HAHAHA", "AHHHHH", "KYAAAA", "SUNGJINWOO", "I", "OK", "YOU"]:
        assert t.separer_mots_colles(mot) == mot


def test_bulle_trois_lignes_un_bloc():
    lignes = [ligne(311, 365, 274, 29, "I CAN'T BELIEVE"), ligne(324, 403, 254, 30, "YOU CAME ALL"),
              ligne(300, 439, 296, 33, "THIS WAY ALONE.")]
    blocs = t.regrouper(lignes)
    assert len(blocs) == 1
    assert blocs[0]["text"] == "I CAN'T BELIEVE YOU CAME ALL THIS WAY ALONE."
    assert (blocs[0]["x"], blocs[0]["y"], blocs[0]["w"], blocs[0]["h"]) == (300, 365, 296, 107)


def test_bulles_eloignees_separees():
    lignes = [ligne(300, 100, 200, 30, "HELLO"), ligne(300, 400, 200, 30, "BYE"),  # loin verticalement
              ligne(50, 100, 150, 30, "LEFT"), ligne(600, 132, 150, 30, "RIGHT")]   # côte à côte
    assert len(t.regrouper(lignes)) == 4


def test_tiret_fin_de_ligne():
    assert t.joindre_lignes(["I HEARD SOME-", "THING STRANGE"]) == "I HEARD SOMETHING STRANGE"
    assert t.joindre_lignes(["WAIT -", "NO"]) == "WAIT - NO"


def test_tranches_webtoon():
    assert t.tranches(800, 1300) == [(0, 1300)]
    z = t.tranches(800, 8000)
    assert z[0] == (0, 1280) and z[-1][1] == 8000
    for (h1, b1), (h2, b2) in zip(z, z[1:]):
        assert b1 - h2 == 120  # chevauchement


def test_fusion_tranches_sans_doublon():
    # Une ligne en y=1200 (absolu) : coupée en bas de la tranche 0, entière dans la tranche 1
    tr0 = [ligne(300, 100, 200, 30, "A"), ligne(300, 1260, 200, 30, "CUT")]
    tr1 = [ligne(300, 1260 - 1160, 200, 30, "CUT", 0.95), ligne(300, 1190 - 1160, 200, 30, "DOUBLE")]
    tr0.append(ligne(300, 1190, 200, 30, "DOUBLE", 0.8))
    res = t.fusionner_tranches([(0, 1280, tr0), (1160, 2440, tr1)], 2440)
    textes = sorted(l["text"] for l in res)
    assert textes == ["A", "CUT", "DOUBLE"]
    assert [l for l in res if l["text"] == "DOUBLE"][0]["score"] == 0.9  # garde le meilleur


def test_casse():
    assert t.harmoniser_casse("I HEARD SoMething...") == "I HEARD SOMETHING..."
    assert t.harmoniser_casse("SEE YOU Tomorrow.") == "SEE YOU TOMORROW."
    assert t.harmoniser_casse("This place looks strange.") == "This place looks strange."


def test_couleurs():
    img = Image.new("RGB", (400, 400), (20, 20, 20))
    ImageDraw.Draw(img).rectangle([100, 100, 300, 200], fill=(255, 255, 255))
    bg, fg = t.couleurs(img, {"x": 150, "y": 130, "w": 100, "h": 40})
    assert (bg, fg) == ("#ffffff", "#000000")
    bg, fg = t.couleurs(img, {"x": 10, "y": 300, "w": 100, "h": 40})
    assert (bg, fg) == ("#141414", "#ffffff")


def _page_bulles():
    """Page 600×900 : une bulle fermée, un cadre, un mot sur le blanc, un mot sur un décor."""
    img = Image.effect_noise((600, 900), 90).convert("RGB")
    d = ImageDraw.Draw(img)
    d.rectangle((0, 450, 600, 900), fill="white")
    d.ellipse((150, 50, 450, 250), fill="white", outline="black", width=3)
    d.rectangle((150, 500, 450, 600), fill="white", outline="black", width=2)
    return img


def test_bulle_ou_bruitage():
    img = _page_bulles()

    def bloc(x, y, texte):
        return {"x": x, "y": y, "w": 100, "h": 30, "text": texte}

    assert t.est_bulle(img, bloc(250, 135, "YES!")) is True
    assert t.est_bulle(img, bloc(250, 535, "LATER")) is True
    assert t.est_bulle(img, bloc(250, 330, "Creak")) is False
    assert t.est_bulle(img, bloc(250, 750, "Scratch Scratch")) is False
    # Aplat fermé mais large comme la case (sol, mur) : ce n'est pas une bulle
    ImageDraw.Draw(img).rectangle((12, 620, 588, 700), fill="#3d3558", outline="black", width=3)
    assert t.est_bulle(img, bloc(250, 645, "Swish")) is False
    # Dans le doute, une vraie phrase est toujours gardée
    assert t.est_bulle(img, bloc(250, 330, "I CAN'T BELIEVE THIS")) is True
