'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { once } = require('node:events');
const { setTimeout: wait } = require('node:timers/promises');
const { makeServer, parse } = require('../lib/api');
const { BridgeError } = require('../lib/errors');
const { frames, demoText } = require('../lib/demo');
const { Record, config, readRecord } = require('../lib/local');
const { EventStream } = require('../lib/stream');

const body = {model:'deepseek-web',messages:[{role:'user',content:'SAMPLE PRIVATE PROMPT'}]};
const wire = obj => 'data: ' + JSON.stringify(obj) + '\n\n';
const data = frames.map(wire).join('');
const key = 'sample-test-key-123456789';
const headers = {authorization:'Bearer ' + key,'content-type':'application/json'};
const auth = { headers };

async function fixture(t, run) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(),'ds-bridge-test-'));
  const dir = config({DS_BRIDGE_DIR:root}).archive;
  const server = makeServer({dir, key, source:'test', run});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(async () => {
    server.closeAllConnections();
    await new Promise(r => server.close(r));
    fs.rmSync(root,{recursive:true,force:true});
  });
  const base = 'http://127.0.0.1:' + server.address().port;
  const get = (route,opts=auth) => fetch(base + route,opts);
  const send = (obj=body, h=headers) => get('/v1/chat/completions',{method:'POST',headers:h,body:JSON.stringify(obj)});
  return {dir, base, get, send};
}

test('buffered HTTP completion, storage and archive endpoints preserve filtered answer', async t => {
  const {dir,get,send} = await fixture(t, async (prompt,emit) => {
    assert.equal(prompt,body.messages[0].content);
    emit(data);
  });
  const res = await send({...body, temperature:0.5});
  assert.equal(res.status,200);
  assert.equal(res.headers.get('x-ignored-parameters'),'temperature');
  const result = await res.json();
  const id = res.headers.get('x-archive-id');
  assert.equal(result.id,id);
  assert.equal(result.choices[0].message.content,demoText);
  assert.equal(result.choices[0].finish_reason,'content_filter');
  assert.equal(result.archive.status,'filtered');
  assert.equal(fs.readFileSync(path.join(dir,id+'.txt'),'utf8'),demoText);
  const record = await (await get('/v1/archive/'+id)).json();
  assert.equal(record.status,'filtered');
  assert.equal(record.content,demoText);
  const list = await (await get('/v1/archive?limit=1')).json();
  assert.equal(list.data[0].id,id);
  assert.equal(list.data[0].content,undefined);
  for (const file of fs.readdirSync(dir)) {
    const stored = fs.readFileSync(path.join(dir,file),'utf8');
    for (const hidden of [key,'SAMPLE PRIVATE PROMPT','Not an answer.','website replaced']) {
      assert.ok(!stored.includes(hidden));
    }
  }
});

test('HTTP SSE deltas preserve the exact answer and finish with filter metadata + DONE', async t => {
  const {send} = await fixture(t,async (_prompt,emit) => {
    for (const frame of frames) emit(wire(frame));
  });
  const res = await send({...body,stream:true});
  assert.match(res.headers.get('content-type'), /text\/event-stream/);
  const events = [];
  const stream = new EventStream((_name,data) => events.push(data === '[DONE]' ? data : JSON.parse(data)));
  stream.push(await res.text());
  stream.end();
  assert.equal(events.pop(),'[DONE]');
  assert.equal(events[0].choices[0].delta.role,'assistant');
  assert.equal(events.at(-1).choices[0].finish_reason,'content_filter');
  assert.equal(events.at(-1).archive.status,'filtered');
  assert.equal(events.map(x=>x.choices[0].delta.content || '').join(''),demoText);
});

test('write precedes delivery, concurrent sends are rejected, client disconnect does not stop capture', {timeout:5000}, async t => {
  const go = Promise.withResolvers();
  const {send,dir,get} = await fixture(t, async (_prompt,emit) => {
    emit(wire({v:'start'}));
    await go.promise;
    emit(wire({v:' and end'}));
    emit(wire({p:'response/status',v:'FINISHED'}));
  });
  const abort = new AbortController();
  try {
    const response = await get('/v1/chat/completions',{method:'POST',headers,
      body:JSON.stringify({...body,stream:true}),signal:abort.signal});
    const id = response.headers.get('x-archive-id');
    const reader = response.body.getReader();
    let raw = '';
    while (!raw.includes('"content":"start"')) {
      const {done,value} = await reader.read();
      if (done) assert.fail('Missing live delta');
      raw += Buffer.from(value).toString('utf8');
    }
    assert.equal(fs.readFileSync(path.join(dir,id+'.txt'),'utf8'),'start');
    const live = await (await get('/v1/archive/'+id)).json();
    assert.equal(live.status,'recording');
    assert.equal((await send()).status,409);
    abort.abort();
    await wait(25);
    go.resolve();
    let record;
    for (let i=0; i<25; i++) {
      record = await (await get('/v1/archive/'+id)).json();
      if (record.status === 'complete') break;
      await wait(10);
    }
    assert.equal(record.status,'complete');
    assert.equal(record.content,'start and end');
  } finally { go.resolve(); }
});

