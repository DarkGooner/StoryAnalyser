'use strict';

// This function runs at document start in the bridge's request tab. It has
// no Node access. The account login tab never gets this script.
function observeReply({ origin, paths }) {
  if (window.top !== window || location.origin !== origin) return;
  const allowed = new RegExp(paths);
  const original = window.fetch;
  const send = (...args) => window.__replyBridgeData(...args);
  let armed = false;
  let claimed = false;
  window.__replyBridgeArm = () => { armed = true; };

  async function copy(response) {
    const reader = response.body.getReader();
    const decoder = new TextDecoder('utf-8');
    try {
      if (!await send('start', response.status)) return;
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        const text = decoder.decode(value, {stream: true});
        for (let i = 0; i < text.length;) {
          // Keep complete code points together across browser binding calls.
          let to = Math.min(i + 65536, text.length);
          if (to < text.length && /[\uD800-\uDBFF]/.test(text[to - 1])) --to;
          if (!await send('chunk', text.slice(i, to))) return;
          i = to;
        }
      }
      const tail = decoder.decode();
      if (tail) await send('chunk', tail);
      await send('end', '');
    } catch {
      await send('broken', '').catch(() => {});
    } finally {
      reader.releaseLock();
    }
  }

  window.fetch = function (resource, init) {
    // No request body, headers, cookies, or URL parameters are copied.
    const pending = original.apply(this, arguments);
    if (!armed || claimed) return pending;
    try {
      const method = String(init?.method || resource?.method || 'GET').toUpperCase();
      if (method !== 'POST') return pending;
      const url = new URL(resource?.url || resource, location.href);
      if (url.origin !== origin || !allowed.test(url.pathname)) return pending;
    } catch { return pending; }
    claimed = true;
    // Register before the page consumes it. Never delay, replace, or cancel
    // the page's own response. Only the clone is sent to our parser.
    pending.then(response => {
      if (!response.ok) return send('http', response.status);
      if (!response.body) return send('broken', '');
      return copy(response.clone());
    }, () => send('broken', '')).catch(() => {});
    return pending;
  };
}

const ORIGIN = 'https://chat.deepseek.com';
const PATHS = '^/api/(?:v[0-9]+/)?chat/(?:completion|completions|regenerate|continue)/?$';
module.exports = { observeReply, ORIGIN, PATHS };
