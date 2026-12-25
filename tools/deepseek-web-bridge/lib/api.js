'use strict';

const http = require('node:http');
const { randomInt, timingSafeEqual } = require('node:crypto');
const { Record, readRecord, listRecords } = require('./local');
const { BridgeError } = require('./errors');
const { Reply } = require('./stream');

const MODEL = 'deepseek-web';
const MAX_REQUEST = 2 * 1024 * 1024;
const reasons = { complete: 'stop', filtered: 'content_filter', truncated: 'length',
  replaced: 'error', interrupted: 'error', error: 'error' };

function json(res, status, value) {
  if (res.destroyed || res.writableEnded) return;
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify(value));
}

function authorized(req, key) {
  const expected = Buffer.from('Bearer ' + key);
  const actual = Buffer.from(req.headers.authorization || '');
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

function bad(message) { return new BridgeError(400, 'invalid_request', message); }
function failure(err) {
  if (err instanceof BridgeError) return err;
  return new BridgeError(500, 'internal_error', 'The local bridge failed. Check storage and restart if necessary.');
}
function errorBody(err, id) {
  return { error: { message: err.message, type: err.status < 500 ? 'invalid_request_error' : 'api_error',
    code: err.code, ...(id ? { archive_id: id } : {}) } };
}

async function payload(req) {
  if (!/^application\/json(?:\s*;|$)/i.test(req.headers['content-type'] || '')) {
    throw new BridgeError(415, 'content_type', 'Use application/json.');
  }
  const parts = [];
  let bytes = 0;
  for await (const block of req) {
    bytes += block.length;
    if (bytes > MAX_REQUEST) throw new BridgeError(413, 'too_large', 'Request exceeds 2 MiB.');
    parts.push(block);
  }
  try { return JSON.parse(Buffer.concat(parts).toString('utf8')); }
  catch { throw bad('Invalid JSON.'); }
}

function parse(body) {
  if (!body || !Array.isArray(body.messages) || !body.messages.length) throw bad('Supply a non-empty messages array.');
  if (body.model !== undefined && body.model !== MODEL) throw bad('Use model deepseek-web.');
  if (body.stream !== undefined && typeof body.stream !== 'boolean') throw bad('stream must be a boolean.');
  if (body.n !== undefined && body.n !== 1) throw bad('Only n=1 is supported.');
  if (body.tools?.length || body.functions?.length || (body.tool_choice && body.tool_choice !== 'none') ||
      (body.response_format && body.response_format.type !== 'text')) {
    throw bad('Only text chat is supported. Disable tools and structured output.');
  }
  const messages = body.messages.map(msg => {
    if (!['developer','system','user','assistant'].includes(msg?.role)) throw bad('Unsupported message role.');
    let content = msg.content;
    if (Array.isArray(content)) {
      if (!content.every(p => p?.type === 'text' && typeof p.text === 'string')) throw bad('Use text content parts only.');
      content = content.map(p => p.text).join('');
    }
    if (typeof content !== 'string' || !content.trim() || content.includes('\u0000')) throw bad('Each message needs non-empty text.');
    return { role: msg.role, content };
  });
  if (messages.at(-1).role !== 'user') throw bad('End the messages array with a user message.');
  const prompt = messages.length === 1 ? messages[0].content :
    'Continue this conversation by answering the final user message.\n\n' +
      messages.map(m => '[' + m.role + ']\n' + m.content).join('\n\n');
  const ignored = ['temperature','top_p','max_tokens','max_completion_tokens','stop','seed','presence_penalty',
    'frequency_penalty','logprobs','stream_options','reasoning_effort'].filter(k => body[k] != null);
  return { prompt, stream: body.stream === true, ignored };
}

// Response writes are best-effort after persistence. Losing a client must
// never cancel an in-progress capture or prevent subsequent file writes.
function sink(res, info, stream) {
  const base = { id: info.id, created: info.created, model: MODEL };
  const alive = () => !res.destroyed && !res.writableEnded;
  let started = false;
  function write(value) {
    if (!alive()) return;
    if (res.writableLength > 2 * 1024 * 1024) { res.destroy(); return; }
    try { res.write(value); } catch { res.destroy(); }
  }
  function chunk(delta, reason = null, extra = {}) {
    const obj = { ...base, object: 'chat.completion.chunk',
      choices: [{ index: 0, delta, finish_reason: reason }], ...extra };
    write('data: ' + JSON.stringify(obj) + '\n\n');
  }
  function begin() {
    if (started || !alive()) return;
    started = true;
    res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'X-Accel-Buffering': 'no' });
    chunk({ role: 'assistant', content: '' });
  }
  const interval = stream ? setInterval(() => {
    if (alive()) { begin(); write(': waiting\n\n'); }
  }, 12000) : null;

  return {
    send(text) { if (stream && alive()) { begin(); chunk({ content: text }); } },
    finish(text, status, reason, error) {
      clearInterval(interval);
      if (!alive()) return;
      const archive = { id: base.id, status, ...(error ? { error: error.code } : {}) };
      if (error && !text && !started) return json(res, error.status, errorBody(error, base.id));
      if (stream) {
        begin();
        if (error && !text) write('data: ' + JSON.stringify(errorBody(error, base.id)) + '\n\n');
        else chunk({}, reason, { archive });
        if (alive()) res.end('data: [DONE]\n\n');
      } else {
        json(res, 200, { ...base, object: 'chat.completion', archive,
          choices: [{ index: 0, message: { role: 'assistant', content: text }, finish_reason: reason }] });
      }
    }
  };
}

