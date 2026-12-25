'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const { observeReply, ORIGIN, PATHS } = require('../lib/capture');
const { Reply } = require('../lib/stream');
const { frames, demoText } = require('../lib/demo');

const endpoint = ORIGIN + '/api/v0/chat/completion';
function setup(fetch, post, origin = ORIGIN) {
  const window = { fetch, __replyBridgeData: post };
  window.top = window;
  const realm = vm.createContext({ window, TextDecoder, URL, location:{ origin, href: origin + '/' } });
  vm.runInContext('(' + observeReply.toString() + ')', realm)({ origin: ORIGIN, paths: PATHS });
  return window;
}

test('real Response.clone, one-byte UTF-8 chunks, simulated UI replacement and independent copy', {timeout:5000}, async () => {
  const wire = frames.map(f => 'data: ' + JSON.stringify(f) + '\n\n').join('');
  const body = new ReadableStream({ start(controller) {
    for (const byte of Buffer.from(wire)) controller.enqueue(Uint8Array.of(byte));
    controller.close();
  }});
  const response = new Response(body, {headers:{'content-type':'text/event-stream'}});
  const pending = Promise.resolve(response);
  const ended = Promise.withResolvers();
  const reply = new Reply(() => {});
  const w = setup(() => pending, async (kind, data) => {
    if (kind === 'chunk') reply.push(data);
    if (kind === 'end') { reply.end(); ended.resolve(); }
    if (kind === 'broken') ended.reject(new Error('Copy broken'));
    return true;
  });
  w.__replyBridgeArm();
  const seen = w.fetch(new Request(endpoint + '?test=yes', {method:'POST'}));
  assert.equal(seen, pending);
  const original = await (await seen).text();
  assert.equal(original, wire);
  assert.ok(original.includes('The website replaced this answer.'));
  await ended.promise;
  assert.equal(reply.text, demoText);
  assert.equal(reply.outcome,'filtered');
});

test('only the first armed completion on the correct origin is observed', {timeout:2000}, async () => {
  const seen = [];
  const ended = Promise.withResolvers();
  const w = setup(async (_url, init) => new Response(init?.body || '-'), async (kind, data) => {
    if (kind === 'chunk') seen.push(data);
    if (kind === 'end') ended.resolve();
    return true;
  });
  const post = (url,body) => w.fetch(url,{method:'POST',body});
  await post(endpoint,'before');
  w.__replyBridgeArm();
  await post('https://example.test/api/v0/chat/completion','external');
  await post('/api/v0/chat/history','history');
  await w.fetch(endpoint);
  await post('/api/v0/chat/completion','included');
  await post(endpoint,'other request');
  await ended.promise;
  assert.deepEqual(seen,['included']);
  const elsewhere = setup(() => {}, () => {}, 'https://example.test');
  assert.equal(elsewhere.__replyBridgeArm, undefined);
});

test('upstream rate limit is reported separately from content', {timeout:2000}, async () => {
  const ended = Promise.withResolvers();
  const w = setup(async () => new Response('private error', {status:429}), async (...args) => ended.resolve(args));
  w.__replyBridgeArm();
  const original = await w.fetch(endpoint, {method:'POST'});
  assert.deepEqual(await ended.promise,['http',429]);
  assert.equal(await original.text(),'private error');
});
