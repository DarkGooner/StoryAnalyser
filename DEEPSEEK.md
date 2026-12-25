# DeepSeek Web and API connections

Bridge files are in tools/deepseek-web-bridge.

## Connect Story Analyser 1.18.2

DeepSeek Web runs on the PC. The Android app uses a local connection over Wi-Fi or USB. Keep the PC awake and the dedicated browser open. Story text sent for analysis goes to DeepSeek. Only use this unofficial integration where authorized.

1. Extract the bridge on Windows. Install Node.js 22 or newer and Chrome or Edge. Run **sign-in.cmd**, sign in with Google at chat.deepseek.com, then close the dedicated browser once the chat loads.
2. For Wi-Fi run **start-termux.cmd**. Select your trusted private network address if asked. Allow the firewall prompt on private networks only. Leave the window open. The SSH listener uses TCP 8788 and accepts one approved phone. Keep the HTTP port at 8787.
3. Install Termux and Termux:Widget from the same source. Put **StoryAnalyser-Termux.sh** from the termux folder in Downloads on Android. In Termux run `termux-setup-storage`, grant access, then run `bash ~/storage/downloads/StoryAnalyser-Termux.sh`. Enter the PC address displayed in the window.
4. Match the PC fingerprint before typing **yes** on Android. Match the phone fingerprint before typing **YES** on Windows. If either differs, stop. On first approval the PC prints an eight-digit app code. Run **pair.cmd** if it expires after two minutes or five unsuccessful attempts.
5. Open **Settings → AI**, enable AI features, add **DeepSeek Web**, enter the code, choose **Pair with PC**, test and save. An existing paired PC connection can be reused. Former phone connections need pairing.
6. Add Termux:Widget to the home screen and refresh it. Tap **StoryAnalyser** to reconnect when the PC bridge is running. Open the app manually if Android blocks automatic launch. Leave the Termux session running. Tap **Stop-StoryAnalyser** or press Ctrl+C to disconnect.

If the IP changes, stop the link and rerun the installer. If Wi-Fi blocks device-to-device traffic, use USB. To revoke a phone, stop the server and remove termux-phone.pub in the PC bridge data directory. Rotate the local API key too if the phone is lost. Never share the browser profile, private keys or archive.

### USB alternative

Stop the Termux link. Install Android Platform-Tools, enable USB debugging and authorize your PC. Run **start.cmd** and **connect-android.cmd**. Choose Y for a pairing code on first use. Repeat the connection step after reconnecting USB. Before returning to Wi-Fi remove the USB mapping with `adb reverse --remove tcp:8787`.

### Concurrent requests and saved replies

The Android app queues DeepSeek Web requests one at a time. A separate client may receive HTTP 409 while busy. Saved replies shows recent responses from the PC. The private PC archive stores plaintext already received, including partial answers. It cannot recover text the website never transmitted. Old on-device archives are no longer shown.

For API providers, edit a connection and choose **Add another key** or paste multiple keys, then **Test all keys**. Concurrent calls prefer less busy available keys. Rate limits and invalid credentials take a key out of rotation. Account-wide limits still apply. Reading retries reload saved keys.
