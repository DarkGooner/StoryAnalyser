#!/data/data/com.termux/files/usr/bin/bash
# One-time setup inside Termux. Rerun when the computer's address changes.
set -eu
umask 077
if ! command -v ssh >/dev/null || ! command -v ssh-keygen >/dev/null || ! command -v curl >/dev/null; then
  pkg install -y openssh curl
fi
base="$HOME/.local/share/story-link"
mkdir -p "$base" "$HOME/.shortcuts"
chmod 700 "$HOME/.shortcuts" "$base"
if [ ! -f "$base/phone" ]; then
  ssh-keygen -q -t ed25519 -N '' -C StoryAnalyser -f "$base/phone"
fi
printf 'Run start-termux.cmd on your PC. Both devices must be on the same trusted Wi-Fi.\n'
read -r -p 'PC IPv4 address printed in the bridge window: ' ip
if [[ ! "$ip" =~ ^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.) ]] ||
   [[ ! "$ip" =~ ^[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}$ ]]; then
  echo "Enter the private IPv4 address only, without a port."
  exit 1
fi
printf '%s\n' "$ip" > "$base/address"
dir="$(cd "$(dirname "$0")" && pwd)"
install -m 700 "$dir/StoryAnalyser" "$HOME/.shortcuts/StoryAnalyser"
install -m 700 "$dir/Stop-StoryAnalyser" "$HOME/.shortcuts/Stop-StoryAnalyser"
echo 'Installed. Use Termux:Widget for one-tap launch. First connection starts now.'
exec bash "$HOME/.shortcuts/StoryAnalyser"
