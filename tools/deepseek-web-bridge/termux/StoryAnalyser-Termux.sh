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
cat > "$HOME/.shortcuts/StoryAnalyser" <<'STORY_SCRIPT'
#!/data/data/com.termux/files/usr/bin/bash
set -eu
umask 077
base="$HOME/.local/share/story-link"
host="$(cat "$base/address")"
socket="$base/session"
target="story@$host"
check() { ssh -F /dev/null -S "$socket" -O check "$target" >/dev/null 2>&1; }
open_app() {
  if command -v am >/dev/null; then
    am start -n com.storyanalyser/.MainActivity >/dev/null 2>&1 || echo 'Open Story Analyser manually.'
  else echo 'Open Story Analyser.'; fi
}
if check; then echo 'Already connected.'; open_app; exit 0; fi
echo "Connecting to the desktop bridge at $host"
echo 'Phone fingerprint to compare on the PC:'
ssh-keygen -lf "$base/phone.pub" -E sha256
echo 'First use only: compare the PC fingerprint below against the PC window before answering yes.'
if ! ssh -F /dev/null -fNM -S "$socket" -p 8788 -i "$base/phone"   -o "UserKnownHostsFile=$base/hosts" -o GlobalKnownHostsFile=/dev/null   -o HostKeyAlias=story-bridge -o StrictHostKeyChecking=ask -o UpdateHostKeys=no   -o IdentitiesOnly=yes -o IdentityAgent=none -o PreferredAuthentications=publickey   -o PasswordAuthentication=no -o ExitOnForwardFailure=yes -o ConnectTimeout=12   -o ServerAliveInterval=20 -o ServerAliveCountMax=3   -L 127.0.0.1:8787:127.0.0.1:8787 "$target"; then
  echo 'Connection failed. Check start-termux.cmd, the PC address, private firewall and Wi-Fi.'
  echo 'If USB mode is still active, run adb reverse --remove tcp:8787 on the PC first.'
  exit 1
fi
stop() { ssh -F /dev/null -S "$socket" -O exit "$target" >/dev/null 2>&1 || true; }
trap stop EXIT
trap 'exit 0' INT TERM HUP
if ! curl --noproxy '*' -fsS --max-time 8 http://127.0.0.1:8787/health | grep -q '"ok":true'; then
  echo 'The bridge did not answer. Check the PC terminal and try again.'
  exit 1
fi
echo 'Connected. First use: enter the PC code in Settings → AI → DeepSeek Web.'
echo 'Keep this Termux session running. Stop with Ctrl+C or the Stop-StoryAnalyser shortcut.'
open_app
while check; do sleep 10; done
STORY_SCRIPT
chmod 700 "$HOME/.shortcuts/StoryAnalyser"
cat > "$HOME/.shortcuts/Stop-StoryAnalyser" <<'STORY_SCRIPT'
#!/data/data/com.termux/files/usr/bin/bash
set -eu
base="$HOME/.local/share/story-link"
ssh -F /dev/null -S "$base/session" -O exit "story@$(cat "$base/address")" 2>/dev/null || echo 'Already stopped.'
STORY_SCRIPT
chmod 700 "$HOME/.shortcuts/Stop-StoryAnalyser"
echo 'Installed. Use Termux:Widget for one-tap launch. First connection starts now.'
exec bash "$HOME/.shortcuts/StoryAnalyser"
