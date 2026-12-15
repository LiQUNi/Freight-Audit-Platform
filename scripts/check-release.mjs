import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import assert from 'node:assert/strict';
const config=Object.fromEntries(readFileSync('.env','utf8').split(/\r?\n/).filter(l=>l.includes('=')).map(l=>[l.slice(0,l.indexOf('=')),l.slice(l.indexOf('=')+1)]));
const browser=await chromium.launch(),base='http://127.0.0.1:8087';
const evidence={};
try{
 for(const name of ['admin','reviewer','viewer']){
  const p=await browser.newPage();
  await p.goto(base+'/login');
  await p.locator('[name=username]').fill(name);
  await p.locator('[name=password]').fill(config[name.toUpperCase()+'_PASSWORD']);
  await p.getByRole('button',{name:'登录'}).click();
  await p.locator('nav a.active').waitFor({timeout:10000});
  const w=await (await p.request.get(base+'/api/workspace')).json();
  assert.equal(w.datasets.length>=5,true);
  assert.equal(w.write,name!=='viewer');
  const admin=await p.goto(base+'/admin');
  assert.equal(admin.status(),name==='admin'?200:403);
  if(name==='admin')await p.getByText('平台用户').waitFor({timeout:10000});
  evidence[name]={datasets:w.datasets.length,cases:w.cases.length,write:w.write,admin:admin.status()};
  await p.close();
 }
 writeFileSync('reports/v2/release.json',JSON.stringify(evidence,null,2));
}finally{await browser.close()}
