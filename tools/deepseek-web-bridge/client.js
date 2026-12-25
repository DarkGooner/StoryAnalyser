'use strict';

const { createInterface } = require('node:readline/promises');
const { config, localKey } = require('./lib/local');
const { EventStream } = require('./lib/stream');

const printable = s => String(s).replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f]/g, '');

async function main() {
  const settings = config();
  const token = localKey(settings);
  const [command, ...words] = process.argv.slice(2);
  if (command === 'key') return console.log(token);
  const headers = { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' };
  const request = async (route, options = {}) => {
    const res = await fetch(settings.url + '/v1/' + route, { ...options, headers, redirect: 'error' });
    if (!res.ok) {
      const data = await res.json();
      throw new Error(data.error?.message || 'HTTP ' + res.status);
    }
    return res;
  };
  if (command === 'pair') {
    const result = await (await request('pair/start', {method:'POST',body:'{}'})).json();
    console.log('One-time code, valid for two minutes:', result.code);
    return;
  }
  if (command === 'list' || command === 'last' || command === 'read') {
    let id = words[0];
    if (command !== 'read') {
      const { data } = await (await request('archive')).json();
      if (!data.length) return console.log('No saved replies.');
      if (command === 'list') return data.forEach(x => console.log(x.id, x.source, x.status, x.bytes + ' bytes'));
      id = data[0].id;
    }
    if (!id) throw new Error('Supply an archive ID after read.');
    const item = await (await request('archive/' + encodeURIComponent(id))).json();
    console.log(printable(item.content));
    console.error('[' + item.source + ' | ' + item.status + ' | ' + item.id + ']');
    return;
  }
  let prompt;
  if (command === 'ask' && words.length) prompt = words.join(' ');
  else if (!process.stdin.isTTY) {
    process.stdin.setEncoding('utf8');
    prompt = '';
    for await (const chunk of process.stdin) prompt += chunk;
  } else {
    const rl = createInterface({ input: process.stdin, output: process.stdout });
    try { prompt = await rl.question('Message > '); }
    finally { rl.close(); }
  }
  if (!prompt.trim()) throw new Error('A message is required.');
  const res = await request('chat/completions', {
    method: 'POST', body: JSON.stringify({ model: 'deepseek-web', stream: true, messages: [{ role: 'user', content: prompt }] })
  });
  const id = res.headers.get('x-archive-id');
  let status;
  const events = new EventStream((_kind, data) => {
    if (!data || data === '[DONE]') return;
    const frame = JSON.parse(data);
    if (frame.error) throw new Error(frame.error.message);
    if (frame.archive) status = frame.archive.status;
    const delta = frame.choices?.[0]?.delta?.content;
    if (delta) process.stdout.write(printable(delta));
  });
  for await (const chunk of res.body.pipeThrough(new TextDecoderStream())) events.push(chunk);
  events.end();
  process.stdout.write('\n');
  console.error('[' + (status || 'connection lost') + ' | ' + id + ']');
  if (!status || status === 'error' || status === 'interrupted') process.exitCode = 1;
}

main().catch(e => {
  console.error(e.code === 'ENOENT' || e.cause?.code === 'ECONNREFUSED' ? 'Start the bridge first.' : printable(e.message));
  process.exitCode = 1;
});