function makeServer({ key, dir, source, run }) {
  let active = null;
  let pairing = null;

  async function complete(req, res) {
    const request = parse(await payload(req));
    if (active) throw new BridgeError(409, 'busy', 'A reply is still being archived. Wait for it to finish.');
    if (res.destroyed) return;
    let record;
    try { record = new Record(dir, source); }
    catch { throw new BridgeError(507, 'archive_unavailable', 'Cannot create a local reply file. No message was sent.'); }
    active = record.info.id;
    res.setHeader('X-Archive-Id', active);
    if (request.ignored.length) res.setHeader('X-Ignored-Parameters', request.ignored.join(', '));
    const output = sink(res, record.info, request.stream);
    const reply = new Reply(text => {
      try { record.append(text); }
      catch { throw new BridgeError(507, 'archive_write_failed', 'Saving the reply failed. Check free space and permissions.'); }
      output.send(text);
    });
    let err = null;
    try {
      await run(request.prompt, chunk => {
        try { reply.push(chunk); }
        catch (e) {
          if (e instanceof BridgeError) throw e;
          throw new BridgeError(502, 'invalid_stream', 'Cannot decode the web stream.');
        }
      });
      reply.end();
    } catch (error) { err = failure(error); }
    let status = reply.outcome;
    if (err && !reply.filtered && !reply.replaced) status = reply.text ? 'interrupted' : 'error';
    if (!err && !reply.text && status !== 'filtered') {
      err = new BridgeError(502,'no_answer','No answer text was received. The request may have failed or the web format may have changed.');
      status = 'error';
    }
    if (!err && status === 'interrupted') err = new BridgeError(502,'incomplete_stream','Only a partial reply was received.');
    try { record.close(status, reasons[status], err?.code); }
    catch {
      status = 'error';
      err = new BridgeError(507, 'archive_finalize_failed', 'Could not finish the local record. Check the reply file.');
    } finally { active = null; }
    output.finish(reply.text, status, reasons[status], err);
  }

  const server = http.createServer(async (req, res) => {
    res.on('error', () => {});
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    try {
      const port = req.socket.localPort;
      const hosts = ['127.0.0.1:' + port, 'localhost:' + port];
      if (!hosts.includes(req.headers.host) ||
          (req.headers.origin && !hosts.some(h => req.headers.origin === 'http://' + h))) {
        throw new BridgeError(403,'origin','Only same-origin or local API clients are allowed.');
      }
      const url = new URL(req.url, 'http://127.0.0.1');
      const route = url.pathname;
      if (req.method === 'GET' && route === '/health') return json(res, 200, { ok: true, mode: source });
      if (route.startsWith('/v1/pair/') && req.headers.origin) throw bad('Use the Android app and desktop pairing command.');
      if (req.method === 'POST' && route === '/v1/pair/redeem') {
        const {code} = await payload(req) || {};
        const current = pairing;
        if (!current || Date.now() >= current.expires || current.attempts <= 0) throw bad('Generate a new pairing code on the PC.');
        --current.attempts;
        if (typeof code !== 'string' || !/^[0-9]{8}$/.test(code) ||
            !timingSafeEqual(Buffer.from(code), Buffer.from(current.code))) throw bad('Check your pairing code.');
        pairing = null;
        return json(res, 200, {key});
      }
      if (!authorized(req, key)) {
        res.setHeader('WWW-Authenticate','Bearer');
        throw new BridgeError(401, 'unauthorized', 'Supply the local bridge key as a Bearer token.');
      }
      if (req.method === 'POST' && route === '/v1/pair/start') {
        pairing = { code: String(randomInt(10000000,100000000)), attempts: 5, expires: Date.now()+120000 };
        return json(res, 200, {code:pairing.code,expires_in:120});
      }
      if (req.method === 'GET' && route === '/v1/models') return json(res, 200,
        { object: 'list', data: [{ id: MODEL, object: 'model', created: 0, owned_by: 'local' }] });
      if (req.method === 'POST' && route === '/v1/chat/completions') return await complete(req, res);
      if (req.method === 'GET' && route === '/v1/archive') {
        const limit = Number(url.searchParams.get('limit') || '20');
        if (!Number.isInteger(limit) || limit < 1 || limit > 100) throw bad('limit must be 1 to 100.');
        return json(res, 200, { object: 'list', data: listRecords(dir, active, limit) });
      }
      if (req.method === 'GET' && route.startsWith('/v1/archive/')) {
        const item = readRecord(dir, route.slice('/v1/archive/'.length), active);
        if (item) return json(res, 200, item);
      }
      throw new BridgeError(404, 'not_found', 'Unknown route or archive ID.');
    } catch (error) {
      const err = failure(error);
      if (res.headersSent) res.destroy();
      else json(res, err.status, errorBody(err));
    }
  });
  server.requestTimeout = 30000;
  server.headersTimeout = 10000;
  return server;
}

module.exports = { makeServer, parse };
