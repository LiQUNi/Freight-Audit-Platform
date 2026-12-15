// Isolated local database only.
import {request} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import assert from 'node:assert/strict';
const base='http://127.0.0.1:8089';
const config=Object.fromEntries(readFileSync('.env','utf8').split(/\r?\n/).filter(l=>l.includes('=')).map(l=>[l.slice(0,l.indexOf('=')),l.slice(l.indexOf('=')+1)]));
const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function login() {
  const api=await request.newContext({baseURL:base,timeout:180000});
  const html=await (await api.get('/login')).text();
  const csrf=html.match(/name="_csrf"[^>]*value="([^"]+)"/)?.[1];assert(csrf);
  await api.post('/login',{form:{username:'admin',password:config.ADMIN_PASSWORD,_csrf:csrf}});
  const session=await (await api.get('/api/session')).json();
  return {api,headers:{[session.csrfHeader]:session.csrfToken}};
}
const {api,headers}=await login();

try {
 const statuses={};
 for (const [name,buffer] of [['empty.txt',Buffer.alloc(0)],['invalid.pdf',Buffer.from('%PDF-broken')],['long.txt',Buffer.alloc(6001,65)],['large.txt',Buffer.alloc(2100000,65)],['sample.txt',Buffer.from('Invoice 123 Total $23')]]){
  const r=await api.post('/extract',{headers,multipart:{file:{name,mimeType:'application/octet-stream',buffer}}});
  statuses[name]=r.status();
 }
 writeFileSync('reports/v2/uploads.json',JSON.stringify(statuses));
 const file={name:'parcel.json',mimeType:'application/json',buffer:readFileSync('fixtures/parcel/dataset.json')};
 const imported=await api.post('/datasets/import',{headers,multipart:{file}});
 assert(imported.ok());
 const datasetId=new URL(imported.url()).searchParams.get('dataset');assert(datasetId);
 const elapsed=[];
 for(let i=0;i<12;i++){
  const t=performance.now();
  const run=new URL((await api.post('/runs',{headers,form:{datasetId}})).url()).searchParams.get('run');
  assert(run);
  let job;
  for(let j=0;j<300;j++){
   job=(await (await api.get('/api/runs')).json()).find(x=>x.id===run);
   if(job?.status==='COMPLETED')break;
   await pause(25);
  }
  assert.equal(job.status,'COMPLETED');assert.equal(job.completed_count,252);
  if(i>=2)elapsed.push(+(performance.now()-t).toFixed(2));
 }
 elapsed.sort((a,b)=>a-b);
 writeFileSync('reports/v2/batches.json',JSON.stringify({scope:'HTTP submission through observed DB completion; 25ms polling',concurrency:1,rows:252,warmup:2,errors:0,elapsed,p50:elapsed[4],p95:elapsed[9]},null,2));
}finally{await api.dispose()}
