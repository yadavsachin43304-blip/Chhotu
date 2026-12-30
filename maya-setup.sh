#!/data/data/com.termux/files/usr/bin/bash
# Maya AI — one-paste Termux setup (v38).
#
#   curl -fsSL https://raw.githubusercontent.com/yadavsachin43304-blip/Chhotu/priya-ai/maya-setup.sh | bash
#   (GitHub login bhi saath mein:  ... | bash -s -- --github)
#
# What it does (nothing is deleted; termux.properties is backed up before it is changed):
#   1. checks this is the real Termux (F-Droid / GitHub build), not the old Play Store one
#   2. termux-setup-storage (only if ~/storage is missing; Android asks "Allow")
#   3. pkg update + upgrade (non-interactive, keeps working on a fresh install)
#   4. pkg install git gh ffmpeg python nodejs-lts curl jq termux-api
#   5. allow-external-apps=true in ~/.termux/termux.properties + termux-reload-settings
#      (this is what lets Maya AI send commands to Termux)
#   6. gh auth setup-git when GitHub is already logged in; --github runs the login now
#   7. prints MAYA_TERMUX_OK when everything is ready (else MAYA_TERMUX_PARTIAL + what is missing)
#
# The whole script is one function called on the last line, so a half-downloaded copy never runs half-way,
# and every command reads /dev/null (never the curl pipe) so a prompt cannot swallow the script.

