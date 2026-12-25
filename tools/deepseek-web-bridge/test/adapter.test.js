'use strict';

// Test the adapter as a state machine. These stubs do not launch a browser,
// access a real profile or contact the website.
const { EventEmitter } = require('node:events');
const assert = require('node:assert/strict');
const test = require('node:test');
const { runInBrowser } = require('../lib/browser');
const { ORIGIN } = require('../lib/capture');

function fixture({ url = ORIGIN + '/', draft = '', visible = false, fallback = false, rateLimit = false } = {}) {
  const page = new EventEmitter();
  const frame = { url: () => url };
  const activity = [];
  const el = {value:draft};
  let callback;
  const send = async () => {
    activity.push('send');
    if (fallback) {
      page.emit('response', {
        request: () => ({method: ()=>'POST', frame: () => frame}),
        ok: () => true, url: () => ORIGIN + '/api/v0/chat/completion',
        finished: async () => null, text: async () => 'fallback data'
      });
      return;
    }
    if (rateLimit) return callback({frame},'http',429);
    await callback({frame},'start',200);
    await callback({frame:{url:()=>ORIGIN}},'chunk','wrong frame');
    await callback({frame},'chunk','reply');
    await callback({frame},'end','');
    await callback({frame},'chunk','late data');
  };
  const input = {waitFor:async () => {},evaluate:async (fn,arg) => fn(el,arg),
    fill:async v=>{activity.push('fill');el.value=v;},press:async key=>{activity.push(key);await send();}};
  const button = {isVisible:async()=>visible,isEnabled:async()=>true,click:async()=>{activity.push('click');await send();}};
  Object.assign(page,{
    exposeBinding:async (_,fn)=>{callback=fn;},addInitScript:async()=>{},mainFrame:()=>frame,
    goto:async()=>{},url:frame.url,locator:()=>({first:()=>input}),getByRole:()=>({first:()=>button}),
    evaluate:async()=>{activity.push('arm');},close:async()=>{activity.push('close');}
  });
  const chunks = [];
  const run = () => runInBrowser({newPage:async()=>page},{timeout:2},'line 1\nline 2',s=>chunks.push(s));
  return {run,chunks,activity};
}

test('adapter submits once and isolates the intended tab', async () => {
  for (const visible of [true,false]) {
    const {run,chunks,activity} = fixture({visible});
    await run();
    assert.deepEqual(chunks,['reply']);
    assert.deepEqual(activity,['fill','arm',visible ? 'click':'Enter','send','close']);
  }
});

test('adapter avoids existing drafts, old conversations and sign-in redirects', async () => {
  for (const [opts,code] of [
    [{draft:'unfinished'},'draft_present'],[{url:ORIGIN+'/a/chat/s/abc'},'existing_chat'],
    [{url:ORIGIN+'/sign_in'},'login_or_input_required'],[{url:'https://example.test/'},'login_or_input_required']
  ]) {
    const {run,activity} = fixture(opts);
    await assert.rejects(run(),{code});
    assert.deepEqual(activity,['close']);
  }
});

test('HTTP errors do not trigger another submission', async () => {
  const {run,activity} = fixture({rateLimit:true});
  await assert.rejects(run(),{code:'rate_limit',status:429});
  assert.deepEqual(activity,['fill','arm','Enter','send','close']);
});

test('when a fetch hook is absent, a retained response can supply the stream at EOF', async () => {
  const {run,chunks} = fixture({fallback:true});
  await run();
  assert.deepEqual(chunks,['fallback data']);
});
