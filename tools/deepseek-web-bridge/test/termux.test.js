'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const {once}=require('node:events');
const fs=require('node:fs'), path=require('node:path'), os=require('node:os'), net=require('node:net');
const {utils,Client}=require('ssh2');
const {makeTunnel}=require('../lib/termux');

test('one approved phone, no shell, no other ports, reconnect without approval', {timeout:12000},async t=>{
  const root=fs.mkdtempSync(path.join(os.tmpdir(),'bridge-wifi-'));
  const target=net.createServer(s=>s.end('test bridge'));
  target.listen(0,'127.0.0.1');await once(target,'listening');
  let prompts=0;
  const tunnel=makeTunnel({root,port:target.address().port},async fp=>{prompts++;return fp.startsWith('SHA256:');});
  tunnel.listen(0,'127.0.0.1');await once(tunnel,'listening');
  const clients=[];
  t.after(()=>{clients.forEach(c=>c.end());tunnel.shutdown();target.close();fs.rmSync(root,{recursive:true,force:true});});
  async function connect(privateKey) {
    const c=new Client();clients.push(c);
    c.on('error',()=>{});
    c.connect({host:'127.0.0.1',port:tunnel.address().port,username:'story',privateKey,readyTimeout:3500});
    await once(c,'ready');return c;
  }
  const authorized=utils.generateKeyPairSync('ed25519').private;
  const client=await connect(authorized);
  const forward=(client,port)=>new Promise((resolve,reject)=>client.forwardOut('127.0.0.1',1234,'127.0.0.1',port,(err,s)=>err?reject(err):resolve(s)));
  const stream=await forward(client,8787);
  let data='';for await(const chunk of stream)data+=chunk;
  assert.equal(data,'test bridge');
  await assert.rejects(forward(client,22));
  await assert.rejects(new Promise((res,rej)=>client.shell((err,s)=>err?rej(err):res(s))));
  await assert.rejects(connect(utils.generateKeyPairSync('ed25519').private));
  await connect(authorized);
  assert.equal(prompts,1);
});
