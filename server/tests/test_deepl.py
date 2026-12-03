"""Route /translate avec un faux DeepL (aucun appel réel)."""
import httpx
import pytest

import config
import deepl


@pytest.fixture
def faux_deepl(monkeypatch):
    appels = []

    def repondre(requete: httpx.Request):
        appels.append(requete)
        corps = __import__("json").loads(requete.content)
        if corps["text"] == ["quota"]:
            return httpx.Response(456)
        return httpx.Response(200, json={"translations": [{"text": "FR:" + t} for t in corps["text"]]})

    monkeypatch.setattr(config, "DEEPL_API_KEY", "fausse-cle")
    monkeypatch.setattr(deepl, "_client", lambda: httpx.AsyncClient(transport=httpx.MockTransport(repondre)))
    return appels


def test_sans_cle_503(client, monkeypatch):
    monkeypatch.setattr(config, "DEEPL_API_KEY", "")
    r = client.post("/translate", json={"texts": ["Hello"], "target": "fr"})
    assert r.status_code == 503 and "DeepL non configuré" in r.json()["detail"]


def test_token_obligatoire(client):
    r = client.post("/translate", json={"texts": ["Hello"]}, headers={"Authorization": "Bearer faux"})
    assert r.status_code == 401


def test_traduction(client, faux_deepl):
    r = client.post("/translate", json={"texts": ["Hello", "Where are we?"], "target": "fr"})
    assert r.status_code == 200
    assert r.json() == {"translations": ["FR:Hello", "FR:Where are we?"]}
    (appel,) = faux_deepl
    assert appel.headers["Authorization"] == "DeepL-Auth-Key fausse-cle"
    assert b'"target_lang":"FR"' in appel.content.replace(b" ", b"")


def test_quota_epuise(client, faux_deepl):
    r = client.post("/translate", json={"texts": ["quota"], "target": "fr"})
    assert r.status_code == 502 and "Quota" in r.json()["detail"]


@pytest.mark.parametrize("corps", [{"texts": "Hello"}, {"texts": [1]}, {"texts": ["a"] * 51}, {"texts": ["a"], "target": "../x"}, []])
def test_entrees_invalides(client, faux_deepl, corps):
    r = client.post("/translate", json=corps)
    assert r.status_code == 400
    assert not faux_deepl  # DeepL n'est pas appelé
