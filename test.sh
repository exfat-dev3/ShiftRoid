#!/bin/bash
# デスクトップJVMテスト（ピッチ解析・PSOLA変換・WAV/プロジェクト往復）。
set -e
cd "$(dirname "$0")"
TC="${SHIFTROID_TOOLCHAIN:-}"
if [ -z "$JAVA_HOME" ]; then
  for d in "$TC"/jdk-*/; do [ -x "${d}bin/javac" ] && JAVA_HOME="${d%/}"; done
fi
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
PURE="Params Progress Analysis Pitch Shifter Wav Project CurveEdit PitchPoint EditState DirtyTracker ZoomMath"
FILES=""
for c in $PURE; do FILES="$FILES src/jp/kurowa/shiftroid/$c.java"; done
mkdir -p build/test-classes
"$JAVAC" -encoding UTF-8 -d build/test-classes $FILES test/TestMain.java
"$JAVA" -Xmx256m -cp build/test-classes TestMain
