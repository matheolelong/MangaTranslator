#!/usr/bin/env bash
# Installe ou met à jour le serveur OCR de MangaTranslator.
# Usage : sudo bash server/install.sh
# Relancer le script = mise à jour (le token est gardé).
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST=/opt/manga-translator
UTILISATEUR=manga-translator
SERVICE=manga-translator
PORT=8790
CADDYFILE=/etc/caddy/Caddyfile
URL_PUBLIQUE="https://matheolelong.ddns.net:8081/manga"

[ "$(id -u)" -eq 0 ] || { echo "À lancer avec sudo : sudo bash $0"; exit 1; }

echo "== 1. Utilisateur système $UTILISATEUR"
id "$UTILISATEUR" >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin "$UTILISATEUR"

echo "== 2. Copie du code dans $DEST"
install -d -m 755 "$DEST" "$DEST/modeles"
# Ancien cache sur disque (avant la version 0.2.0) : plus rien n'est enregistré
rm -rf -- /opt/manga-translator/cache
for f in main.py config.py moteur.py images.py traitement.py cache.py deepl.py telecharger_modeles.py requirements.txt; do
  install -m 644 "$SRC/$f" "$DEST/$f"
done

echo "== 3. Environnement Python (venv) + dépendances"
[ -x "$DEST/.venv/bin/python" ] || python3 -m venv "$DEST/.venv"
"$DEST/.venv/bin/pip" install -q --upgrade pip
"$DEST/.venv/bin/pip" install -q -r "$DEST/requirements.txt"

echo "== 4. Modèles OCR anglais"
if [ -f "$SRC/modeles/en_det.onnx" ] && [ -f "$SRC/modeles/en_rec.onnx" ]; then
  install -m 644 "$SRC/modeles/en_det.onnx" "$SRC/modeles/en_rec.onnx" "$DEST/modeles/"
fi
"$DEST/.venv/bin/python" "$DEST/telecharger_modeles.py"   # vérifie l'empreinte, télécharge si besoin

echo "== 5. Fichier .env (token)"
if [ ! -f "$DEST/.env" ]; then
  TOKEN="$("$DEST/.venv/bin/python" -c 'import secrets; print(secrets.token_urlsafe(32))')"
  umask 027
  printf 'MT_TOKEN=%s\nDEEPL_API_KEY=\nDEEPL_URL=https://api-free.deepl.com\nMT_HOST=127.0.0.1\nMT_PORT=%s\n' "$TOKEN" "$PORT" > "$DEST/.env"
  umask 022
  echo "   token généré"
else
  echo "   .env existant gardé"
fi
chown root:"$UTILISATEUR" "$DEST/.env"
chmod 640 "$DEST/.env"

echo "== 6. Service systemd"
install -m 644 "$SRC/manga-translator.service" "/etc/systemd/system/$SERVICE.service"
systemctl daemon-reload
systemctl enable -q "$SERVICE"
systemctl restart "$SERVICE"

attendre_sante() {
  for _ in $(seq 60); do
    curl -fs "http://127.0.0.1:$PORT/health" >/dev/null 2>&1 && return 0
    sleep 0.5
  done
  return 1
}
attendre_sante || { echo "!! Le service ne répond pas :"; journalctl -u "$SERVICE" -n 30 --no-pager; exit 1; }
echo "   service démarré : $(curl -fs http://127.0.0.1:$PORT/health)"

echo "== 7. Test du redémarrage automatique (kill -9)"
PID_AVANT="$(systemctl show -p MainPID --value "$SERVICE")"
kill -9 "$PID_AVANT"
sleep 1
attendre_sante || { echo "!! Pas redémarré tout seul"; exit 1; }
PID_APRES="$(systemctl show -p MainPID --value "$SERVICE")"
echo "   PID $PID_AVANT tué → redémarré tout seul (PID $PID_APRES), /health OK"

echo "== 8. Caddy : $URL_PUBLIQUE"
if grep -q "handle_path /manga/\*" "$CADDYFILE"; then
  echo "   bloc /manga déjà présent"
else
  cp -p "$CADDYFILE" "$CADDYFILE.avant-manga"
  python3 - "$CADDYFILE" "$PORT" <<'PY'
import sys
chemin, port = sys.argv[1], sys.argv[2]
texte = open(chemin).read()
repere = "    # Dashboard du bot\n"
if texte.count(repere) != 1:
    sys.exit("repère « # Dashboard du bot » introuvable dans le Caddyfile")
bloc = (
    "    # MangaTranslator (service manga-translator) : adresse à mettre dans l'extension\n"
    "    # = https://matheolelong.ddns.net:8081/manga\n"
    "    handle_path /manga/* {\n"
    "        request_body {\n"
    "            max_size 21MB\n"
    "        }\n"
    f"        reverse_proxy 127.0.0.1:{port}\n"
    "    }\n"
)
open(chemin, "w").write(texte.replace(repere, bloc + repere))
PY
  if caddy validate --config "$CADDYFILE" --adapter caddyfile >/dev/null 2>&1; then
    systemctl reload caddy
    echo "   bloc /manga ajouté (sauvegarde : $CADDYFILE.avant-manga), Caddy rechargé"
  else
    echo "!! Caddyfile invalide, je remets l'ancien"
    cp -p "$CADDYFILE.avant-manga" "$CADDYFILE"
    caddy validate --config "$CADDYFILE" --adapter caddyfile || true
    exit 1
  fi
fi
sleep 1
echo "   via Caddy : $(curl -fs "$URL_PUBLIQUE/health" || echo 'pas encore joignable')"

echo
echo "== Logs"
journalctl -u "$SERVICE" -n 12 --no-pager
echo
echo "=================================================================="
echo " À mettre dans l'extension :"
echo "   URL du serveur : $URL_PUBLIQUE"
echo "   Token          : $(grep '^MT_TOKEN=' "$DEST/.env" | cut -d= -f2-)"
echo "=================================================================="
