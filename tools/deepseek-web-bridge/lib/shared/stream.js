'use strict';

// Browser reads, UTF-8 code points, SSE lines and JSON events have different
// boundaries. The browser supplies decoded strings. Never trim a reply token.
class EventStream {
  constructor(onEvent) {
    this.onEvent = onEvent;
    this.left = '';
    this.event = '';
    this.data = [];
    this.size = 0;
    this.afterCR = false;
    this.first = true;
  }

  push(chunk) {
    if (!chunk) return;
    if (this.first) chunk = chunk.replace(/^\uFEFF/, '');
    this.first = false;
    if (this.afterCR && chunk[0] === '\n') chunk = chunk.slice(1);
    this.afterCR = chunk.endsWith('\r');
    const lines = (this.left + chunk).split(/\r\n|[\r\n]/);
    this.left = lines.pop();
    for (const line of lines) this.line(line);
    if (this.left.length + this.size > 4_194_304) throw new Error('Event too large');
  }

  line(line) {
    if (line === '') {
      if (this.event || this.data.length) this.onEvent(this.event || 'message', this.data.join('\n'));
      this.event = '';
      this.data = [];
      this.size = 0;
      return;
    }
    const at = line.indexOf(':');
    const field = at < 0 ? line : line.slice(0, at);
    const value = at < 0 ? '' : line.slice(at + 1).replace(/^ /, '');
    if (field === 'event') this.event = value;
    if (field === 'data') {
      this.size += value.length + 1;
      if (this.size > 4_194_304) throw new Error('Event too large');
      this.data.push(value);
    }
  }

  end() {
    if (this.left) this.line(this.left);
    this.left = '';
    this.line('');
  }
}

const upper = s => typeof s === 'string' ? s.toUpperCase() : '';
const textOf = v => typeof v === 'string' ? v :
  typeof v?.content === 'string' ? v.content : typeof v?.text === 'string' ? v.text : null;
const isAnswer = type => ['RESPONSE', 'TEXT', 'ANSWER'].includes(upper(type));
const isFilter = value => /^(?:CONTENT_FILTER(?:ED)?|FILTERED|CENSORED|BLOCKED|REFUSAL|REJECTED|CONTENT_BLOCKED|SENSITIVE)$/.test(upper(value));
const isPatch = obj => obj && typeof obj === 'object' && typeof obj.p === 'string';

// The first emitted version is immutable. Later replacements and moderation
// notices change the outcome, never the stored or already-forwarded prefix.
class Reply {
  constructor(onText) {
    this.onText = onText;
    this.text = '';
    this.carry = '';
    this.parts = [];
    this.active = 'content';
    this.operation = 'APPEND';
    this.status = '';
    this.finished = false;
    this.filtered = false;
    this.replaced = false;
    this.failed = false;
    this.truncated = false;
    this.malformed = 0;
    this.sse = new EventStream((event, data) => this.event(event, data));
  }

  push(chunk) { this.sse.push(chunk); }
  end() {
    this.sse.end();
    if (this.carry) this.malformed++;
  }

  get outcome() {
    if (this.filtered) return 'filtered';
    if (this.replaced) return 'replaced';
    if (this.failed || this.malformed) return 'interrupted';
    if (this.truncated) return 'truncated';
    if (this.status === 'INCOMPLETE' || this.status === 'AUTO_CONTINUE') return 'interrupted';
    return this.finished && this.text ? 'complete' : 'interrupted';
  }

  checkStatus(value, advisory = false) {
    const s = upper(value);
    if (isFilter(s)) this.filtered = true;
    if (advisory || !s) return;
    this.status = s;
    if (['FINISHED', 'STOP', 'DONE', 'COMPLETED'].includes(s)) this.finished = true;
    if (['LENGTH', 'MAX_TOKENS', 'CONTEXT_LENGTH_EXCEEDED'].includes(s)) this.truncated = true;
    if (['FAILED', 'ERROR', 'INTERRUPTED', 'ABORTED', 'CANCELLED', 'CANCELED', 'INSUFFICIENT_SYSTEM_RESOURCE'].includes(s)) this.failed = true;
  }

  add(text) {
    if (!text || this.filtered || this.replaced) return;
    if (this.text.length + text.length > 8_388_608) throw new Error('Reply too large');
    // Escaped UTF-16 halves can also span *JSON events*. Saving either
    // half to UTF-8 on its own would irreversibly replace the character.
    text = this.carry + text;
    this.carry = /[\uD800-\uDBFF]$/.test(text) ? text.slice(-1) : '';
    if (this.carry) text = text.slice(0, -1);
    if (!text) return;
    if (!text.isWellFormed()) { this.malformed++; text = text.toWellFormed(); }
    this.onText(text);
    this.text += text;
  }

  // A snapshot may repeat the entire prefix or extend it. A divergent
  // snapshot signals an edit. Do not splice a new answer onto the old one.
  snapshot(text) {
    const prefix = this.text + this.carry;
    if (!text.startsWith(prefix)) this.replaced = true;
    else this.add(text.slice(prefix.length));
  }

