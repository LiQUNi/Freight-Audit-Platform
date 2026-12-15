// Local acceptance experiment: deliberately terminates ONLY this project's app container.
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
const source=JSON.parse(readFileSync('fixtures/parcel/dataset.json','utf8'));
const byTracking=new Map();source.statements.flatMap(s=>s.lines).forEach(l=>byTracking.set(l.trackingId,[...(byTracking.get(l.trackingId)??[]),l]));
const shipments=[],lines=[];const size=1800;
for(let i=0;i<size;i++) {
  const template=source.shipments[i%source.shipments.length];const trackingId=`CRASH-${i}`;
  shipments.push({...template,trackingId});
  for(const line of byTracking.get(template.trackingId)??[]) lines.push({...line,trackingId,lineId:`CRASH-LINE-${lines.length}`});
}
const dataset={...source,name:`Synthetic crash acceptance ${Date.now()}`,shipments,statements:[{statementId:'CRASH-SYNTHETIC',lines}]};
const bytes=Buffer.from(JSON.stringify(dataset));assert(bytes.length<2*1024*1024,`Input too large: ${bytes.length}`);
const upload=await api.post('/datasets/import',{headers,multipart:{file:{name:'crash-synthetic.json',mimeType:'application/json',buffer:bytes}}});assert(upload.ok());
const data=(await (await api.get('/api/datasets')).json()).find(d=>d.name===dataset.name);assert(data);
const testedJarSha256=execFileSync('docker',['exec','freight-v2-preview','sha256sum','/app/app.jar'],{encoding:'utf8'}).split(' ')[0].trim();
const execution=api.post('/runs',{headers,form:{datasetId:data.id}}).catch(()=>null);
let run;
for(let i=0;i<120;i++) {
  const rows=await (await api.get('/api/runs')).json();run=rows.find(r=>r.dataset_id===data.id);
  if(run?.status==='RUNNING'&&run.completed_count>=100&&run.completed_count<size) break;
  if(run?.status==='COMPLETED') throw Error('Batch completed before interruption; no crash test was performed');
  await pause(15);
}
assert(run?.status==='RUNNING'&&run.completed_count>=100&&run.completed_count<size);
const interruptedAt=run.completed_count;
execFileSync('docker',['kill','freight-v2-preview'],{stdio:'pipe'});
await execution;await api.dispose();
const recoveryStart=Date.now();
execFileSync('docker',['start','freight-v2-preview'],{stdio:'pipe'});
let ready=false;
for(let i=0;i<60;i++) {try {const r=await fetch(`${base}/health`);if(r.ok){ready=true;break}}catch{}await pause(1000)}
assert(ready);
const second=await login();
let recovered;
for(let i=0;i<15;i++) {
  recovered=(await (await second.api.get('/api/runs')).json()).find(r=>r.id===run.id);
  if(recovered.status==='FAILED') break;await pause(200);
}
assert.equal(recovered.status,'FAILED');
const unpublished=await second.api.get(`/api/results/${run.id}`);assert.equal(unpublished.status(),503);
const restart=await second.api.post(`/runs/${run.id}/restart`,{headers:second.headers});assert(restart.ok(),await restart.text());
for(let i=0;i<120;i++){if((await (await second.api.get("/api/runs")).json()).some(r=>r.id===run.id&&r.status==="COMPLETED"))break;await pause(250)}
const results=await (await second.api.get(`/api/results/${run.id}`)).json();assert.equal(results.length,size);
assert.equal(new Set(results.map(r=>r.trackingId)).size,size);
mkdirSync('reports/v2',{recursive:true});
writeFileSync('reports/v2/process-crash.json',JSON.stringify({kind:'actual Docker app SIGKILL after committed chunk',testedJarSha256,datasetId:data.id,runId:run.id,inputBytes:bytes.length,shipments:size,completedCountObservedBeforeKill:interruptedAt,completedCountAfterStartup:recovered.completed_count,startupState:recovered.status,partialResultsHttpStatus:unpublished.status(),rowsAfterRestart:results.length,duplicateRows:results.length-new Set(results.map(r=>r.trackingId)).size,recoveryIncludingContainerStartupMillis:Date.now()-recoveryStart},null,2));
await second.api.dispose();console.log(`Actual process interruption recovered: ${interruptedAt} committed before kill; ${results.length} final rows.`);
