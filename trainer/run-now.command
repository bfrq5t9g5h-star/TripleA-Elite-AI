#!/bin/bash
# Starts a training run immediately, in the background, surviving this window closing.
# Uses the settings in train.sh (currently: 40 games / 80 hours / 12-round cap).
LOG="$HOME/triplea-claude-ai/trainer.log"
if pgrep -f "claudetrainer.ClaudeTrainer" >/dev/null 2>&1; then
  echo "A training run appears to be active already. Check: tail -f $LOG"
else
  nohup /usr/bin/caffeinate -is /bin/bash "$HOME/triplea-claude-ai/trainer/train.sh" >/dev/null 2>&1 &
  disown
  echo "Training started in the background (40 games / 80 hours)."
  echo "Quit TripleA if it's open - the trainer waits while the app is running."
fi
echo "Watch progress:   tail -f $LOG"
echo "Stop everything:  pkill -f claudetrainer.ClaudeTrainer; pkill -f 'train.sh'"
read -n 1 -s -r -p "Press any key to close..."
