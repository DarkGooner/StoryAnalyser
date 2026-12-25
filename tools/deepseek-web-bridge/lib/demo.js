'use strict';

// Synthetic web events. No credentials, live chat content or network.
const { setTimeout: wait } = require('node:timers/promises');

const demoText = 'The original reply is still here.\n\n    Indentation and emoji survive. 🐋';
const frames = [
  { v: { response: { status: 'WIP', fragments: [{ type: 'THINK', content: 'Not an answer.' }] } } },
  { p: 'response/fragments', o: 'APPEND', v: [{ type: 'RESPONSE', content: 'The original' }] },
  { p: 'response/fragments/-1/content', o: 'APPEND', v: ' reply is' },
  { v: ' still here.' },
  { v: '\n\n    ' },
  { v: 'Indentation and emoji survive. 🐋' },
  { p: 'response', o: 'BATCH', v: [{ p: 'quasi_status', v: 'FINISHED' }] },
  { v: [{ p: 'status', v: 'CONTENT_FILTER' },
    { p: 'fragments', v: [{ type: 'TEMPLATE_RESPONSE', content: 'The website replaced this answer.' }] }] }
];
async function demo(_prompt, emit) {
  for (const frame of frames) {
    emit('data: ' + JSON.stringify(frame) + '\r\n\r\n');
    await wait(80);
  }
  emit('event: finish\ndata: {}\n\nevent: close\ndata: {}\n\n');
}

module.exports = { demo, demoText, frames };
