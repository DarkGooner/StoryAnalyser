'use strict';

const { config, localKey } = require('./lib/local');
const { makeServer } = require('./lib/api');
const { demo } = require('./lib/demo');
const { openBrowser, runInBrowser } = require('./lib/browser');

async function main() {
  if (Number(process.versions.node.split('.')[0]) < 22) throw new Error('Install Node.js 22 or newer.');
  const settings = config();
  const key = localKey(settings, true);
  const offline = process.argv.includes('--demo');
  const source = offline ? 'demo' : 'deepseek-web';
  const context = offline ? null : await openBrowser(settings);
  const server = makeServer({
    dir: settings.archive, key, source,
    run: offline ? demo : (prompt, emit) => runInBrowser(context, settings, prompt, emit)
  });

  let closing = false, tunnel;
  async function stop() {
    if (closing) return;
    closing = true;
    tunnel?.shutdown();
    server.close();
    await context?.close().catch(() => {});
    server.closeIdleConnections();
  }
  context?.on('close', stop);
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
  server.on('error', err => {
    console.error(err.code === 'EADDRINUSE' ? 'Port in use. Close the other bridge or set DS_BRIDGE_PORT.' : err.message);
    process.exitCode = 1;
    stop();
  });
  server.listen(settings.port, '127.0.0.1', () => {
    console.log('\nDeepSeek Web Bridge  |  ' + (offline ? 'OFFLINE DEMO' : 'local'));
    console.log(offline ? 'All requests return a synthetic filtered reply.' :
      'Sign in at chat.deepseek.com in the opened browser. Leave that window open.');
    if(process.env.STORY_TERMUX==='1') require('./lib/termux').start(settings,key)
      .then(link=>{ if(closing)link.shutdown();else tunnel=link; })
      .catch(e=>console.error('Wi-Fi setup:',e.message));
    console.log('Base URL    ' + settings.url + '/v1');
    console.log('Model       deepseek-web');
    console.log('Local key   ' + (process.env.DS_BRIDGE_KEY ? 'DS_BRIDGE_KEY' : settings.keyFile));
    console.log('Replies     ' + settings.archive);
    console.log('\nRun "node client.js" in another terminal to try a message. Ctrl+C stops the bridge.');
  });
}

if (require.main === module) main().catch(err => {
  console.error(err.code === 'MODULE_NOT_FOUND' ? 'Install the browser adapter with npm install --ignore-scripts first.' : err.message);
  process.exitCode = 1;
});
