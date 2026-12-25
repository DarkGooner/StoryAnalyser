# DeepSeek Web Bridge

Use a local Chat Completions endpoint with your own signed-in [DeepSeek Web](https://chat.deepseek.com/) session. Each request opens a fresh chat tab, sends your text through the composer and saves the streamed answer in a UTF-8 file. An incoming filter notice cannot erase the saved prefix. The wrapper reports the filter to the client.

**Scope.** Only messages sent through this bridge are captured. Chats typed directly in an ordinary browser tab are outside its scope. A reply can be partial or empty if the server stops generation. The bridge cannot recover withheld text, retrieve deleted chats or change the website's copy.

This is an unofficial integration. [DeepSeek's terms](https://cdn.deepseek.com/policies/en-US/deepseek-terms-of-use.html) restrict automated capture. Use it only where authorized. The web UI and stream format can change.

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

## Start on Windows

1. Install [Node.js 22 or newer](https://nodejs.org/) with npm. Keep Edge or Chrome installed.
2. Extract the ZIP to a writable folder. Double-click **start.cmd**. On the first run it installs the pinned Playwright Core dependency from npm. There is no separate browser download.
3. Sign in directly at chat.deepseek.com in the window that opens. Make sure the new-chat composer is ready. Leave the browser and terminal open.
4. Double-click **ask.cmd** to try a message. **replies.cmd** opens the saved answers, even if the server is offline. **show-key.cmd** displays the local API key for your client.

The bridge uses a separate browser profile. You may need to sign in once even if you normally stay signed in to DeepSeek. Do not paste passwords, DeepSeek account tokens or cookies into the terminal. Stop the server with Ctrl+C.

## Connect an API client

| Setting | Value |
| --- | --- |
| Protocol | OpenAI Chat Completions, text only |
| Base URL | `http://127.0.0.1:8787/v1` |
| Model | `deepseek-web` |
| API key | Output of `node client.js key` or **show-key.cmd** |
| Streaming | Supported |
| Concurrent sends | 1 |
| Automatic retries | Set to 0 to avoid duplicate web chats |

The local key is generated on first start. Keep it private. Anyone who can use it on your computer can submit messages through the signed-in account and read archived answers.

### Windows PowerShell example

Run this from the extracted folder while the bridge is running.

```powershell
$key = (node client.js key).Trim()
$headers = @{ Authorization = "Bearer $key" }
$body = @{
    model = "deepseek-web"
    stream = $false
    messages = @(@{ role = "user"; content = "Explain binary search with one example." })
} | ConvertTo-Json -Depth 6

$reply = Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8787/v1/chat/completions" -Headers $headers -ContentType "application/json" -Body ([Text.Encoding]::UTF8.GetBytes($body))
$reply.choices[0].message.content
$reply.archive

$saved = Invoke-RestMethod -Uri "http://127.0.0.1:8787/v1/archive/$($reply.id)" -Headers $headers
$saved.content
```

### Command line on Windows, macOS or Linux

Run in a graphical desktop session with an installed Chrome, Edge or Chromium browser. On Windows with PowerShell use `npm.cmd` if script execution policy prevents `npm` from running.

```sh
npm install --ignore-scripts
node server.js
```

Use a second terminal in the same folder.

```sh
node client.js
node client.js ask "Explain binary search."
node client.js last
node client.js list
node client.js read YOUR_ARCHIVE_ID
```

For a longer prompt, pipe UTF-8 text into `node client.js`. An interactive prompt avoids putting text in shell history. The console removes control codes for display. Use the saved file for the original text.

## Recovery and storage

A uniquely named `.txt` file receives each decoded answer delta before the API client sees it. The bridge flushes that file to storage after every write. A companion `.json` file records the ID, timestamps, source and outcome. A client disconnect leaves the capture running until the web response ends or times out. Keep the bridge browser open. After a crash, the archive API treats an abandoned recording as interrupted.

| Platform | Default location |
| --- | --- |
| Windows | `%LOCALAPPDATA%\DeepSeekBridge\archive` |
| macOS and Linux | `~/.deepseek-bridge/archive` |

**Privacy.** These are plaintext files with no automatic deletion. The bridge excludes prompts, cookies, raw network logs, tool results and separate thinking fragments from its reply archive. Answers can still repeat prompt text. The site's own chat history and the dedicated browser profile can contain conversation and login data. The profile and `api-key.txt` sit beside the archive. Keep the whole directory private. To remove a saved reply, stop the bridge and delete the corresponding `.txt` and `.json` files. To rotate the generated local key, stop the bridge, remove `api-key.txt`, and restart.

## API details

Send `Authorization: Bearer <local-key>` on every endpoint except `/health` and `POST /v1/pair/redeem`, which requires a valid one-time code. The authorized `POST /v1/pair/start` issues that code via `node client.js pair`. The HTTP API listens on IPv4 loopback. The optional SSH link forwards to it. The bridge rejects cross-origin browser requests. Use a desktop or server-side client on the same machine.

| Method | Path | Result |
| --- | --- | --- |
| GET | `/health` | Server mode and liveness, independent of sign-in |
| GET | `/v1/models` | Available local model alias |
| POST | `/v1/chat/completions` | Regular JSON or server-sent events with `stream: true` |
| GET | `/v1/archive?limit=20` | Latest 1–100 records, without answer bodies |
| GET | `/v1/archive/{id}` | Metadata and exact saved text in `content`, including during generation |

The `X-Archive-Id` header is also the completion ID. The final JSON response or last completion chunk includes `archive.id` and `archive.status`. A streaming client receives `data: [DONE]` at the end. If a client discards a filtered message, use the archive endpoint or **replies.cmd**.

| Archive status | Finish reason | Meaning |
| --- | --- | --- |
| `recording` | Pending | Capture in progress |
| `complete` | `stop` | Recognized completion signal |
| `filtered` | `content_filter` | The website signaled filtering or supplied a replacement template. Earlier text is preserved. |
| `replaced` | `error` | A clear or conflicting edit was seen. The first version was kept. |
| `truncated` | `length` | The upstream stream reported a length limit |
| `interrupted` | `error` | Unexpected disconnect, malformed stream or missing completion signal |
| `error` | Error response | See the error code and any partial file |

`error` is a local extension to the usual finish reasons. A partial reply is returned with its status. If there is no answer and the website explicitly filtered it, content is empty and the finish reason is `content_filter`. Other failures without answer text return an HTTP error, or an SSE error if streaming already started.

**Compatibility.** Text messages can be strings or arrays of text parts. Include the history in each request and end with a user message. For multiple messages, the bridge combines role-labeled text into one web prompt. System and developer instructions have no privileged role on the website. Each call can create a new entry in web history. The alias follows the web account's current defaults. The bridge does not select a specific paid API model. Image input, file attachments, tools, structured output and usage counts are unsupported. The web composer controls generation settings. Common sampling parameters, stop sequences and token limits are ignored and listed in `X-Ignored-Parameters`. Request bodies are limited to 2 MiB.

## Configuration and troubleshooting

Set environment variables before starting the server and its command-line client.

| Variable | Default or use |
| --- | --- |
| `DS_BROWSER` | `msedge`, `chrome` or an absolute path to a Chromium executable. Windows tries Edge first. |
| `DS_BRIDGE_PORT` | `8787` |
| `DS_BRIDGE_DIR` | Private data directory for profile, key and replies. Use an absolute path. |
| `DS_BRIDGE_KEY` | Optional override of 16–256 printable ASCII characters without spaces |
| `DS_TIMEOUT_SECONDS` | `600` for the request tab |
| `DS_INPUT_SELECTOR` | Optional Playwright locator when the site's text composer changes |

- **401** means the local key is missing or wrong. Recheck **show-key.cmd**.
- **409** can indicate a busy bridge, existing chat or unsent draft. Finish the prior request or clear the draft yourself.
- **429** means the site rate-limited the request. Wait before trying again.
- **503** can mean sign-in or verification is needed. Use the dedicated browser window.
- **502 or 504** can indicate a site change, missing stream or timeout. Check the web history before sending the same prompt again. If the composer relies on a keyboard shortcut, configure Enter to send.
- **507** means local storage failed. Check permissions and free space. The text file may contain an earlier prefix.

## Test without an account

Install dependencies once with `npm ci --ignore-scripts --omit=optional`. The demo and tests do not need an external connection, Playwright, or a DeepSeek account.

```sh
node --test
node server.js --demo
```

In another terminal run `node client.js ask "test"` followed by `node client.js last`. Both commands should show the same original answer, including an indented line and a whale emoji, with status `filtered`. The demonstration always uses synthetic data. Stop it before starting the live bridge on the same port.

## Implementation notes

The bridge observes a cloned completion response in its own request tab. The original response remains available to the website. If the browser retains a non-fetch response, the adapter can parse that body after it ends. This fallback cannot promise live delivery. Only the first matching completion stream per call is captured. Additional continuation requests are outside that record.

The parser handles the fragment and patch structures described in these [community protocol observations](https://github.com/l-spaces/deepseek-api/blob/master/docs/DeepSeekSSE%E8%A1%8C%E4%B8%BA%E7%BB%93%E6%9E%84%E8%AF%B4%E6%98%8E-2026-04-05.md). It recognizes appends, cumulative snapshots, nested batches, stream status updates and replacement templates. It preserves the first emitted version on conflicting edits, including ordinary corrections. This is a compatibility assumption about an undocumented format. A site update may require changes in `lib/browser.js`, `lib/capture.js` or `lib/stream.js`.
