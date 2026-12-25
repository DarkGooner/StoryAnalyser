'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { observeReply, ORIGIN, PATHS } = require('./capture');
const { BridgeError } = require('./errors');

const inputs = [
  'textarea[placeholder*="DeepSeek" i]:visible',
  'textarea[placeholder]:visible',
  'textarea:visible',
  '[contenteditable="true"][role="textbox"]:visible',
  '[contenteditable="true"][data-placeholder]:visible'
].join(', ');
const validPath = new RegExp(PATHS);
const inChat = url => { try { return new URL(url).origin === ORIGIN; } catch { return false; } };
const missing = () => new BridgeError(503, 'login_or_input_required',
  'Sign in at chat.deepseek.com in the bridge window and check that the chat input is available.');
const broken = () => new BridgeError(502, 'upstream_disconnected', 'The web reply ended unexpectedly.');
function webError(status) {
  if ([401,403].includes(status)) return new BridgeError(503, 'session_or_access', 'Check your sign-in and any verification prompt in the bridge window.');
  if (status === 429) return new BridgeError(429, 'rate_limit', 'DeepSeek is limiting requests. Wait before trying again.');
  return new BridgeError(502, 'upstream_http', 'The chat site returned HTTP ' + Number(status) + '.');
}

async function openBrowser(settings) {
  const { chromium } = require('playwright-core');
  const candidates = process.platform === 'win32' ? [require('../sign-in').browser(settings)] : settings.browser ? [settings.browser] :
    process.platform === 'win32' ? ['msedge','chrome'] :
    ['chrome','msedge','/usr/bin/chromium','/usr/bin/chromium-browser'];
  let context;
  for (const candidate of candidates) {
    const custom = path.isAbsolute(candidate);
    if (custom && !fs.existsSync(candidate)) continue;
    try {
      context = await chromium.launchPersistentContext(settings.profile, {
        ...(custom ? { executablePath: candidate } : { channel: candidate }),
        headless: false, viewport: null, chromiumSandbox: true, timeout: 30000,
        handleSIGINT: false, handleSIGTERM: false
      });
      break;
    } catch (err) {
      if (settings.browser) throw err;
    }
  }
  if (!context) throw new Error('Could not open Edge or Chrome. Close any other bridge window, or set DS_BROWSER to the full browser executable path.');
  const login = context.pages()[0] || await context.newPage();
  await login.goto(ORIGIN + '/', { waitUntil: 'domcontentloaded', timeout: 30000 })
    .catch(() => console.warn('Open https://chat.deepseek.com/ in the bridge window when the network is available.'));
  return context;
}

// One page per call prevents unrelated chat history, manually opened tabs,
// and concurrent requests from being mixed into an archive.
async function runInBrowser(context, settings, prompt, onChunk) {
  let page;
  try { page = await context.newPage(); }
  catch { throw new BridgeError(503,'browser_closed','Restart the bridge and sign in.'); }

  let resolveResult, rejectResult, stopped = false, source = '', armTimer;
  const result = new Promise((resolve, reject) => {
    resolveResult = resolve;
    rejectResult = reject;
  });
  function finish(error) {
    if (stopped) return;
    stopped = true;
    clearTimeout(armTimer);
    if (error) rejectResult(error);
    else resolveResult();
  }
  const timer = setTimeout(() => finish(new BridgeError(504, 'timeout', 'Timed out waiting for the web reply.')), settings.timeout * 1000);
  function receive(kind, value) {
    if (stopped || source === 'fallback') return false;
    source = 'fetch';
    clearTimeout(armTimer);
    try {
      if (kind === 'chunk' && typeof value === 'string' && value.length <= 65536) onChunk(value);
      else if (kind === 'end') finish();
      else if (kind === 'http') finish(webError(value));
      else if (kind !== 'start') finish(broken());
    } catch (error) { finish(error); }
    return !stopped;
  }
  page.once('close', () => finish(broken()));
  page.once('crash', () => finish(broken()));

  async function submit() {
    let armed = false;
    await page.exposeBinding('__replyBridgeData', ({ frame }, kind, value) => {
      if (!armed || frame !== page.mainFrame() || !inChat(frame.url())) return false;
      return receive(kind, value);
    });
    await page.addInitScript(observeReply, { origin: ORIGIN, paths: PATHS });
    // A non-fetch transport can still yield the response body at EOF if
    // Chromium retained it. Never consume it twice, or record other calls.
    page.on('response', async response => {
      if (stopped || !armed || source || !inChat(response.url()) ||
          !validPath.test(new URL(response.url()).pathname)) return;
      try {
        const req = response.request();
        if (req.method() !== 'POST' || req.frame() !== page.mainFrame()) return;
        clearTimeout(armTimer);
        if (!response.ok()) { finish(webError(response.status())); return; }
        await response.finished();
        if (source || stopped) return;
        await new Promise(resolve => setTimeout(resolve, 250));
        if (source || stopped) return;
        const body = await response.text();
        if (source || stopped) return;
        source = 'fallback';
        onChunk(body);
        finish();
      } catch (error) { if (!source || source === 'fallback') finish(error instanceof BridgeError ? error : broken()); }
    });
    await page.goto(ORIGIN + '/', { waitUntil: 'domcontentloaded', timeout: 30000 });
    if (!inChat(page.url()) || /\/(?:sign_in|sign_up|login)(?:[/?#]|$)/.test(page.url())) throw missing();
    const input = page.locator(settings.input || inputs).first();
    try {
      await input.waitFor({ state: 'visible', timeout: 15000 });
      if (!inChat(page.url())) throw missing();
      // A redirect into an old chat could disclose previous messages.
      if (/\/chat\/s\//.test(new URL(page.url()).pathname)) {
        throw new BridgeError(409,'existing_chat','The website opened an existing conversation. Open a new blank chat and retry.');
      }
      if (await input.evaluate(el => !!(el.value ?? el.innerText ?? '').trim())) {
        throw new BridgeError(409,'draft_present','The web composer contains an unsent draft. Clear it in the browser before retrying.');
      }
      await input.fill(prompt, { timeout: 7000 });
      const matches = await input.evaluate((el, text) => {
        const value = el.value ?? el.innerText ?? '';
        return value.replace(/\r\n?/g,'\n').trim() === text.replace(/\r\n?/g,'\n').trim();
      }, prompt);
      if (!matches) throw new BridgeError(400,'input_changed','The web composer changed or truncated the prompt. Try a shorter prompt.');
    } catch (error) { throw error instanceof BridgeError ? error : missing(); }
    if (stopped || !inChat(page.url())) throw missing();
    armed = true;
    await page.evaluate(() => window.__replyBridgeArm());
    armTimer = setTimeout(() => finish(new BridgeError(504,'no_stream',
      'No completion stream was observed. Check the login, site availability and send-key setting. The prompt was not retried.')), 45000);
    const button = page.getByRole('button', { name: /^(?:send|send message|发送|发送消息)$/i }).first();
    if (await button.isVisible() && await button.isEnabled()) await button.click({ timeout: 5000 });
    else await input.press('Enter', { timeout: 5000 });
  }

  try {
    submit().catch(err => finish(err instanceof BridgeError ? err :
      new BridgeError(502, 'browser_error', 'Could not submit in the new chat tab. Check the bridge browser and network.')));
    await result;
  } finally {
    clearTimeout(timer);
    clearTimeout(armTimer);
    await page.close().catch(() => {});
  }
}

module.exports = { openBrowser, runInBrowser };
