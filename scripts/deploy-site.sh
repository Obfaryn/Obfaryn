#!/usr/bin/env bash
# Deploy the Obfaryn landing site to the self-hosted nginx webroot (obfaryn.com).
#
# It rsyncs the static landing in site/ to the server directory nginx serves (see
# deploy/nginx/obfaryn.com.conf). The API documentation is NOT deployed here: it is published to
# GitHub Pages by .github/workflows/docs.yml and the landing links out to it. To serve the docs
# from this host too, build them (the docs.yml steps: dokkaGeneratePublicationHtml + the docs-i18n
# build) into site/api/ before running this, and they will be synced along with the landing.
#
# Usage:
#   scripts/deploy-site.sh user@host [remote-webroot]
# Example (matching deploy/nginx/obfaryn.com.conf):
#   scripts/deploy-site.sh deploy@your-server /var/www/obfaryn.com/html
#
# --dry-run (anywhere on the line) previews without copying. SSH_PORT and RSYNC_OPTS env vars let you
# match your existing peco2282.com deploy conventions.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/site/"

target=""
webroot="/var/www/obfaryn.com/html"
dry=""
for arg in "$@"; do
  case "$arg" in
    --dry-run) dry="--dry-run" ;;
    *@*) target="$arg" ;;
    /*) webroot="$arg" ;;
    *) echo "Unrecognized argument: $arg" >&2; exit 2 ;;
  esac
done

if [[ -z "$target" ]]; then
  echo "Usage: scripts/deploy-site.sh user@host [remote-webroot] [--dry-run]" >&2
  exit 2
fi
if [[ ! -f "$SRC/index.html" ]]; then
  echo "No landing page at $SRC/index.html" >&2
  exit 1
fi

port="${SSH_PORT:-22}"
# --delete keeps the webroot an exact mirror of site/; adjust via RSYNC_OPTS if you host more there.
rsync -az --delete $dry ${RSYNC_OPTS:-} \
  -e "ssh -p $port" \
  "$SRC" "$target:$webroot/"

echo "Deployed site/ -> $target:$webroot/ ${dry:+(dry run)}"
