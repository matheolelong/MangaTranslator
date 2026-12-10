#!/usr/bin/env bash
# Crée ou coupe le token de test (vérification du Chrome Web Store). Le token normal n'est pas touché.
# Usage : sudo bash server/token-test.sh activer | couper
set -euo pipefail

ENV_FICHIER="${MT_ENV:-/opt/manga-translator/.env}"
SERVICE=manga-translator

case "${1:-}" in activer|couper) ;; *) echo "Usage : sudo bash $0 activer | couper"; exit 1 ;; esac
[ -w "$ENV_FICHIER" ] || { echo "À lancer avec sudo, après install.sh ($ENV_FICHIER introuvable ou protégé)"; exit 1; }

TOKEN=""
[ "$1" = couper ] || TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"

# Réécrit le contenu sur place : propriétaire et droits du fichier gardés
RESTE="$(grep -v '^MT_TOKEN_TEST=' "$ENV_FICHIER")"
{ printf '%s\n' "$RESTE"; [ -z "$TOKEN" ] || printf 'MT_TOKEN_TEST=%s\n' "$TOKEN"; } > "$ENV_FICHIER"

[ -n "${MT_ENV:-}" ] || systemctl restart "$SERVICE"
if [ -n "$TOKEN" ]; then echo "Token de test : $TOKEN"; else echo "Token de test coupé."; fi
