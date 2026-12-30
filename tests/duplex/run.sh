#!/bin/bash
# v37-duplex offline audio QA (plain JVM, stubbed android.media).
# usage: tests/duplex/run.sh [Main=DuplexQA|AudioQA] <scenario|all|sweepLocal|sweepServer|sweepLocalQuiet> [args...]
#   env: NOBUILD=1 reuse the last build; JOPT='-Dduplex=true' runs AudioQA in call-duplex mode; JOPT=-Devlog=true event log
#   e.g. tests/duplex/run.sh DuplexQA all ;  tests/duplex/run.sh AudioQA all
# Adapted from priya-qa-harness/audio/run.sh; also compiles VoiceBands, CallControl, SpeakerVerifier, PriyaBus.
H=$(cd "$(dirname "$0")"; pwd); J=${JDK:-/workspace/work/tools/jdk-17.0.21+9/bin}
SRC=${SRC:-$H/../../src/com/priya/ai}
MAIN=DuplexQA; case "$1" in DuplexQA|AudioQA) MAIN=$1; shift;; esac
OUT=${OUT:-/tmp/duplexqa-out}
if [ -z "$NOBUILD" ]; then
rm -rf "$OUT" && mkdir -p "$OUT"
FILES="$SRC/AudioEngine.java $SRC/EchoRef.java $SRC/PriyaBus.java $SRC/SpeakerVerifier.java"
for f in VoiceBands CallControl LipSync; do [ -f "$SRC/$f.java" ] && FILES="$FILES $SRC/$f.java"; done
$J/javac --release 8 -nowarn -encoding UTF-8 -d "$OUT" -cp /workspace/work/tools/android.jar \
  $(find "$H/stubs" "$H/test" -name '*.java') $FILES 2>&1 | grep -v "^Note" 
[ ${PIPESTATUS[0]} -eq 0 ] || { echo "COMPILE FAILED"; exit 2; }
fi
# stubs must shadow android.jar (they come first on the classpath)
exec $J/java $JOPT -cp "$OUT:/workspace/work/tools/android.jar" qa.$MAIN "${@:-all}"
