#!/bin/bash
# One-time installer: arms the Monday 8:00 AM training schedule.
set -e
SRC="$HOME/triplea-claude-ai/trainer/com.davidcoppock.triplea-claude-trainer.plist"
DST="$HOME/Library/LaunchAgents/com.davidcoppock.triplea-claude-trainer.plist"
mkdir -p "$HOME/Library/LaunchAgents"
cp "$SRC" "$DST"
launchctl unload "$DST" 2>/dev/null || true
launchctl load -w "$DST"
chmod +x "$HOME/triplea-claude-ai/trainer/train.sh" 2>/dev/null || true
echo ""
echo "Scheduled: training starts automatically every Monday at 8:00 AM."
echo "It runs up to 40 games / 10 hours, capped at 12 rounds per game."
echo "Watch progress:  ~/triplea-claude-ai/trainer.log  and history.csv"
echo ""
echo "To run a training session RIGHT NOW instead:  bash ~/triplea-claude-ai/trainer/train.sh"
echo "To remove the schedule:  launchctl unload -w \"$DST\" && rm \"$DST\""
read -n 1 -s -r -p "Press any key to close..."
