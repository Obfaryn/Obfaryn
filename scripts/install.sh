#!/usr/bin/env bash
# Installs the obfaryn CLI from a GitHub Release tarball (Linux and macOS).
#
# Usage:
#   curl -fsSL https://raw.githubusercontent.com/peco2282/Obfaryn/main/scripts/install.sh | bash
#
# Env vars:
#   OBFARYN_VERSION   Version to install (default: latest release)
#   OBFARYN_HOME      Install directory (default: ~/.obfaryn)
#   OBFARYN_BIN_DIR   Where to symlink the launcher (default: ~/.local/bin)
set -euo pipefail

if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
  BOLD="$(printf '\033[1m')"; DIM="$(printf '\033[2m')"
  GREEN="$(printf '\033[32m')"; YELLOW="$(printf '\033[33m')"
  RED="$(printf '\033[31m')"; CYAN="$(printf '\033[36m')"
  RESET="$(printf '\033[0m')"
else
  BOLD=""; DIM=""; GREEN=""; YELLOW=""; RED=""; CYAN=""; RESET=""
fi
info()  { printf '%s==>%s %s\n' "$CYAN" "$RESET" "$1"; }
ok()    { printf '%s✓%s %s\n' "$GREEN" "$RESET" "$1"; }
warn()  { printf '%s!%s %s\n' "$YELLOW" "$RESET" "$1"; }
die()   { printf '%serror:%s %s\n' "$RED" "$RESET" "$1" >&2; exit 1; }

REPO="peco2282/Obfaryn"
INSTALL_DIR="${OBFARYN_HOME:-$HOME/.obfaryn}"
BIN_DIR="${OBFARYN_BIN_DIR:-$HOME/.local/bin}"

show_banner() {
  local script_dir banner_path
  # banner.sh assumes neither `set -u` (BASH_SOURCE is empty when piped via
  # `curl | bash`) nor `set -e` (it uses bare `((...)) && ...` arithmetic,
  # which set -e treats as a failure when false); relax both for this call.
  set +eu
  script_dir="$(cd "$(dirname "${BASH_SOURCE[0]:-}")" 2>/dev/null && pwd)"
  banner_path="${script_dir:+$script_dir/banner.sh}"
  # Only source a banner that is already present locally beside this script. Never fetch and eval
  # remote code: a mutable-branch copy would be arbitrary code execution with the caller's rights.
  if [ -n "$banner_path" ] && [ -f "$banner_path" ]; then
    # shellcheck source=banner.sh
    source "$banner_path"
  fi
  command -v obfaryn_banner >/dev/null 2>&1 && obfaryn_banner
  set -eu
}
show_banner

if [ -z "${OBFARYN_VERSION:-}" ]; then
  info "Resolving latest release..."
  VERSION="$(curl -fsSL "https://api.github.com/repos/${REPO}/releases/latest" \
    | grep -o '"tag_name": *"v[^"]*"' | head -1 | sed -E 's/.*"v([^"]+)"/\1/')"
  [ -n "$VERSION" ] || die "could not resolve the latest release; set OBFARYN_VERSION explicitly"
else
  VERSION="$OBFARYN_VERSION"
fi

ARCHIVE="obfaryn-${VERSION}.tar.gz"
URL="https://github.com/${REPO}/releases/download/v${VERSION}/${ARCHIVE}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

info "Downloading ${BOLD}obfaryn ${VERSION}${RESET}..."
if [ -t 1 ]; then
  curl -fL --progress-bar "$URL" -o "${TMP_DIR}/${ARCHIVE}" || die "download failed: $URL"
else
  curl -fsSL "$URL" -o "${TMP_DIR}/${ARCHIVE}" || die "download failed: $URL"
fi

# Verify the download against the release's published SHA256SUMS before using it. A release that
# predates checksum publication has none; warn and continue so it still installs, but a published
# checksum that does not match is always a hard failure.
CHECKSUMS_URL="https://github.com/${REPO}/releases/download/v${VERSION}/SHA256SUMS"
if curl -fsSL "$CHECKSUMS_URL" -o "${TMP_DIR}/SHA256SUMS" 2>/dev/null; then
  expected="$(awk -v f="$ARCHIVE" '$2 == f || $2 == "*" f {print $1}' "${TMP_DIR}/SHA256SUMS" | head -1)"
  [ -n "$expected" ] || die "SHA256SUMS does not list ${ARCHIVE}"
  if command -v sha256sum >/dev/null 2>&1; then
    actual="$(sha256sum "${TMP_DIR}/${ARCHIVE}" | awk '{print $1}')"
  else
    actual="$(shasum -a 256 "${TMP_DIR}/${ARCHIVE}" | awk '{print $1}')"
  fi
  [ "$expected" = "$actual" ] || die "checksum mismatch for ${ARCHIVE} (expected ${expected}, got ${actual})"
  ok "Verified ${ARCHIVE} against SHA256SUMS"
else
  warn "No SHA256SUMS published for v${VERSION}; skipping checksum verification"
fi

info "Installing to ${INSTALL_DIR}..."
# Extract and sanity-check into a staging directory FIRST, so a corrupt or failed download never
# destroys an existing installation (the old rm -rf ran before extraction).
STAGE="${TMP_DIR}/stage"
mkdir -p "$STAGE"
tar -xzf "${TMP_DIR}/${ARCHIVE}" -C "$STAGE" --strip-components=1 \
  || die "failed to extract ${ARCHIVE}; existing install left untouched"
[ -x "${STAGE}/bin/obfaryn" ] \
  || die "extracted archive is missing bin/obfaryn; existing install left untouched"
rm -rf "$INSTALL_DIR"
mkdir -p "$(dirname "$INSTALL_DIR")" "$BIN_DIR"
mv "$STAGE" "$INSTALL_DIR"

ln -sf "${INSTALL_DIR}/bin/obfaryn" "${BIN_DIR}/obfaryn"

# Shell completion (bash-completion / zsh's bashcompinit convention): installed
# best-effort, never fails the install.
COMPLETION_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/bash-completion/completions"
if mkdir -p "$COMPLETION_DIR" 2>/dev/null; then
  "${INSTALL_DIR}/bin/obfaryn" completion bash > "${COMPLETION_DIR}/obfaryn" 2>/dev/null || true
fi

echo
ok "Installed ${BOLD}obfaryn ${VERSION}${RESET} to ${DIM}${INSTALL_DIR}${RESET}"
case ":$PATH:" in
  *":${BIN_DIR}:"*) ;;
  *) warn "Add ${BIN_DIR} to your PATH, e.g.: ${DIM}export PATH=\"${BIN_DIR}:\$PATH\"${RESET}" ;;
esac
echo "${DIM}Bash completion installed to ${COMPLETION_DIR}/obfaryn (needs the bash-completion package to be auto-sourced).${RESET}"
echo "${DIM}For zsh completion instead: obfaryn completion zsh > ~/.zsh/completions/_obfaryn (see README).${RESET}"
echo "Run: ${BOLD}obfaryn --help${RESET}"
