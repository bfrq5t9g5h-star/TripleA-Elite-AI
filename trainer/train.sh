#!/bin/bash
# Claude AI automated training loop for TripleA (Global 1940 2nd Edition).
# One JVM per game: Claude Learning AI on a random side vs random Hard+/Hard/(Easy) mix,
# capped at MAX_ROUNDS rounds. Learning persists in ~/triplea-claude-ai/ across games.
#
# Config via environment or edit here:
GAMES="${GAMES:-40}"           # max games this run
MAX_ROUNDS="${MAX_ROUNDS:-12}" # per-game round cap
MAX_MIN="${MAX_MIN:-150}"      # per-game wall-clock cap (minutes)
MAX_HOURS="${MAX_HOURS:-80}"   # total run length cap (hours)

DIR="$HOME/triplea-claude-ai"
TRAINER="$DIR/trainer"
LOG="$DIR/trainer.log"
JAVA="/Applications/TripleA.app/Contents/Resources/jre.bundle/Contents/Home/bin/java"
JAR=$(ls /Applications/TripleA.app/Contents/Resources/app/bin/game-headed-*.jar 2>/dev/null | grep -v backup | head -1)

log() { echo "$(date '+%F %T') $*" >> "$LOG"; }

log "==== training run starting: GAMES=$GAMES MAX_ROUNDS=$MAX_ROUNDS MAX_MIN=$MAX_MIN MAX_HOURS=$MAX_HOURS ===="

if [ ! -x "$JAVA" ]; then log "FATAL: bundled JRE not found at $JAVA"; exit 1; fi
if [ -z "$JAR" ]; then log "FATAL: game jar not found in TripleA.app"; exit 1; fi

# ---- locate the Global 1940 2nd Edition map XML (cached after first find)
MAP_CACHE="$TRAINER/map-path.txt"
XML=""
if [ -f "$MAP_CACHE" ]; then XML=$(cat "$MAP_CACHE"); fi
if [ -z "$XML" ] || [ ! -f "$XML" ]; then
  # search by CONTENT (game name attribute), not filename - map files use odd names
  XML=$(find "$HOME/triplea" "$HOME/Documents/triplea" "$HOME/triplea2" \
        -maxdepth 9 -iname "*.xml" -path "*games*" 2>/dev/null \
        | while read -r f; do
            if head -c 4000 "$f" | grep -q 'name="World War II Global 1940 2nd Edition"'; then
              echo "$f"; break
            fi
          done | head -1)
  [ -n "$XML" ] && echo "$XML" > "$MAP_CACHE"
fi
if [ -z "$XML" ]; then
  log "FATAL: could not find the Global 1940 2nd Edition map XML. Open TripleA and (re)download the map, then rerun."
  exit 1
fi
log "map: $XML"
log "jar: $JAR"

END=$(( $(date +%s) + MAX_HOURS * 3600 ))
i=1
while [ "$i" -le "$GAMES" ] && [ "$(date +%s)" -lt "$END" ]; do
  # don't fight a live TripleA session for the weight files
  if pgrep -f "install4j.*TripleA|game-headed.*\.jar" >/dev/null 2>&1; then
    log "TripleA appears to be running - waiting 10 min before game $i"
    sleep 600
    continue
  fi
  log "---- game $i/$GAMES starting"
  "$JAVA" -Xmx4g -Djava.awt.headless=true \
      -Dlogback.configurationFile="$TRAINER/trainer-logback.xml" \
      -cp "$JAR:$TRAINER/classes" claudetrainer.ClaudeTrainer "$XML" "$MAX_ROUNDS" "$MAX_MIN" \
      >> "$LOG" 2>&1 &
  PID=$!
  ( sleep $(( (MAX_MIN + 20) * 60 )); kill -9 "$PID" 2>/dev/null ) & WD=$!
  wait "$PID"; RC=$?
  kill "$WD" 2>/dev/null; wait "$WD" 2>/dev/null
  log "---- game $i finished (exit=$RC)"
  i=$(( i + 1 ))
  sleep 5
done
log "==== training run complete ($((i-1)) games attempted) ===="
