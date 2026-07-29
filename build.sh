#!/usr/bin/env bash
# Build the Claude AI classes against the installed TripleA jar.
#
#   ./build.sh          compile + verify class version (does NOT touch the game)
#   ./build.sh --patch  compile, then patch the classes into TripleA.app (backs up first)
#
# Requires JDK 25 (matches TripleA's bundled JRE). `brew install openjdk@25`; ~/.zshrc puts it
# on PATH. Compiling with a newer JDK produces class files the game cannot load.
set -euo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC="$PROJ/src"
OUT="$PROJ/build/classes"
APPBIN="/Applications/TripleA.app/Contents/Resources/app/bin"

JAR="$(ls "$APPBIN"/game-headed-*.jar 2>/dev/null | grep -vE 'backup|turnlevel-v1' | head -1)"
[ -n "$JAR" ] || { echo "FATAL: TripleA game jar not found in $APPBIN"; exit 1; }

# Compile only the files we actually author/modify. The other sources in src/ are decompiled
# engine classes kept for reference — they still contain decompiler artifacts (lombok imports,
# bad casts) and do NOT compile, but their correct compiled forms are already inside the jar, so
# javac resolves them from there. Add a file here only when you start editing it.
SOURCES=(
  "$SRC/games/strategy/triplea/ai/fast/ClaudeBrain.java"
  "$SRC/games/strategy/triplea/ai/fast/FastAi.java"
  "$SRC/games/strategy/triplea/ai/fast/board/TerritoryGraph.java"
  "$SRC/games/strategy/triplea/ai/fast/board/SearchState.java"
  "$SRC/games/strategy/triplea/ai/fast/board/BoardSnapshot.java"
  "$SRC/games/strategy/triplea/ai/fast/classify/TerritoryRole.java"
  "$SRC/games/strategy/triplea/ai/fast/classify/FrontClassifier.java"
  "$SRC/games/strategy/triplea/ai/fast/combat/UnitProfile.java"
  "$SRC/games/strategy/triplea/ai/fast/combat/AirReach.java"
  "$SRC/games/strategy/triplea/ai/fast/combat/DeterministicCombatModel.java"
  "$SRC/games/strategy/triplea/ai/fast/eval/EvalWeights.java"
  "$SRC/games/strategy/triplea/ai/fast/eval/PositionEvaluator.java"
  "$SRC/games/strategy/triplea/ai/fast/tactics/Tactic.java"
  "$SRC/games/strategy/triplea/ai/fast/tactics/TacticMove.java"
  "$SRC/games/strategy/triplea/ai/fast/tactics/CombinedMove.java"
  "$SRC/games/strategy/triplea/ai/fast/tactics/TacticMoveGenerator.java"
  "$SRC/games/strategy/triplea/ai/fast/search/SearchResult.java"
  "$SRC/games/strategy/triplea/ai/fast/search/MoveApplier.java"
  "$SRC/games/strategy/triplea/ai/fast/search/AlphaBetaSearch.java"
  "$SRC/games/strategy/triplea/ai/fast/purchase/PurchasePlanner.java"
  "$SRC/games/strategy/triplea/ai/fast/translate/RootMoveMaterializer.java"
  "$SRC/games/strategy/triplea/ai/fast/translate/AirCombatPlanner.java"
  "$SRC/games/strategy/triplea/ai/fast/translate/AirLandingPlanner.java"
  "$SRC/games/strategy/triplea/ai/fast/translate/PurchaseMaterializer.java"
  "$SRC/games/strategy/triplea/ai/fast/translate/PlaceMaterializer.java"
)

echo ">> JDK:  $(javac -version 2>&1)"
echo ">> jar:  $(basename "$JAR")"
rm -rf "$OUT"; mkdir -p "$OUT"

echo ">> compiling ${#SOURCES[@]} source file(s)"
javac --release 25 -nowarn -d "$OUT" -cp "$JAR" "${SOURCES[@]}"

# TripleA's JRE is Java 25 == class file major version 69. Anything higher won't load.
major="$(javap -v -cp "$OUT" games.strategy.triplea.ai.fast.ClaudeBrain 2>/dev/null | awk '/major version/{print $3; exit}')"
echo ">> class file major version: $major (must be 69 for TripleA's Java 25 runtime)"
[ "$major" = "69" ] || { echo "FATAL: wrong class version — the game would refuse to load these."; exit 1; }
echo ">> OK: compiled classes are loadable by TripleA"
find "$OUT" -name '*.class' | sed "s|$OUT/|   |"

if [ "${1:-}" = "--patch" ]; then
  BAK="$JAR.bak-$(date +%Y%m%d-%H%M%S)"
  echo ">> backing up jar -> $(basename "$BAK")"
  cp "$JAR" "$BAK"
  echo ">> patching classes into the game jar"
  (cd "$OUT" && jar uf "$JAR" $(find . -name '*.class' | sed 's|^\./||'))
  echo ">> patched. Restart TripleA to pick it up."
fi
