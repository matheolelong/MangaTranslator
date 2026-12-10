"""Tests de bout en bout de l'API avec le vrai OCR sur les images générées."""
import json
import time


def ocr(client, images, nom):
    with open(images / nom, "rb") as f:
        r = client.post("/ocr", files={"image": (nom, f, "image/png")})
    assert r.status_code == 200, r.text
    return r.json()


def test_health_sans_token(client):
    r = client.get("/health", headers={"Authorization": ""})
    assert r.status_code == 200 and r.json()["ok"] is True


def test_token_obligatoire(client, images):
    with open(images / "bulle.png", "rb") as f:
        r = client.post("/ocr", files={"image": f}, headers={"Authorization": "Bearer faux"})
    assert r.status_code == 401


def test_token_de_test(client, monkeypatch):
    import config

    def statut(token):  # requête vide : 400 = token accepté
        return client.post("/ocr", json={}, headers={"Authorization": "Bearer " + token}).status_code

    secret = "second-token-0123456789"
    assert statut(secret) == 401
    assert statut("") == 401  # token de test vide = coupé, pas « tout le monde passe »
    monkeypatch.setattr(config, "TOKEN_TEST", secret)
    assert statut(secret) == 400
    assert statut(config.TOKEN) == 400
    assert statut("faux") == 401


def test_bulle_un_bloc(client, images):
    d = ocr(client, images, "bulle.png")
    assert (d["width"], d["height"]) == (900, 1300)
    assert len(d["blocks"]) == 1
    b = d["blocks"][0]
    assert b["text"] == "I CAN'T BELIEVE YOU CAME ALL THIS WAY ALONE."
    assert (b["bg"], b["fg"]) == ("#ffffff", "#000000")
    assert b["bulle"] is True
    attendu = json.loads((images / "attendu.json").read_text())["bulle.png"]["bulles"][0]
    assert abs(b["x"] - attendu["x"]) < 25 and abs(b["y"] - attendu["y"]) < 25
    assert abs(b["w"] - attendu["w"]) < 40 and abs(b["h"] - attendu["h"]) < 40


def test_mots_colles_et_bulle_noire(client, images):
    d = ocr(client, images, "majuscules.png")
    textes = [b["text"] for b in d["blocks"]]
    assert textes == ["DO YOU REALLY THINK YOU'RE SAFE HERE?", "WHAT ARE YOU LOOKING AT?"]
    assert d["blocks"][1]["fg"] == "#ffffff"  # bulle noire → texte blanc


def test_webtoon_sans_doublon(client, images):
    d = ocr(client, images, "webtoon.png")
    attendu = json.loads((images / "attendu.json").read_text())["webtoon.png"]["bulles"]
    assert d["slices"] == 7
    assert len(d["blocks"]) == len(attendu) == 8
    for b, a in zip(d["blocks"], attendu):
        assert abs(b["y"] - a["y"]) < 30, (b, a)  # chaque bulle trouvée une seule fois, au bon endroit
    tous_les_mots = " ".join(b["text"] for b in d["blocks"]).split()
    for mot in ["PLACE", "STAY", "SOMETHING...", "TOMORROW."]:
        assert tous_les_mots.count(mot) == 1


def test_petite_image_ignoree(client, images):
    d = ocr(client, images, "petite.png")
    assert d["blocks"] == [] and d["skipped"] is True


def test_cache_moins_de_50_ms(client, images):
    ocr(client, images, "bulle.jpg")  # 1er appel : OCR
    debut = time.perf_counter()
    d = ocr(client, images, "bulle.jpg")
    duree = (time.perf_counter() - debut) * 1000
    assert duree < 50, f"{duree:.0f} ms"
    assert len(d["blocks"]) == 1


def test_rien_sur_le_disque(client, images):
    """Le cache est en mémoire seulement : une page lue ne laisse aucun fichier sur le serveur."""
    import main
    avant = {p for p in main.config.DOSSIER.rglob("*") if ".venv" not in p.parts}
    ocr(client, images, "bulle.png")
    debut = time.perf_counter()
    ocr(client, images, "bulle.png")  # 2e fois : depuis la mémoire
    assert (time.perf_counter() - debut) * 1000 < 50
    apres = {p for p in main.config.DOSSIER.rglob("*") if ".venv" not in p.parts}
    assert not {p for p in apres - avant if "__pycache__" not in p.parts}


def test_url_privee_refusee(client):
    for url in ["http://127.0.0.1:8790/health", "http://192.168.1.1/a.png", "http://[::1]/a.png",
                "http://169.254.169.254/latest/meta-data", "file:///etc/passwd", "ftp://exemple.com/a.png"]:
        r = client.post("/ocr", json={"url": url, "referer": "https://exemple.com/"})
        assert r.status_code in (400, 403), (url, r.status_code)


def test_pas_une_image(client):
    r = client.post("/ocr", files={"image": ("a.txt", b"bonjour", "text/plain")})
    assert r.status_code == 415


def test_cache_purge(client, images):
    import time as t

    import main
    # « ancien » vieilli de 2 jours
    main.cache.ecrire("ancien", {"width": 1, "height": 1, "blocks": []}, date=t.time() - 2 * 86400)
    main.cache.ecrire("recent", {"width": 1, "height": 1, "blocks": []})
    assert main.cache.purger(24 * 3600) >= 1
    assert main.cache.lire("ancien") is None
    assert main.cache.lire("recent") is not None