maya_setup() {
  set -u
  local want_github=0 a
  for a in "$@"; do
    case "$a" in
      --github|-g) want_github=1 ;;
      *) ;;
    esac
  done

  local PREFIX_DIR="${PREFIX:-/data/data/com.termux/files/usr}"
  local HOME_DIR="${HOME:-/data/data/com.termux/files/home}"
  local LOG_DIR="$HOME_DIR/.maya"
  local LOG="$LOG_DIR/setup.log"
  mkdir -p "$LOG_DIR" 2>/dev/null || true

  say()  { printf '\033[1;36m[Maya]\033[0m %s\n' "$*"; printf '[%s] %s\n' "$(date '+%F %T' 2>/dev/null)" "$*" >> "$LOG" 2>/dev/null || true; }
  warn() { printf '\033[1;33m[Maya] DHYAN:\033[0m %s\n' "$*"; printf '[%s] WARN %s\n' "$(date '+%F %T' 2>/dev/null)" "$*" >> "$LOG" 2>/dev/null || true; }

  # ---------------------------------------------------------------- 1. real Termux?
  if [ ! -d "$PREFIX_DIR" ] || [ ! -x "$PREFIX_DIR/bin/pkg" ]; then
    echo "[Maya] Ye script Termux app ke andar chalao (F-Droid wala Termux). Abhi Termux nahi mila."
    echo "MAYA_TERMUX_FAIL not_termux"
    return 1
  fi
  local tver="${TERMUX_VERSION:-}"
  say "Termux version: ${tver:-pata nahi}"
  case "$tver" in
    googleplay*)
      warn "Ye Google Play wala Termux hai. Maya ke liye F-Droid ya GitHub wala Termux chahiye (f-droid.org/packages/com.termux)." ;;
    0.10*|0.9*)
      warn "Termux $tver bahut purana hai (Play Store wala). Isme Maya ko command ka result wapas nahi milta. F-Droid se naya Termux lo." ;;
    *) ;;
  esac

  export DEBIAN_FRONTEND=noninteractive

  # ---------------------------------------------------------------- 2. storage
  if [ -d "$HOME_DIR/storage" ] && [ -r /sdcard ] 2>/dev/null; then
    say "Storage pehle se setup hai."
  else
    say "Storage permission maang rahi hoon — popup aaye to ALLOW dabao."
    if command -v termux-setup-storage >/dev/null 2>&1; then
      termux-setup-storage < /dev/null >/dev/null 2>&1 || true
      local i=0
      while [ $i -lt 20 ] && [ ! -d "$HOME_DIR/storage" ]; do sleep 1; i=$((i + 1)); done
    fi
    if [ -d "$HOME_DIR/storage" ]; then say "Storage ready."
    else warn "Storage abhi setup nahi hua. Baad mein chalao: termux-setup-storage (aur Allow dabao)."; fi
  fi

  # ---------------------------------------------------------------- 3. update
  say "Packages update ho rahe hain (pehli baar 2-5 minute)…"
  local APT_OPTS="-o Dpkg::Options::=--force-confnew -o Dpkg::Options::=--force-confdef"
  # shellcheck disable=SC2086
  if ! pkg update -y $APT_OPTS < /dev/null >> "$LOG" 2>&1; then
    warn "pkg update fail hua (mirror slow/band). Ek baar 'termux-change-repo' chalao, koi aur mirror chuno, phir ye command dobara chalao."
  fi
  # shellcheck disable=SC2086
  pkg upgrade -y $APT_OPTS < /dev/null >> "$LOG" 2>&1 || warn "pkg upgrade poora nahi hua (log: ~/.maya/setup.log)."

  # ---------------------------------------------------------------- 4. tools
  local PKGS="git gh ffmpeg python nodejs-lts curl jq termux-api"
  say "Install: $PKGS"
  # shellcheck disable=SC2086
  if ! pkg install -y $APT_OPTS $PKGS < /dev/null >> "$LOG" 2>&1; then
    warn "Ek saath install nahi hua — ek-ek karke try kar rahi hoon."
    local p
    for p in $PKGS; do
      # shellcheck disable=SC2086
      pkg install -y $APT_OPTS "$p" < /dev/null >> "$LOG" 2>&1 || warn "$p install nahi hua."
    done
  fi

  # ---------------------------------------------------------------- 5. allow-external-apps
  local PROPS_DIR="$HOME_DIR/.termux"
  local PROPS="$PROPS_DIR/termux.properties"
  mkdir -p "$PROPS_DIR"
  if [ -f "$PROPS" ]; then
    cp -p "$PROPS" "$PROPS.maya-backup-$(date +%Y%m%d%H%M%S 2>/dev/null || echo old)" 2>/dev/null || true
  fi
  touch "$PROPS"
  if grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*[=:]' "$PROPS"; then
    sed -i -E 's/^[[:space:]]*allow-external-apps[[:space:]]*[=:].*$/allow-external-apps=true/' "$PROPS"
  else
    [ -n "$(tail -c 1 "$PROPS")" ] && echo >> "$PROPS"   # file did not end with a newline
    echo "allow-external-apps=true" >> "$PROPS"
  fi
  # a second properties file (~/.config/termux) is only read when ~/.termux has none; keep both consistent
  local PROPS2="$HOME_DIR/.config/termux/termux.properties"
  if [ -f "$PROPS2" ] && ! grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*[=:][[:space:]]*true' "$PROPS2"; then
    cp -p "$PROPS2" "$PROPS2.maya-backup-$(date +%Y%m%d%H%M%S 2>/dev/null || echo old)" 2>/dev/null || true
    if grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*[=:]' "$PROPS2"; then
      sed -i -E 's/^[[:space:]]*allow-external-apps[[:space:]]*[=:].*$/allow-external-apps=true/' "$PROPS2"
    else
      echo "allow-external-apps=true" >> "$PROPS2"
    fi
  fi
  if command -v termux-reload-settings >/dev/null 2>&1; then
    termux-reload-settings < /dev/null >/dev/null 2>&1 || true
  fi
  if grep -Eq '^allow-external-apps=true$' "$PROPS"; then
    say "allow-external-apps=true set (Maya ab Termux mein command bhej sakti hai)."
  else
    warn "allow-external-apps set nahi hua: $PROPS check karo."
  fi

  # ---------------------------------------------------------------- 6. GitHub
  if command -v gh >/dev/null 2>&1; then
    if [ "$want_github" = 1 ] && ! gh auth status -h github.com >/dev/null 2>&1; then
      say "GitHub login: neeche code dikhega. Enter dabao → browser khulega → code daalo → Authorize."
      if [ -r /dev/tty ]; then
        BROWSER=termux-open-url gh auth login --web -h github.com -p https < /dev/tty || warn "GitHub login poora nahi hua."
      else
        warn "Terminal nahi mila; Maya app > Termux connect > 'GitHub login' dabao."
      fi
    fi
    if gh auth status -h github.com >/dev/null 2>&1; then
      gh auth setup-git -h github.com < /dev/null >/dev/null 2>&1 || true
      if [ -z "$(git config --global user.email 2>/dev/null)" ]; then
        local login uid
        login="$(gh api user -q .login 2>/dev/null)"
        uid="$(gh api user -q .id 2>/dev/null)"
        if [ -n "$login" ] && [ -n "$uid" ]; then
          git config --global user.name "$login"
          git config --global user.email "$uid+$login@users.noreply.github.com"
        fi
      fi
      say "GitHub: logged in ($(gh api user -q .login 2>/dev/null || echo ok))."
    else
      say "GitHub abhi login nahi hai. Login ke liye Maya app > Termux connect > 'GitHub login', ya chalao:  gh auth login --web -h github.com -p https"
    fi
  fi

  # ---------------------------------------------------------------- 7. verdict
  mkdir -p "$HOME_DIR/PriyaCode" 2>/dev/null || true
  local missing="" t
  for t in git gh ffmpeg python node curl jq; do
    command -v "$t" >/dev/null 2>&1 || missing="$missing $t"
  done
  grep -Eq '^allow-external-apps=true$' "$PROPS" || missing="$missing allow-external-apps"
  printf 'version=%s\ndate=%s\nmissing=%s\n' "38" "$(date '+%F %T' 2>/dev/null)" "${missing# }" > "$LOG_DIR/setup_state" 2>/dev/null || true

  echo
  if [ -z "$missing" ]; then
    say "Sab ready! Ab Maya app > Menu > Termux connect > 'Test ping' dabao."
    echo "MAYA_TERMUX_OK"
    return 0
  fi
  warn "Ye abhi baaki hai:$missing  (log: ~/.maya/setup.log). Command dobara chalao; internet theek ho to ho jayega."
  echo "MAYA_TERMUX_PARTIAL missing:$missing"
  return 2
}

maya_setup "$@"
