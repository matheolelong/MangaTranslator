import os
import sys
import tempfile
from pathlib import Path

import pytest

SERVEUR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SERVEUR))
sys.path.insert(0, str(SERVEUR / "tests"))

# Token et cache propres aux tests (le vrai .env n'est pas utilisé)
os.environ["MT_TOKEN"] = "jeton-de-test-0123456789abcdef"
os.environ["MT_CACHE_DIR"] = tempfile.mkdtemp(prefix="mt-cache-test-")

IMAGES = SERVEUR / "tests" / "images"


@pytest.fixture(scope="session")
def images():
    if not (IMAGES / "attendu.json").exists():
        import make_images
        make_images.main()
    return IMAGES


@pytest.fixture(scope="session")
def client(images):
    from fastapi.testclient import TestClient
    import main
    with TestClient(main.app) as c:
        c.headers["Authorization"] = "Bearer " + os.environ["MT_TOKEN"]
        yield c
