#!/usr/bin/env bash
# One training "island": a perpetual loop of headless self-play games, all writing learning
# state into this island's own data dir (so parallel islands never contend on the same files).
# The Claude AI reads/writes weights from $CLAUDE_AI_DIR, overridden here per island.
#
# usage: island-loop.sh <islandId>
set -u

ID="${1:?island id required}"
# Distributed fleet spans two users (acropolis=student, nodes=beowulf) on a shared filesystem;
# umask 000 keeps everything both create mutually read/writable so the coordinator and island
# processes never collide on ownership.
umask 000
ROOT="${TRIPLEA_CLAUDE_ROOT:-$HOME/triplea-claude}"
JAVA="$ROOT/jre/bin/java"
JAR="$ROOT/game-headed-claude.jar"
TRAINER_CLASSES="$ROOT/trainer/classes"
LOGBACK="$ROOT/trainer/trainer-logback.xml"
XML="${MAP_XML:-$ROOT/maps/world_war_ii_global/world_war_ii_global-master/map/games/ww2global40_2nd_edition.xml}"

ISLAND_DIR="$ROOT/islands/$ID"
mkdir -p "$ISLAND_DIR"
chmod 777 "$ISLAND_DIR" 2>/dev/null || true
LOG="$ISLAND_DIR/island.log"

# Warm-start: if this island has no weights yet, seed each power from the seed BASE weights only
# (base.* lines), so the ES starts from David's tuned point with fresh ES state on the new fitness.
if ! ls "$ISLAND_DIR/"weights-*.properties >/dev/null 2>&1 && ls "$ROOT/seed/"weights-*.properties >/dev/null 2>&1; then
  for sf in "$ROOT/seed/"weights-*.properties; do
    grep '^base\.' "$sf" > "$ISLAND_DIR/$(basename "$sf")"
  done
fi

XMX="${GAME_XMX:-3g}"
MAX_ROUNDS="${MAX_ROUNDS:-14}"
MAX_MIN="${MAX_MIN:-25}"      # per-game wall-clock cap (minutes)

log() { echo "$(date '+%F %T') [i$ID] $*" >> "$LOG"; }

log "island loop starting: dir=$ISLAND_DIR xmx=$XMX maxRounds=$MAX_ROUNDS maxMin=$MAX_MIN"
if [ ! -x "$JAVA" ]; then log "FATAL: jre not found at $JAVA"; exit 1; fi
if [ ! -f "$JAR" ];  then log "FATAL: jar not found at $JAR"; exit 1; fi
if [ ! -f "$XML" ];  then log "FATAL: map xml not found at $XML"; exit 1; fi

g=0
while true; do
  # stop file lets the coordinator/operator drain the fleet cleanly
  if [ -f "$ROOT/STOP" ]; then log "STOP file present - island exiting after $g games"; exit 0; fi

  # apply any migrations the coordinator queued (race-free: only between games, before load)
  if [ -d "$ISLAND_DIR/.migrate" ]; then
    for mf in "$ISLAND_DIR/.migrate/"weights-*.properties; do
      [ -f "$mf" ] || continue
      base=$(basename "$mf")
      mv -f "$mf" "$ISLAND_DIR/$base" && log "applied migration $base"
    done
  fi

  g=$((g+1))
  log "---- game $g starting"
  "$JAVA" -Xmx"$XMX" -Djava.awt.headless=true \
      -Dclaude.ai.dir="$ISLAND_DIR" \
      -Dclaude.ai.runId="i${ID}" \
      -Dlogback.configurationFile="$LOGBACK" \
      -cp "$JAR:$TRAINER_CLASSES" claudetrainer.ClaudeTrainer "$XML" "$MAX_ROUNDS" "$MAX_MIN" \
      >> "$LOG" 2>&1
  rc=$?
  log "---- game $g ended rc=$rc"
  # small jitter so islands don't all hit the coordinator/disk at once
  sleep $(( (RANDOM % 5) + 1 ))
done
