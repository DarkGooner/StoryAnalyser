'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { Reply } = require('../lib/stream');
const { frames, demoText } = require('../lib/demo');

const event = x => 'data: ' + JSON.stringify(x) + '\r\n\r\n';
const done = 'event: finish\ndata: {}\n\n';
const answer = str => ({ p: 'response/fragments', o: 'APPEND', v: [{ type: 'RESPONSE', content: str }] });
const append = v => ({ p: 'response/fragments/-1/content', o: 'APPEND', v });
const status = v => ({ p: 'response/status', o: 'SET', v });
function read(raw, width = 1) {
  const deltas = [];
  const reply = new Reply(s => deltas.push(s));
  for (let i = 0; i < raw.length; i += width) reply.push(raw.slice(i, i + width));
  reply.end();
  assert.equal(reply.text, deltas.join(''));
  return { text: reply.text, status: reply.outcome };
}
const decode = (...parts) => read(parts.map(event).join(''));

test('a late filter cannot retract text at any network chunk boundary', () => {
  const raw = '\uFEFF: ping\n\n' + frames.map(event).join('') + done;
  for (const n of [1, 2, 3, 7, 17, 101, raw.length]) {
    assert.deepEqual(read(raw, n), { text: demoText, status: 'filtered' });
  }
});

test('metadata, session updates, tool results and reasoning stay out of the archive', () => {
  const events = [
    { v: { response: { fragments: [{ type: 'THINK', content: 'reason' }] } } },
    append('secret'), { v: 'reasoning' },
    { p: 'response/fragments', o: 'APPEND', v: [{ type: 'TOOL_SEARCH', content: 'tool' }] },
    { p: 'response/fragments/-1/results', o: 'APPEND', v: 'never' }, { v: 'meta' },
    answer('Here'), append(' '), { v: 'is' }, { v: '  ' }, { v: 'code\n    x = 1' },
    { p: 'response/fragments/-1/status', v: 'FINISHED' }, { v: 'metadata' },
    { p: 'response/accumulated_token_usage', v: 12 },
    { p: 'response/fragments', o: 'APPEND', v: [{ type: 'TIP', content: 'warn' }] },
    answer('!'), status('FINISHED')
  ];
  const raw = 'event: ready\ndata: {"v":"id"}\n\n' + events.map(event).join('') +
    'event: title\ndata: {"v":"title"}\n\nevent: update_session\ndata: {"v":"info"}\n\n';
  assert.deepEqual(read(raw), {text: 'Here is  code\n    x = 1!', status: 'complete'});
});

test('a replacement by an even longer string does not corrupt the answer', () => {
  assert.deepEqual(decode(answer('original'), {p:'response/fragments/-1/content',o:'SET',v:'different and longer'},
    append(' suffix'), status('FINISHED')), {text:'original',status:'replaced'});
  assert.deepEqual(decode(answer('first'), {p:'response/fragments',o:'SET',v:[]}, answer('second'),
    status('FINISHED')), {text:'first',status:'replaced'});
});

test('SET snapshots and nested relative paths do not duplicate text', () => {
  const full = s => ({v:{response:{fragments:[{type:'RESPONSE',content:s}]}}});
  assert.deepEqual(decode(full('A'), full('A'), full('AB'),
    {p:'response',o:'BATCH',v:[{p:'fragments/-1',o:'BATCH',v:[{p:'content',o:'APPEND',v:'C'}]}]},
    {p:'response/fragments/0/content',o:'SET',v:'ABCD'},status('FINISHED')), {text:'ABCD',status:'complete'});
});

test('template-only filtering never invents an answer', () => {
  assert.deepEqual(decode({ v: {response: {status:'CONTENT_FILTER', fragments:[
    {type:'TEMPLATE_RESPONSE',content:'refusal'}
  ]}}}), {text:'',status:'filtered'});
});

test('legacy responses and OpenAI content_filter chunks', () => {
  assert.deepEqual(decode({p:'response/content',o:'APPEND',v:'你好'}, {v:{text:' 🌏'}}, status('FINISHED')),
    {text:'你好 🌏',status:'complete'});
  assert.deepEqual(decode({choices:[{delta:{reasoning_content:'private'}}]},
    {choices:[{delta:{content:'original'}}]}, {choices:[{delta:{},finish_reason:'content_filter'}]}),
    {text:'original',status:'filtered'});
});

test('multi-line SSE frames, stray comments, CR-only delimiters and final unterminated event', () => {
  assert.deepEqual(read(': ping\r\rdata: {"v":\rdata: "line"}\r\rdata: [DONE]'),{text:'line',status:'complete'});
});

test('quasi-status alone is insufficient and explicit errors survive finish events', () => {
  assert.equal(decode(answer('test'),{p:'response/quasi_status',v:'FINISHED'}).status,'interrupted');
  assert.equal(read(event(answer('x')) + event(status('INCOMPLETE')) + done).status,'interrupted');
  assert.equal(read(event(answer('x')) + 'event: error\ndata: {}\n\n' + done).status,'interrupted');
  assert.equal(decode(answer('x'),status('CONTEXT_LENGTH_EXCEEDED')).status,'truncated');
  assert.deepEqual(read(event(answer('kept')) + 'data: {\n\n' + done),{text:'kept',status:'interrupted'});
});

test('status words inside ordinary answer text are untreated', () => {
  assert.deepEqual(decode(answer('CONTENT_FILTER'),append(' FINISHED'),status('FINISHED')),
    {text:'CONTENT_FILTER FINISHED',status:'complete'});
});

test('two escaped surrogate halves make one UTF-8 write', () => {
  const output = [];
  const reply = new Reply(text => output.push(Buffer.from(text,'utf8')));
  reply.push(event({v:'\ud83d'}));
  reply.push(event({v:'\udc0b'}));
  reply.push(done);
  reply.end();
  assert.equal(output.length,1);
  assert.equal(output[0].toString(),'🐋');
  assert.equal(reply.outcome,'complete');
});

test('a single list containing both answer and template retains only the earlier answer', () => {
  assert.deepEqual(decode({p:'response/fragments',o:'APPEND',v:[
    {type:'RESPONSE',content:'keep this'}, {type:'TEMPLATE_RESPONSE',content:'redrawn'}, {type:'RESPONSE',content:'ignored'}
  ]}),{text:'keep this',status:'filtered'});
});
