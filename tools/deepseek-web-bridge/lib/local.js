'use strict';

const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { randomBytes } = require('node:crypto');

const ID = /^chatcmpl-\d{8}T\d{9}Z-[a-f0-9]{16}$/;

function config(env = process.env) {
  const root = path.resolve(env.DS_BRIDGE_DIR ||
    (process.platform === 'win32' && env.LOCALAPPDATA
      ? path.join(env.LOCALAPPDATA, 'DeepSeekBridge')
      : path.join(os.homedir(), '.deepseek-bridge')));
  const port = Number(env.DS_BRIDGE_PORT || 8787);
  const timeout = Number(env.DS_TIMEOUT_SECONDS || 600);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Bad DS_BRIDGE_PORT');
  if (!Number.isInteger(timeout) || timeout < 10 || timeout > 86400) throw new Error('Bad DS_TIMEOUT_SECONDS');
  return { root, port, timeout, browser: env.DS_BROWSER || '', input: env.DS_INPUT_SELECTOR || '',
    keyFile: path.join(root, 'api-key.txt'), archive: path.join(root, 'archive'),
    profile: path.join(root, 'browser'), url: 'http://127.0.0.1:' + port };
}

function localKey(settings, create = false) {
  let token = process.env.DS_BRIDGE_KEY;
  if (!token) {
    if (create) {
      fs.mkdirSync(settings.root, { recursive: true, mode: 0o700 });
      try {
        fs.writeFileSync(settings.keyFile, 'ds-local-' + randomBytes(24).toString('hex') + '\n',
          { flag: 'wx', mode: 0o600 });
      } catch (e) { if (e.code !== 'EEXIST') throw e; }
    }
    token = fs.readFileSync(settings.keyFile, 'utf8').trim();
  }
  if (!/^[!-~]{16,256}$/.test(token)) throw new Error('The local key needs 16 to 256 printable ASCII characters without spaces.');
  return token;
}

function metadata(dir, value) {
  const dest = path.join(dir, value.id + '.json');
  const tmp = dest + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(value, null, 2) + '\n', { mode: 0o600, flush: true, flag: 'wx' });
  fs.renameSync(tmp, dest);
}

class Record {
  constructor(dir, source) {
    this.dir = dir;
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    const now = new Date();
    const id = 'chatcmpl-' + now.toISOString().replace(/[-:.]/g, '') + '-' + randomBytes(8).toString('hex');
    this.info = { id, created: Math.floor(now.getTime() / 1000), source, status: 'recording' };
    this.file = path.join(dir, id + '.txt');
    this.fd = fs.openSync(this.file, 'ax', 0o600);
    try { metadata(this.dir, this.info); }
    catch (e) { fs.closeSync(this.fd); throw e; }
  }

  append(text) {
    // Commit before notifying a client. The text file is never rewritten.
    fs.writeFileSync(this.fd, text, 'utf8');
    fs.fdatasyncSync(this.fd);
  }

  close(status, reason, code) {
    if (this.fd === null) return;
    fs.closeSync(this.fd);
    this.fd = null;
    Object.assign(this.info, { status, finish_reason: reason, ended: new Date().toISOString() });
    if (code) this.info.error = code;
    metadata(this.dir, this.info);
  }
}

function readRecord(dir, id, active, includeText = true) {
  if (!ID.test(id)) return null;
  try {
    const info = JSON.parse(fs.readFileSync(path.join(dir, id + '.json'), 'utf8'));
    if (info.status === 'recording' && id !== active) info.status = 'interrupted';
    const file = path.join(dir, id + '.txt');
    info.bytes = fs.statSync(file).size;
    if (includeText) info.content = fs.readFileSync(file, 'utf8');
    return info;
  } catch (err) {
    if (err.code === 'ENOENT') return null;
    throw err;
  }
}

function listRecords(dir, active, limit = 20) {
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir).filter(n => n.endsWith('.json') && ID.test(n.slice(0,-5)))
    .sort().reverse().slice(0,limit).map(n => readRecord(dir, n.slice(0,-5), active, false)).filter(Boolean);
}

module.exports = { config, localKey, Record, readRecord, listRecords };
