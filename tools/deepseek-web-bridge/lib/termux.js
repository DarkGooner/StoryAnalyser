'use strict';
// Opt-in desktop listener. Only the local bridge may be reached, never a shell or an arbitrary port.
const fs = require('node:fs');
const path = require('node:path');
const net = require('node:net');
const os = require('node:os');
const { createHash } = require('node:crypto');
const { createInterface } = require('node:readline/promises');
const { Server, utils } = require('ssh2');

const fingerprint = data => 'SHA256:' + createHash('sha256').update(data).digest('base64').replace(/=+$/, '');
const isLan = ip => net.isIPv4(ip) && /^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)/.test(ip);

async function ask(question) {
  const rl = createInterface({input:process.stdin,output:process.stdout});
  try { return (await rl.question(question)).trim(); }
  finally { rl.close(); }
}

async function chooseNetwork() {
  const addresses = [...new Set(Object.values(os.networkInterfaces()).flat().filter(x=>x&&!x.internal&&isLan(x.address)).map(x=>x.address))];
  if (!addresses.length) throw Error('No private IPv4 network found. Join a trusted Wi-Fi network or use USB.');
  if (addresses.length===1) return addresses[0];
  addresses.forEach((a,i)=>console.log((i+1)+'. '+a));
  const address=addresses[Number(await ask('Select the PC address on your trusted network: '))-1];
  if (!address) throw Error('No network selected.');
  return address;
}

function makeTunnel(settings, confirm) {
  const hostFile = path.join(settings.root,'termux-host');
  const phoneFile = path.join(settings.root,'termux-phone.pub');
  fs.mkdirSync(settings.root,{recursive:true,mode:0o700});
  if(!fs.existsSync(hostFile)) fs.writeFileSync(hostFile,utils.generateKeyPairSync('ed25519').private,{flag:'wx',mode:0o600});
  const host = utils.parseKey(fs.readFileSync(hostFile));
  if (host instanceof Error) throw host;
  let enrolling=false;
  const clients=new Set();
  const server = new Server({hostKeys:[fs.readFileSync(hostFile)],ident:'StoryAnalyser',algorithms:{serverHostKey:['ssh-ed25519']}}, client=>{
    clients.add(client);
    const expiry=setTimeout(()=>client.end(),90000);
    let closed=false, fresh=false;
    client.on('error',()=>client.end());
    client.on('close',()=>{ closed=true; clearTimeout(expiry);clients.delete(client); });
    client.on('authentication', async ctx=>{
      try {
        if(ctx.method!=='publickey' || ctx.username!=='story' || ctx.key.algo!=='ssh-ed25519') return ctx.reject(['publickey']);
        const encoded='ssh-ed25519 '+ctx.key.data.toString('base64');
        const allowed=()=>fs.existsSync(phoneFile)&&fs.readFileSync(phoneFile,'utf8').trim()===encoded;
        if(fs.existsSync(phoneFile)&&!allowed()) return ctx.reject();
        if(!ctx.signature) return ctx.accept(); // OpenSSH probes before sending its signed request.
        const pub=utils.parseKey(encoded);
        if(pub instanceof Error || pub.verify(ctx.blob,ctx.signature,ctx.hashAlgo)!==true) return ctx.reject();
        if(!fs.existsSync(phoneFile)){
          if(enrolling) return ctx.reject();
          enrolling=true;
          try {
            const ok=await confirm(fingerprint(ctx.key.data));
            if(closed || !ok) return ctx.reject();
            fs.writeFileSync(phoneFile,encoded+'\n',{flag:'wx',mode:0o600});
            fresh=true;
          } finally { enrolling=false; }
        }
        if(!allowed()) return ctx.reject();
        ctx.accept();
      } catch { if(!closed) client.end(); }
    });
    client.on('ready',()=>{
      clearTimeout(expiry);
      client.on('session',(_ok,reject)=>reject());
      client.on('request',(_ok,reject)=>reject?.());
      client.on('tcpip',(accept,reject,info)=>{
        if(info.destIP!=='127.0.0.1' || Number(info.destPort)!==8787) return reject();
        const channel=accept();
        const local=net.createConnection({host:'127.0.0.1',port:settings.port});
        channel.on('close',()=>local.destroy()).on('error',()=>local.destroy());
        local.on('error',()=>channel.destroy()).on('close',()=>channel.end());
        channel.pipe(local).pipe(channel);
      });
      server.emit('phone',fresh);
    });
  });
  server.fingerprint=fingerprint(host.getPublicSSH());
  server.shutdown=()=>{ for(const c of clients)c.end();server.close(); };
  return server;
}

async function start(settings,key) {
  const address=await chooseNetwork();
  const server=makeTunnel(settings,async fp=>{
    console.log('\nCompare this phone fingerprint with the one displayed by Termux:\n'+fp);
    return (await ask('If they match, type YES to authorize this phone: '))==='YES';
  });
  server.on('phone',async fresh=>{
    console.log('Termux connected. Keep the bridge running.');
    if(!fresh) return;
    try {
      const response=await fetch(settings.url+'/v1/pair/start',{method:'POST',headers:{authorization:'Bearer '+key,'content-type':'application/json'},body:'{}',redirect:'error'});
      if(!response.ok)throw Error();
      console.log('Story Analyser pairing code (2 min): '+(await response.json()).code);
    } catch { console.log('Run pair.cmd for a new code.'); }
  });
  server.on('error',e=>console.error('Termux link failed:',e.message));
  server.listen(8788,address,()=>{
    console.log('\nPC address for Termux: '+address+'\nPC fingerprint: '+server.fingerprint);
    console.log('Use only on a trusted private network. Run pair.cmd to issue a new app code.');
  });
  return server;
}
module.exports={makeTunnel,start};
