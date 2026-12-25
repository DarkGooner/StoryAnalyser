'use strict';
const {spawn} = require('node:child_process');
const path = require('node:path');
const fs = require('node:fs');
const {config}=require('./lib/local');

function browser(settings) {
  if(settings.browser && path.isAbsolute(settings.browser)) return settings.browser;
  const options = settings.browser ? [settings.browser] : ['msedge','chrome'];
  for(const name of options) {
    if(!['chrome','msedge'].includes(name)) continue;
    for(const root of [process.env['ProgramFiles(x86)'],process.env.ProgramFiles,process.env.LOCALAPPDATA]) {
      if(!root || !path.isAbsolute(root)) continue;
      const exe = path.join(root,name==='msedge'?'Microsoft/Edge/Application/msedge.exe':'Google/Chrome/Application/chrome.exe');
      if(fs.existsSync(exe)) return exe;
    }
  }
  throw Error('Install Edge or Chrome, or set DS_BROWSER to its executable path.');
}
module.exports = {browser};

if(require.main===module) {
  const settings=config();
  const child=spawn(browser(settings),['--user-data-dir='+settings.profile,'--no-first-run','--new-window','https://chat.deepseek.com/'],
    {detached:true,stdio:'ignore',shell:false});
  child.on('error',e=>{console.error(e.message);process.exitCode=1;});
  child.unref();
  console.log('Sign in with Google in the dedicated browser window. Once you see a new chat, close it and run start.cmd.');
}