test('auth, origin, input and path checks happen before starting a browser request', async t => {
  let calls = 0;
  const {get,send,dir} = await fixture(t,async () => { calls++; });
  assert.equal((await get('/health',{})).status,200);
  assert.equal((await get('/v1/archive',{})).status,401);
  assert.equal((await send(body,{})).status,401);
  assert.equal((await send(body,{...headers,origin:'https://example.test'})).status,403);
  assert.equal((await get('/v1/archive/..%2Fapi-key.txt')).status,404);
  assert.equal((await get('/v1/archive?limit=2000')).status,400);
  assert.equal((await send({...body,stream:'true'})).status,400);
  assert.equal((await send({...body,tools:[{type:'function'}]})).status,400);
  assert.equal((await send({...body,messages:[]})).status,400);
  assert.equal((await send({...body,model:'unavailable'})).status,400);
  assert.equal((await send({...body,messages:[{role:'user',content:[{type:'image_url'}]}]})).status,400);
  assert.equal((await send(body,{...headers,'content-type':'text/plain'})).status,415);
  assert.equal((await (await get('/v1/models')).json()).data[0].id, 'deepseek-web');
  assert.equal(calls,0);
  assert.ok(!fs.existsSync(dir));
});

test('partial network failure leaves a readable answer, distinct from an empty failure', async t => {
  let call = 0;
  const {send,get} = await fixture(t,async (_,emit) => {
    if (++call === 1) emit(wire({v:'survived'}));
    throw new BridgeError(504,'timeout','timeout');
  });
  const res = await (await send()).json();
  assert.equal(res.choices[0].message.content,'survived');
  assert.equal(res.archive.status,'interrupted');
  assert.equal((await (await get('/v1/archive/'+res.id)).json()).content,'survived');
  const empty = await send();
  assert.equal(empty.status,504);
  assert.equal((await empty.json()).error.code,'timeout');
});

test('unwritable archive prevents submission and never claims a successful capture', async t => {
  let started = false;
  const {send,dir} = await fixture(t, async () => { started=true; });
  fs.writeFileSync(dir,'file in place of directory');
  const res = await send();
  assert.equal(res.status,507);
  assert.equal(started,false);
});

test('restarting after an abandoned write surfaces the prefix as interrupted', async t => {
  const {dir,get} = await fixture(t, async () => {});
  const record = new Record(dir,'test');
  record.append('kept');
  fs.closeSync(record.fd);
  assert.equal(readRecord(dir,record.info.id,null).status,'interrupted');
  assert.equal((await (await get('/v1/archive/'+record.info.id)).json()).content,'kept');
});

test('system and previous turns are rendered into one prompt and preserve newlines', () => {
  const {prompt} = parse({ messages:[{role:'system',content:'Instructions'},{role:'user',content:'One'},
    {role:'assistant',content:'Two'},{role:'user',content:[{type:'text',text:'a\n'},{type:'text',text:'b'}]}] });
  assert.ok(prompt.endsWith('[system]\nInstructions\n\n[user]\nOne\n\n[assistant]\nTwo\n\n[user]\na\nb'));
});

test('Android pairing accepts one redemption and invalidates after five misses',async t=>{
  const {get}=await fixture(t,async()=>{});
  const issue=async()=> (await get('/v1/pair/start',{method:'POST',headers,body:'{}'})).json();
  const redeem=code=>get('/v1/pair/redeem',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({code})});
  assert.equal((await get('/v1/pair/start',{method:'POST'})).status,401);
  const a=await issue();
  assert.match(a.code,/^[0-9]{8}$/);
  assert.equal(a.expires_in,120);
  assert.equal((await (await redeem(a.code)).json()).key,key);
  assert.equal((await redeem(a.code)).status,400);
  const b=await issue();
  for(let i=0;i<5;i++) assert.equal((await redeem('00000000')).status,400);
  assert.equal((await redeem(b.code)).status,400);
});
