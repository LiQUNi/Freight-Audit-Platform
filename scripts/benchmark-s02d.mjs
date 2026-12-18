// S02-D performance comparison: original synchronous S02-A jar vs DB async vs Rabbit async, same data.
import {
 Cluster,ensureIsolated,bootstrap,registerAndLogin,csv,sql,sqlJson,snapshot,queueInfo,waitUntil,sleep,
 readSecrets,BASE,docker,APP_JAR,BROKER_CONTAINER,DB_CONTAINER
} from './s02d-harness.mjs';
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {spawn,execFileSync} from 'node:child_process';
import {mkdirSync,writeFileSync,openSync,closeSync,readFileSync,existsSync,copyFileSync} from 'node:fs';
import {randomUUID,createHash} from 'node:crypto';
import assert from 'node:assert/strict';

const SYNC_JAR='work/s02-d/sync.jar';
const ts=new Date().toISOString().replace(/[-:.TZ]/g,'').slice(0,14);
const out=`reports/tech-upgrade/S02-D/${ts}/performance`;
mkdirSync(out,{recursive:true});
const only1200=process.env.BENCH_1200_ONLY==='1';
const skip1200=process.env.BENCH_SKIP_1200==='1';
const result={started:new Date().toISOString(),output:out,environment:{},runs:{},checks:{}};
const save=()=>writeFileSync(`${out}/benchmark.json`,JSON.stringify(result,null,2));
const p95=values=>{const s=[...values].sort((a,b)=>a-b);return s[Math.max(0,Math.ceil(s.length*.95)-1)];};
const avg=values=>values.reduce((a,b)=>a+b,0)/values.length;
const hashFile=path=>createHash('sha256').update(readFileSync(path)).digest('hex').toUpperCase();

ensureIsolated();
bootstrap();
const secrets=readSecrets();
result.environment={
 databaseContainer:DB_CONTAINER,database:'audit_r4_preview',runtimeRole:'audit_r4_preview_runtime',
 brokerContainer:BROKER_CONTAINER,host:process.env.COMPUTERNAME||'local',java:execFileSync('java',['-version'],{encoding:'utf8',stdio:['ignore','pipe','pipe']}).split('\n')[0],
 asyncJarSha256:hashFile(APP_JAR),syncJarSha256:hashFile(SYNC_JAR),
 syncBaselineCommit:'07b99cd',leaseSeconds:600,chunkSize:500
};
// Clean isolated leftovers from earlier development runs.
sql("update audit_run set status='CANCELLED',error='BENCH_LEFTOVER',finished_at=now(),lease_owner=null,lease_expires_at=null where status in ('QUEUED','RUNNING') and input_revision_id is not null");
sql("update reconciliation_dispatch set state='DEAD',last_error_code='SUPERSEDED',claim_owner=null,claim_until=null,updated_at=now() where state in ('READY','CLAIMED')");
sql("update reconciliation_outbox set status='SENT',lease_owner=null,lease_until=null,last_error_code=null where status in ('PENDING','SENDING')");
try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','purge_queue','freight.reconciliation.run.v1');}catch{}

