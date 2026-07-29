#!/usr/bin/env bash
# Node-local: thoroughly stop all TripleA training on THIS node. Kills island loops first (so they
# stop respawning games), then the game JVMs, over several passes. Prints what remains.
for pass in 1 2 3 4 5 6; do
  pkill -9 -f 'island-loop.sh'          2>/dev/null
  pkill -9 -f 'claudetrainer.ClaudeTrainer' 2>/dev/null
  pkill -9 -f 'triplea-claude.*jre/bin/java' 2>/dev/null
  sleep 1
done
echo "$(hostname) loops=$(pgrep -f island-loop.sh | wc -l) games=$(pgrep -f claudetrainer | wc -l)"
