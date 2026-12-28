#!/bin/bash
# v38-termux: runs maya-setup.sh in a FAKE Termux (not on a phone): stub pkg / termux-setup-storage /
# termux-reload-settings / gh, temp HOME + PREFIX. Checks the properties edit (fresh, "= false", commented,
# idempotent re-run, backup kept), the curl|bash pipe path (stdin not swallowed) and the OK / PARTIAL verdict.
# usage: bash tests/maya_setup_sim.sh      (exit 0 = all pass)
set -u
H=$(cd "$(dirname "$0")/.." && pwd)
SCRIPT="$H/maya-setup.sh"
T=$(mktemp -d /tmp/maya-setup-sim.XXXXXX)
fails=0
ok() { if [ "$2" = 0 ]; then echo "PASS $1"; else echo "FAIL $1"; fails=$((fails + 1)); fi; }

mkenv() {   # $1 = name, $2 = "all" | "nogh" (pkg leaves gh missing)
  local E="$T/$1"
  mkdir -p "$E/home" "$E/usr/bin" "$E/sdcard"
  cat > "$E/usr/bin/pkg" <<EOF
#!/bin/bash
echo "pkg \$*" >> "$E/pkg.log"
if [ "\$1" = install ]; then
  for p in "\$@"; do case "\$p" in -*|install|Dpkg*) continue;; esac
    n=\$p; [ "\$p" = nodejs-lts ] && n=node; [ "\$p" = termux-api ] && n=termux-battery-status
    [ "$2" = nogh ] && [ "\$n" = gh ] && continue
    printf '#!/bin/bash\nexit 0\n' > "$E/usr/bin/\$n"; chmod +x "$E/usr/bin/\$n"
  done
fi
exit 0
EOF
  printf '#!/bin/bash\nmkdir -p "$HOME/storage"\n' > "$E/usr/bin/termux-setup-storage"
  printf '#!/bin/bash\necho reload >> "%s/reload.log"\n' "$E" > "$E/usr/bin/termux-reload-settings"
  chmod +x "$E/usr/bin/"*
  echo "$E"
}

run() {   # $1 = env dir, rest = args; runs like `curl ... | bash -s -- args`
  local E="$1"; shift
  # PATH: fake Termux bin first, then only coreutils-ish system dirs (so the sandbox's own git/gh are hidden)
  mkdir -p "$E/sys"
  for c in bash sh date mkdir cp sed grep tail touch sleep printf cat od tr env dirname id; do
    p=$(command -v "$c") && ln -sf "$p" "$E/sys/$c"
  done
  env -i HOME="$E/home" PREFIX="$E/usr" TERMUX_VERSION="${TV:-0.118.3}" PATH="$E/usr/bin:$E/sys" \
    bash -s -- "$@" < <(cat "$SCRIPT"; [ -z "${NOTRAILER:-}" ] && echo 'echo AFTER_SCRIPT_STDIN_OK') > "$E/out.txt" 2>&1
  echo $?
}

# 1. fresh install, all tools come in
E=$(mkenv fresh all); rc=$(run "$E")
grep -q '^MAYA_TERMUX_OK$' "$E/out.txt"; ok "fresh: prints MAYA_TERMUX_OK (rc=$rc)" $?
[ "$rc" = 0 ]; ok "fresh: exit 0" $?
grep -qx 'allow-external-apps=true' "$E/home/.termux/termux.properties"; ok "fresh: allow-external-apps=true written" $?
[ -d "$E/home/storage" ]; ok "fresh: termux-setup-storage ran" $?
grep -q reload "$E/reload.log"; ok "fresh: termux-reload-settings ran" $?
grep -q 'install -y .*git gh ffmpeg python nodejs-lts curl jq termux-api' "$E/pkg.log"; ok "fresh: pkg install list" $?
grep -q '^pkg update -y' "$E/pkg.log"; ok "fresh: pkg update -y" $?
grep -q 'AFTER_SCRIPT_STDIN_OK' "$E/out.txt"; ok "pipe: stdin not swallowed by a prompt" $?
[ -d "$E/home/PriyaCode" ]; ok "fresh: ~/PriyaCode made" $?

# 2. existing "allow-external-apps = false" + other settings kept, backup made, idempotent
E=$(mkenv flip all)
mkdir -p "$E/home/.termux"
printf 'extra-keys = [[ESC, TAB]]\nallow-external-apps = false\nbell-character=ignore' > "$E/home/.termux/termux.properties"
run "$E" >/dev/null
P="$E/home/.termux/termux.properties"
[ "$(grep -c 'allow-external-apps' "$P")" = 1 ] && grep -qx 'allow-external-apps=true' "$P"; ok "flip: false -> true, one line" $?
grep -q 'extra-keys = \[\[ESC, TAB\]\]' "$P" && grep -q 'bell-character=ignore' "$P"; ok "flip: other settings kept" $?
ls "$E/home/.termux/" | grep -q 'termux.properties.maya-backup-'; ok "flip: backup kept" $?
run "$E" >/dev/null; run "$E" >/dev/null
[ "$(grep -c 'allow-external-apps' "$P")" = 1 ]; ok "idempotent: still one line after 3 runs" $?

# 3. commented default line (Termux ships '# allow-external-apps = true') -> appended, comment kept, no glued line
E=$(mkenv commented all)
mkdir -p "$E/home/.termux"; printf '# allow-external-apps = true' > "$E/home/.termux/termux.properties"
run "$E" >/dev/null
P="$E/home/.termux/termux.properties"
grep -qx 'allow-external-apps=true' "$P" && grep -qx '# allow-external-apps = true' "$P"; ok "commented: real line added on its own line" $?

# 4. a tool fails to install -> PARTIAL with the missing name, exit 2
E=$(mkenv nogh nogh); rc=$(NOTRAILER=1 run "$E")
grep -q '^MAYA_TERMUX_PARTIAL missing: gh$' "$E/out.txt"; ok "partial: names missing gh" $?
[ "$rc" = 2 ]; ok "partial: exit 2 (rc=$rc)" $?

# 5. old Play Store Termux warns
E=$(mkenv old all); TV=0.101 run "$E" >/dev/null
grep -q 'bahut purana' "$E/out.txt"; ok "old termux: warning shown" $?

# 6. not inside Termux
rc=$(env -i HOME="$T" PREFIX="$T/none" PATH=/usr/bin:/bin bash "$SCRIPT" > "$T/nt.txt" 2>&1; echo $?)
grep -q 'MAYA_TERMUX_FAIL not_termux' "$T/nt.txt" && [ "$rc" = 1 ]; ok "not termux: clear fail" $?

echo "work dir: $T"
[ $fails = 0 ] && echo "ALL OK" || echo "$fails FAILED"
exit $fails
