// S04 FINAL-04: fixed mixed multi-tenant concurrency benchmark (3 rounds, 8 workers, 360 operations).
// Runs against the isolated preview application on the final S04 JAR; synthetic tenants/data only.
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {registerAndLogin,loginExisting,csv,sleep} from './s02d-harness.mjs';
import {mkdirSync,writeFileSync,readFileSync} from 'node:fs';
import {createHash,randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';

const BASE=process.env.S04_BASE||'http://127.0.0.1:8096';
const OUT=process.env.S04_OUT||'reports/tech-upgrade/S04/20261218124837';
const PERF_DIR=OUT+'/performance';
mkdirSync(PERF_DIR,{recursive:true});
const SEED=Number(process.env.S04_SEED||20261218);
const CONCURRENCY=8;
const OPS_PER_WORKER=15;
const ROUNDS=3;
const WARMUP_OPS=16;
const TAG=randomUUID().slice(0,6);
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const jarSha=createHash('sha256').update(readFileSync('target/freight-audit-platform-1.0.0.jar')).digest('hex').toUpperCase();
assert.equal(state.sha256,jarSha,'预览进程必须运行最终 S04 JAR');
const report={
 synthetic:true,started:new Date().toISOString(),base:BASE,output:PERF_DIR,
 environment:{jarSha256:jarSha,previewPid:state.pid,previewPort:state.port,database:state.database,reconciliationMode:state.reconciliationMode,seed:SEED,concurrency:CONCURRENCY,opsPerWorker:OPS_PER_WORKER,rounds:ROUNDS,warmupOps:WARMUP_OPS,sampleCount:ROUNDS*CONCURRENCY*OPS_PER_WORKER},
 mix:{relation_list:18,relation_detail:18,contract_list:12,case_list:12,alerts_list:6,eligible_list:6,recalc:14,cancel:10,contract_publish:12,case_create_submit:12},
 warmup:[],rounds:[],samples:[],errors:[],checks:{}
};
const save=()=>writeFileSync(PERF_DIR+'/mixed-benchmark.json',JSON.stringify(report,null,2));
function rng(seed){let x=seed>>>0;return()=>{x^=x<<13;x^=x>>>17;x^=x<<5;return((x>>>0)/4294967296);};}
const rand=rng(SEED);
const mixKinds=[];
for(const [kind,count] of Object.entries(report.mix))for(let i=0;i<count;i++)mixKinds.push(kind);
assert.equal(mixKinds.length,120);
for(let i=mixKinds.length-1;i>0;i--){const j=Math.floor(rand()*(i+1));[mixKinds[i],mixKinds[j]]=[mixKinds[j],mixKinds[i]];}
const termsFor=contract=>({carrier:'CN',contract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'});
const percentile=(values,p)=>{if(!values.length)return null;const s=[...values].sort((a,b)=>a-b);return s[Math.max(0,Math.ceil(s.length*p)-1)];};
function summary(samples){
 const lat=samples.map(s=>s.latencyMs).sort((a,b)=>a-b);
 return {samples:samples.length,errors:samples.filter(s=>!s.ok).length,errorRate:samples.length?samples.filter(s=>!s.ok).length/samples.length:0,p50Ms:percentile(lat,.5),p95Ms:percentile(lat,.95),p99Ms:percentile(lat,.99),maxMs:lat.at(-1)||null};
}
function byKind(samples){return Object.fromEntries([...new Set(samples.map(s=>s.kind))].sort().map(kind=>[kind,summary(samples.filter(s=>s.kind===kind))]));}
async function request(client,method,path,{data,expected=[200],timeout=60000}={}){
 const headers=method==='GET'?{}:await client.csrf();
 const res=await client.page.request.fetch(client.base+path,{method,headers,...(data!==undefined?{data}:{}),timeout});
 const text=await res.text();
 if(!expected.includes(res.status()))throw Error(`${method} ${path} -> ${res.status()} ${text.slice(0,240)}`);
 return {status:res.status(),text,json:()=>JSON.parse(text)};
}
async function waitRun(client,run,{expect='COMPLETED',timeout=120000}={}){
 const deadline=Date.now()+timeout;let last=null;
 while(Date.now()<deadline){
  const s=(await request(client,'GET','/api/relations/runs/'+run)).json();
  last=s;
  if(s.status===expect)return s;
  if(['FAILED','INTERRUPTED','CANCELLED'].includes(s.status))throw Error(`run ${run} status=${s.status} error=${s.error||''}`);
  await sleep(100);
 }
 throw Error(`run ${run} wait ${expect} timeout last=${JSON.stringify(last)}`);
}
async function publishTariff(client,contract){
 const tariff=(await request(client,'POST','/api/tariffs',{data:termsFor(contract)})).json();
 for(const action of ['submit','approve','publish'])await request(client,'POST','/api/tariffs/'+tariff.id+'/'+action);
 return tariff.id;
}
async function seedTenant(browser,label){
 const username='s04mix_'+label.toLowerCase()+'_'+TAG,password=randomUUID();
 const client=await registerAndLogin(browser,username,password,BASE);
 const contractFor=suffix=>`C-S04-MIX-${label}-${TAG}-${suffix}`;
 const prefix=('S04'+label).slice(0,6);
 const caseContract=contractFor('CASE');await publishTariff(client,caseContract);
 const caseImport=await client.importInput({name:'S04 mixed case pool '+label,contract:caseContract,...csv(200,prefix+'CP')});
 const recalcContract=contractFor('RECALC');await publishTariff(client,recalcContract);
 const recalcInput=(await client.importInput({name:`S04 mixed recalc ${label}`,contract:recalcContract,...csv(20,prefix+'R')})).input;
 const cancelContract=contractFor('CANCEL');await publishTariff(client,cancelContract);
 const cancelInput=(await client.importInput({name:`S04 mixed cancel ${label}`,contract:cancelContract,...csv(800,prefix+'C')})).input;
 const eligible=(await request(client,'GET',`/api/cases/eligible?input=${caseImport.input}&offset=0&limit=200`)).json();
 assert.equal(eligible.length,200,`${label} 应生成 200 个可建案差额`);
 await client.close();
 return {label,username,password,caseInput:caseImport.input,recalcInput,cancelInput,eligible,nextEligible:0};
}
async function op(client,worker,kind,seq){
 const t0=performance.now();
 let status=200,extra={};
 if(kind==='relation_list')await request(client,'GET','/api/relations');
 else if(kind==='relation_detail')await request(client,'GET',`/api/relations/${worker.tenant.caseInput}?offset=0&limit=20`);
 else if(kind==='contract_list')await request(client,'GET','/api/tariffs');
 else if(kind==='case_list')await request(client,'GET','/api/cases');
 else if(kind==='alerts_list')await request(client,'GET','/api/alerts?limit=20');
 else if(kind==='eligible_list')await request(client,'GET',`/api/cases/eligible?input=${worker.tenant.caseInput}&offset=0&limit=50`);
 else if(kind==='recalc'){
  const submitStart=performance.now();
  const body=(await request(client,'POST',`/api/relations/${worker.recalcInput}/recalculate`,{expected:[202]})).json();
  const submitMs=performance.now()-submitStart;
  assert.equal(body.runs.length,1);
  const run=body.runs[0];
  const done=await waitRun(client,run,{expect:'COMPLETED'});
  extra={run,submitMs,endToEndMs:performance.now()-t0,offset:done.offset,status:done.status};
 }
 else if(kind==='cancel'){
  const body=(await request(client,'POST',`/api/relations/${worker.cancelInput}/recalculate`,{expected:[202]})).json();
  const run=body.runs[0];
  const cancelStart=performance.now();
  const cancel=(await request(client,'POST',`/api/relations/runs/${run}/cancel`)).json();
  const cancelMs=performance.now()-cancelStart;
  const terminal=await waitRun(client,run,{expect:'CANCELLED'});
  extra={run,cancelMs,state:cancel.state,terminal:terminal.status,terminalMs:performance.now()-t0};
  status=cancel.state==='CANCELLED'?200:202;
 }
 else if(kind==='contract_publish'){
  const contract=`C-S04-${TAG}-${String(seq).padStart(4,'0')}`;
  const id=await publishTariff(client,contract);
  extra={contract,id};
 }
 else if(kind==='case_create_submit'){
  const eligible=worker.tenant.eligible[worker.tenant.nextEligible++];
  if(!eligible)throw Error('可建案差额池耗尽');
  const created=(await request(client,'POST',`/api/cases?assessment=${eligible.id}&title=${encodeURIComponent('S04混合并发合成案件')}&reason=${encodeURIComponent('S04混合并发验收')}`)).json();
  const detail=(await request(client,'GET','/api/cases/'+created.id)).json();
  const version=detail.version??1;
  await request(client,'POST',`/api/cases/${created.id}/submit?version=${version}`);
  extra={caseId:created.id,assessmentId:eligible.id,version};
 }
 else throw Error('unknown kind '+kind);
 return {status,extra,latencyMs:performance.now()-t0};
}

const browser=await chromium.launch();
const clients=[];
try{
 const labels=['A','B','C','D','E','F','G','H'];
 const tenants=[];
 for(const label of labels)tenants.push(await seedTenant(browser,label));
 const workers=[];
 for(const tenant of tenants){
  const client=await loginExisting(browser,tenant.username,tenant.password,BASE);
  clients.push(client);
  workers.push({id:workers.length,tenant,client,recalcInput:tenant.recalcInput,cancelInput:tenant.cancelInput});
 }
 assert.equal(workers.length,CONCURRENCY);
 // Warmup: fixed 2 query operations per worker, excluded from measured samples.
 const warmTasks=[];
 for(const worker of workers){
  for(const kind of ['relation_detail','contract_list']){
   warmTasks.push((async()=>{const t0=performance.now();try{await request(worker.client,'GET',kind==='relation_detail'?`/api/relations/${worker.tenant.caseInput}?offset=0&limit=20`:'/api/tariffs');report.warmup.push({worker:worker.id,kind,ok:true,latencyMs:performance.now()-t0});}catch(error){report.warmup.push({worker:worker.id,kind,ok:false,error:error.message});}})());
  }
 }
 await Promise.all(warmTasks);
 assert.equal(report.warmup.length,WARMUP_OPS);assert.ok(report.warmup.every(v=>v.ok),'预热失败');
 // Build deterministic per-round assignments from fixed mix (120 ops -> 15 per worker).
 const roundPlan=Array.from({length:CONCURRENCY},()=>[]);
 mixKinds.forEach((kind,i)=>roundPlan[i%CONCURRENCY].push(kind));
 assert.ok(roundPlan.every(v=>v.length===OPS_PER_WORKER));
 let globalSeq=0;
 for(let round=1;round<=ROUNDS;round++){
  const roundStart=Date.now();const roundSamples=[];
  await Promise.all(workers.map(async worker=>{
   for(const kind of roundPlan[worker.id]){
    const seq=++globalSeq;
    const sample={round,worker:worker.id,tenant:worker.tenant.label,kind,seq};
    try{
     const result=await op(worker.client,worker,kind,seq);
     Object.assign(sample,result,{ok:true});
    }catch(error){
     Object.assign(sample,{ok:false,error:error.message});
     report.errors.push({round,worker:worker.id,tenant:worker.tenant.label,kind,seq,error:error.message});
    }
    sample.latencyMs=Number(sample.latencyMs||0);
    roundSamples.push(sample);report.samples.push(sample);
   }
  }));
  const elapsedSec=(Date.now()-roundStart)/1000;
  const summaryRound={round,elapsedSec,samples:roundSamples.length,throughputPerSec:roundSamples.length/elapsedSec,...summary(roundSamples),byKind:byKind(roundSamples),counts:Object.fromEntries(Object.entries(report.mix).map(([kind])=>[kind,roundSamples.filter(s=>s.kind===kind).length]))};
  report.rounds.push(summaryRound);save();
  console.log(JSON.stringify({round,elapsedSec:Number(elapsedSec.toFixed(2)),throughputPerSec:Number(summaryRound.throughputPerSec.toFixed(2)),errorRate:summaryRound.errorRate,p95Ms:Number(summaryRound.p95Ms.toFixed(2))}));
 }
 const all=report.samples;
 assert.equal(all.length,ROUNDS*CONCURRENCY*OPS_PER_WORKER);
 assert.equal(report.errors.length,0,'混合并发不得出现错误');
 assert.equal(report.rounds.length,3);
 for(const kind of Object.keys(report.mix))assert.equal(all.filter(s=>s.kind===kind).length,report.mix[kind]*ROUNDS,`${kind} 固定请求数`);
 const recalcSamples=all.filter(s=>s.kind==='recalc');
 report.recalcEndToEnd={p50Ms:percentile(recalcSamples.map(s=>s.extra.endToEndMs),.5),p95Ms:percentile(recalcSamples.map(s=>s.extra.endToEndMs),.95),p99Ms:percentile(recalcSamples.map(s=>s.extra.endToEndMs),.99)};
 report.cancelSummary={total:all.filter(s=>s.kind==='cancel').length,accepted:all.filter(s=>s.kind==='cancel'&&['CANCELLED','CANCEL_REQUESTED'].includes(s.extra.state)).length,terminalCancelled:all.filter(s=>s.kind==='cancel'&&s.extra.terminal==='CANCELLED').length,cancelApiP95Ms:percentile(all.filter(s=>s.kind==='cancel').map(s=>s.extra.cancelMs),.95)};
 report.overall=summary(all);report.byKind=byKind(all);
 report.checks={threeRounds:true,fixedMix:true,zeroErrors:true,recalcAllCompleted:recalcSamples.every(s=>s.extra.status==='COMPLETED'),cancelAllTerminalCancelled:report.cancelSummary.terminalCancelled===report.cancelSummary.total,caseAllSubmitted:all.filter(s=>s.kind==='case_create_submit').every(s=>s.extra.caseId),contractAllPublished:all.filter(s=>s.kind==='contract_publish').every(s=>s.extra.id)};
 assert.ok(report.checks.cancelAllTerminalCancelled,'取消操作必须全部进入 CANCELLED');
 report.passed=true;report.finished=new Date().toISOString();save();
 console.log(JSON.stringify({out:PERF_DIR,passed:true,environment:report.environment,overall:report.overall,recalcEndToEnd:report.recalcEndToEnd,cancelSummary:report.cancelSummary,rounds:report.rounds.map(r=>({round:r.round,throughputPerSec:Number(r.throughputPerSec.toFixed(2)),p50Ms:Number(r.p50Ms.toFixed(2)),p95Ms:Number(r.p95Ms.toFixed(2)),p99Ms:Number(r.p99Ms.toFixed(2)),errorRate:r.errorRate}))},null,2));
}catch(error){
 report.passed=false;report.error=error.stack||String(error);save();console.error('S04 MIXED BENCHMARK FAILED:',error.stack||error);process.exitCode=1;
}finally{
 for(const client of clients){try{await client.close();}catch{}}
 try{await browser.close();}catch{}
}