const children=[];
const BROKER_PORT=56796;
function propsFor(mode){
 const base={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:55441/audit_r4_preview?reWriteBatchedInserts=true`,
  'spring.datasource.username':'audit_r4_preview_runtime','spring.datasource.password':secrets.runtimePassword,
  'spring.flyway.enabled':false,'spring.batch.jdbc.initialize-schema':'never',
  'audit.model-key':'','audit.admin-password':'','audit.runtime-password':'',
  'audit.schedule.enabled':false,'audit.recover-on-startup':false,
  'spring.rabbitmq.host':'127.0.0.1','spring.rabbitmq.port':BROKER_PORT,
  'spring.rabbitmq.username':secrets.broker.user,'spring.rabbitmq.password':secrets.broker.password,
  'management.tracing.export.otlp.enabled':false,'spring.main.banner-mode':'off',
  'server.port':8097,'server.address':'127.0.0.1'
 };
 if(mode==='sync')return base;
 return {...base,'audit.reconciliation.mode':mode,'audit.reconciliation.lease-seconds':600,'audit.reconciliation.metrics-ms':5000};
}
async function waitLog(child,text,timeout=90000){
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  if(child.exited)throw Error(`${child.label} 退出 code=${child.exitCode} 日志=${child.logFile}`);
  if(existsSync(child.logFile)&&readFileSync(child.logFile,'utf8').includes(text))return;
  await sleep(200);
 }
 throw Error(`${child.label} 等待日志超时 ${text}`);
}
async function startMode(mode){
 if(mode==='sync'){
  const props=propsFor('sync');const file=`${out}/sync-web.log`;const fd=openSync(file,'w');
  const child=spawn('java',['-Xms1g','-Xmx2g','-jar',SYNC_JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],windowsHide:true});
  closeSync(fd);child.logFile=file;child.label='sync-web';child.exited=false;child.on('exit',c=>{child.exited=true;child.exitCode=c;});
  children.push(child);
  await waitLog(child,'Started FreightAuditApplication');
  await waitUntil(async()=>{try{const r=await fetch(BASE+'/health');return r.status===200;}catch{return false;}},{timeout:60000,label:'sync health'});
  return {web:child};
 }
 const roleProps=propsFor(mode);
 const start=async(role,label,extra={})=>{
  const props={...roleProps,...extra,'audit.role':role};
  if(role==='worker')props['spring.main.web-application-type']='none';
  const file=`${out}/${label}.log`;const fd=openSync(file,'w');
  const child=spawn('java',['-Xms1g','-Xmx2g','-jar',APP_JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props),AUDIT_ROLE:role},stdio:['ignore',fd,fd],windowsHide:true});
  closeSync(fd);child.logFile=file;child.label=label;child.exited=false;child.on('exit',c=>{child.exited=true;child.exitCode=c;});
  children.push(child);await waitLog(child,'Started FreightAuditApplication');return child;
 };
 const web=await start('web','web-'+mode);
 await waitUntil(async()=>{try{const r=await fetch(BASE+'/health');const b=await r.json();return r.status===200&&b.status==='healthy'&&b.database==='up';}catch{return false;}},{timeout:60000,label:`${mode} health`});
 const worker=await start('worker','worker-'+mode+'-1');
 const worker2=mode==='rabbit'?await start('worker','worker-'+mode+'-2'):null;
 return {web,worker,worker2};
}
async function stopMode(mode){
 for(const child of [...children].reverse()){
  if(child.exited)continue;
  try{child.kill('SIGKILL');}catch{}
  const deadline=Date.now()+8000;
  while(!child.exited&&Date.now()<deadline)await sleep(100);
  if(!child.exited){try{execFileSync('taskkill',['/F','/T','/PID',String(child.pid)]);}catch{}}
 }
 children.length=0;
 await sleep(800);
 try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','purge_queue','freight.reconciliation.run.v1');}catch{}
}
function timing(run){
 return sqlJson(`select json_build_object('status',status,
  'created',extract(epoch from created_at)*1000,'started',extract(epoch from started_at)*1000,
  'finished',extract(epoch from finished_at)*1000,'offset',chunk_offset) from audit_run where id='${run}'`);
}
async function createTenant(browser,prefix,rows){
 const username='s02d_'+prefix.toLowerCase()+'_'+randomUUID().slice(0,8),password=randomUUID();
 const client=await registerAndLogin(browser,username,password);
 const contract='C-S02D-'+prefix;
 const terms={carrier:'CN',contract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',
  divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,firstCents:5600,stepCents:400,
  remoteAuthorized:true,remoteCondition:'remote list confirmed in shipment facts',remoteFeeCents:1200,
  peakBps:800,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
 sql(`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
  values(gen_random_uuid(),'user:${username}','CN','${contract}',date '2026-10-01',date '2026-10-31',5000,
  '${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`);
 return {client,username,password,contract,rows,prefix};
}
async function importSync(client,contract,prefix,rows){
 const data=csv(rows,prefix);
 const multipart={name:'BENCH '+prefix,carrier:'CN',contract,warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(data.warehouse)},bills:{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(data.bills)}};
 let r=await client.page.request.post(BASE+'/api/relations/preview',{headers:await client.csrf(),multipart,timeout:600000});
 assert.equal(r.status(),200,await r.text());const preview=await r.json();
 const start=performance.now();
 r=await client.page.request.post(BASE+'/api/relations/import',{headers:await client.csrf(),multipart:{...multipart,confirmation:preview.hash},timeout:600000});
 const importMs=performance.now()-start;
 assert.equal(r.status(),200,'sync import 应同步返回完成: '+await r.text());
 const imported=await r.json();
 assert.equal(imported.duplicate,false);
 const detail=await client.page.request.get(BASE+'/api/relations/'+imported.id+'?offset=0&limit=1');
 const d=await detail.json();
 assert.equal(d.published,true,'sync import 完成后应已发布');
 return {input:imported.id,run:imported.run,importMs};
}
async function measureRecalc(client,input,asyncMode,timeout=900000){
 const startEpoch=Date.now();
 const start=performance.now();
 const body=await client.post('/api/relations/'+input+'/recalculate',undefined,asyncMode?202:200);
 const submitMs=performance.now()-start;
 const run=body.runs[0];
 if(asyncMode){
  await waitUntil(async()=>{const t=timing(run);if(t.status==='COMPLETED')return t;if(['FAILED','CANCELLED'].includes(t.status))throw Error('run '+run+' '+t.status);return false;},{timeout,interval:150,label:'run '+run});
 }
 const t=timing(run);
 assert.equal(t.status,'COMPLETED');
 return {run,submitMs,endToEndMs:t.finished-startEpoch,queueWaitMs:Math.max(0,t.started-t.created),
  executionMs:Math.max(0,t.finished-t.started),status:t.status,digest:snapshot(run).digest,offset:t.offset};
}
async function samplePool(stopFlag,store){
 const auth='Basic '+Buffer.from(store.user+':'+store.pass).toString('base64');
 while(!stopFlag.stop){
  try{
   const r=await fetch(BASE+'/actuator/prometheus',{headers:{Authorization:auth},signal:AbortSignal.timeout(2000)});
   if(r.status===200){
    const text=await r.text();
    for(const line of text.split('\n')){
     if(line.startsWith('hikaricp_connections_active')){const value=Number(line.trim().split(/\s+/).pop());if(Number.isFinite(value))store.maxActive=Math.max(store.maxActive,value);}
     if(line.startsWith('hikaricp_connections_pending')){const value=Number(line.trim().split(/\s+/).pop());if(Number.isFinite(value))store.maxPending=Math.max(store.maxPending,value);}
    }
   }
  }catch{}
  await sleep(100);
 }
}

const modes=['sync','db','rabbit'];
const browser=await chromium.launch();
try{
 // ---- 1200 rows: import once with original synchronous build ----
 if(!skip1200){
 await startMode('sync');
 const tenant1200=await createTenant(browser,'BENCH12',1200);
 const imported=await importSync(tenant1200.client,tenant1200.contract,'B12',1200);
 result.runs.import1200={importMs:imported.importMs,input:imported.input,run:imported.run,digest:snapshot(imported.run).digest};
 save();
 // synthetic admin for pool scrape
 const adminUser='bench_admin_'+randomUUID().slice(0,6),adminPass=randomUUID();
 const adminSession=await registerAndLogin(browser,adminUser,adminPass);await adminSession.close();
 sql(`update app_user set role='ADMIN' where username='${adminUser}'`);
 const poolStore={user:adminUser,pass:adminPass,maxActive:0,maxPending:0};
 const baselineDigest=result.runs.import1200.digest;
 const samples1200={sync:[],db:[],rabbit:[]};
 const rounds=3,samplesPerRound=10;
 for(const mode of modes){
  if(mode!=='sync'){await stopMode(mode);await startMode(mode);}
  await tenant1200.client.login();
  poolStore.maxActive=0;poolStore.maxPending=0;
  const asyncMode=mode!=='sync';
  // warmup (JIT/connection warmup, not counted)
  for(let w=0;w<3;w++)await measureRecalc(tenant1200.client,imported.input,asyncMode);
  const stopFlag={stop:false};const sampler=samplePool(stopFlag,poolStore);
  const startTime=Date.now();const count=rounds*samplesPerRound;
  for(let round=0;round<rounds;round++){
   const roundSamples=[];
   for(let i=0;i<samplesPerRound;i++){
    const m=await measureRecalc(tenant1200.client,imported.input,asyncMode);
    assert.equal(m.digest,baselineDigest,'重算摘要必须与基线一致');
    assert.equal(m.offset,1200);
    samples1200[mode].push({...m,round});
    roundSamples.push(m);
   }
   result.runs[`1200-${mode}-round${round+1}`]=roundSamples;
   save();
  }
  const elapsed=(Date.now()-startTime)/1000;
  stopFlag.stop=true;await sampler;
  const all=samples1200[mode];
  const submit=[...all.map(s=>s.submitMs)].sort((a,b)=>a-b);
  const execution=[...all.map(s=>s.executionMs)].sort((a,b)=>a-b);
  result.runs[`1200-${mode}-summary`]={
   samples:all.length,errorRate:0,
   submitP50Ms:submit[Math.floor(submit.length/2)],
   submitP95Ms:p95(submit),
   executionP50Ms:execution[Math.floor(execution.length/2)],
   executionP95Ms:p95(execution),
   queueWaitP95Ms:p95(all.map(s=>s.queueWaitMs)),
   endToEndP95Ms:p95(all.map(s=>s.endToEndMs)),
   throughputPerSec:all.length/elapsed,maxPoolActive:poolStore.maxActive,maxPoolPending:poolStore.maxPending
  };
  save();
 }
 const syncSummary=result.runs['1200-sync-summary'];
 const dbSummary=result.runs['1200-db-summary'];
 const rabbitSummary=result.runs['1200-rabbit-summary'];
 result.checks.submitP95ReducedAtLeast50Pct={
  db:1-dbSummary.submitP95Ms/syncSummary.submitP95Ms,
  rabbit:1-rabbitSummary.submitP95Ms/syncSummary.submitP95Ms
 };
 result.checks.executionP95NotDegradedOver10Pct={
  db:dbSummary.executionP95Ms/syncSummary.executionP95Ms-1,
  rabbit:rabbitSummary.executionP95Ms/syncSummary.executionP95Ms-1
 };
 save();
 }
 if(only1200){console.log(JSON.stringify({out,checks:result.checks},null,2));process.exit(0);}
 // ---- 100k original scale ----
 await stopMode('sync');await startMode('sync');
 const tenant100k=await createTenant(browser,'BENCH100K',100000);
 const imported100k=await importSync(tenant100k.client,tenant100k.contract,'B100K',100000);
 result.runs.import100k={importMs:imported100k.importMs,input:imported100k.input,run:imported100k.run,digest:snapshot(imported100k.run).digest};
 save();
 const baseline100k=result.runs.import100k.digest;
 for(const mode of modes){
  if(mode!=='sync'){await stopMode(mode);await startMode(mode);}
  await tenant100k.client.login();
  const asyncMode=mode!=='sync';
  const m=await measureRecalc(tenant100k.client,imported100k.input,asyncMode,900000);
  assert.equal(m.digest,baseline100k);assert.equal(m.offset,100000);
  result.runs[`100k-${mode}`]={...m};
  save();
 }
 console.log(JSON.stringify({out,checks:result.checks,runs:Object.fromEntries(Object.entries(result.runs).filter(([k])=>k.startsWith('100k')))},null,2));
}finally{
 await stopMode('all');
 await browser.close();
 result.finished=new Date().toISOString();save();
}