  fragments(list, append) {
    if (!Array.isArray(list)) return;
    const items = [];
    let template = false;
    for (const f of list) {
      const type = upper(f?.type);
      if (type === 'TEMPLATE_RESPONSE' || isFilter(f?.status)) {
        template = true;
        break;
      }
      items.push({ type, text: isAnswer(type) ? textOf(f) || '' : '' });
    }
    if (append) {
      this.parts.push(...items);
      for (const item of items) this.add(item.text);
    } else {
      this.parts = items;
      this.snapshot(items.map(i => i.text).join(''));
    }
    if (template) this.filtered = true;
    this.active = 'fragments/-1/content';
    this.operation = 'APPEND';
  }

  envelope(r) {
    if (!r || typeof r !== 'object') return;
    this.checkStatus(r.status);
    this.checkStatus(r.quasi_status, true);
    if (Array.isArray(r.fragments)) {
      this.fragments(r.fragments, false);
      if (!r.fragments.length) this.active = 'content';
    } else if (typeof r.content === 'string') {
      this.snapshot(r.content);
      this.active = 'content';
      this.operation = 'APPEND';
    }
  }

  patch(item, prefix = '', depth = 0) {
    if (depth > 16) throw new Error('Nested patch limit');
    if (!item || typeof item !== 'object') return;
    const v = item.v;
    const pathGiven = typeof item.p === 'string';
    const raw = pathGiven ? item.p.replace(/^\/+/, '') : '';
    const path = /^(?:response|fragments)(?:\/|$)/.test(raw) ? raw.replace(/^response\/?/, '') :
      pathGiven ? [prefix,raw].filter(Boolean).join('/') : this.active;
    const op = upper(item.o) || (pathGiven ? 'SET' : this.operation);
    if (v?.response && typeof v.response === 'object') {
      this.envelope(v.response);
      return;
    }
    if (Array.isArray(v) && (op === 'BATCH' || (!pathGiven && v.some(isPatch)))) {
      for (const child of v) this.patch(child, pathGiven ? path : prefix, depth + 1);
      return;
    }
    if (!path || (!pathGiven && v && typeof v === 'object' && 'fragments' in v)) {
      this.envelope(v);
      return;
    }
    if (path === 'fragments' && Array.isArray(v)) {
      this.fragments(v, op === 'APPEND');
      return;
    }
    this.active = path;
    this.operation = op;
    if (path === 'status' || path === 'quasi_status' || path === 'finish_reason') {
      this.checkStatus(v, path === 'quasi_status');
      return;
    }
    const str = textOf(v);
    const removing = ['REMOVE', 'DELETE', 'CLEAR'].includes(op);
    if (path === 'content' || path === 'text') {
      if (removing || v === null) this.replaced ||= !!this.text;
      else if (str !== null) {
        if (op === 'APPEND') this.add(str);
        else this.snapshot(str);
      }
      return;
    }
    if (path === 'fragments' && (removing || v === null)) this.replaced ||= !!this.text;
    const match = /^fragments\/(-?\d+)(?:\/(content|text|status|type))?$/.exec(path);
    if (!match) return;
    const index = Number(match[1]);
    const part = this.parts.at(index);
    if (match[2] === 'status') return this.checkStatus(v, true);
    if (!part) {
      // Some streams omit the initial RESPONSE fragment or use a legacy
      // content path. Don't infer an answer from an unknown typed fragment.
      if (!this.parts.length && [-1,0].includes(index) && match[2] === 'content' && str !== null) {
        if (op === 'APPEND') this.add(str);
        else this.snapshot(str);
      }
      return;
    }
    if (removing || v === null) {
      if (part.text) this.replaced = true;
      return;
    }
    if (!match[2] || match[2] === 'type') {
      const type = upper(match[2] ? v : v?.type);
      if (type === 'TEMPLATE_RESPONSE') this.filtered = true;
      if (part.text && !isAnswer(type)) this.replaced = true;
      part.type = type;
      if (match[2]) return;
    }
    if (str === null || !isAnswer(part.type)) return;
    if (op === 'APPEND' && part === this.parts.at(-1)) {
      part.text += str;
      this.add(str);
    } else {
      part.text = op === 'APPEND' ? part.text + str : str;
      this.snapshot(this.parts.map(i => i.text).join(''));
    }
  }

  event(event, data) {
    const kind = event.toLowerCase();
    if (kind === 'finish' || data.trim() === '[DONE]') this.finished = true;
    if (isFilter(event)) this.filtered = true;
    if (kind === 'error') this.failed = true;
    if (!['message','finish','error'].includes(kind) || !data.trim() || data.trim() === '[DONE]') return;
    let msg;
    try { msg = JSON.parse(data); }
    catch { if (kind === 'message') this.malformed++; return; }
    if (!msg || typeof msg !== 'object') return;
    if (msg.event === 'finish') this.finished = true;
    if (msg.error || (typeof msg.code === 'number' && msg.code !== 0)) this.failed = true;
    this.checkStatus(msg.status);
    this.checkStatus(msg.finish_reason);
    if (msg.choices?.[0]) {
      const choice = msg.choices[0];
      this.add(textOf(choice.delta));
      if (choice.message) this.snapshot(textOf(choice.message) || '');
      this.checkStatus(choice.finish_reason);
      return;
    }
    if (msg.response) this.envelope(msg.response);
    else if (Array.isArray(msg)) for (const item of msg) this.patch(item);
    else if ('v' in msg || 'p' in msg) this.patch(msg);
  }
}

module.exports = { EventStream, Reply };
