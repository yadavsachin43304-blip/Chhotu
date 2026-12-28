#!/bin/bash
# v38-brain: dump the exact Gemini Live setup (system prompt + tool declarations + config) built by the app code.
# usage: tests/eval/dump_prompt.sh [outDir] [srcRoot=repo root] [model]
#   e.g. tests/eval/dump_prompt.sh /tmp/v38 ;  tests/eval/dump_prompt.sh /tmp/v37 /path/to/v37/clone
set -e
H=$(cd "$(dirname "$0")"; pwd); REPO=$(cd "$H/../.."; pwd)
OUTD=${1:-/tmp/maya-prompt}; SRCROOT=${2:-$REPO}; MODEL=${3:-gemini-3.8-live}
J=${JDK:-/workspace/work/tools/jdk-17.0.21+9/bin}; AJ=${ANDROID_JAR:-/workspace/work/tools/android.jar}
JSON=${JSON_JAR:-/workspace/work/qa/json.jar}
B=$(mktemp -d)
mkdir -p $B/app $B/stub
$J/javac --release 8 -nowarn -encoding UTF-8 -cp "$AJ" -d $B/app $(find "$SRCROOT/src" -name '*.java') 2>&1 | grep -v '^Note' || true
$J/javac --release 8 -nowarn -encoding UTF-8 -cp "$AJ" -d $B/stub $(find "$H/stubs" -name '*.java') 2>&1 | grep -v '^Note' || true
$J/javac --release 8 -nowarn -encoding UTF-8 -cp "$B/stub:$B/app:$JSON:$AJ" -d $B/app "$H/PromptDump.java" 2>&1 | grep -v '^Note' || true
rm -rf /tmp/maya-eval-ctx
# stubs and real org.json must shadow android.jar (its classes throw "Stub!")
$J/java -Deval.assets="$SRCROOT/assets" -cp "$B/stub:$JSON:$B/app:$AJ" com.priya.ai.PromptDump "$OUTD" "$MODEL"
