// S03-A feasibility sampling (no business code changes): detail cache benefit and multi-JVM local quota gap.
// Runs only against the isolated r4-isolated PostgreSQL and isolated JVM instances; never touches 8086/8087.
import {spawn,spawnSync,execFileSync} from 'node:child_process';
import {readFileSync,writeFileSync,mkdirSync,openSync,closeSync,existsSync} from 'node:fs';
import {randomUUID,createHash} from 'node:crypto';
import http from 'node:http';
import assert from 'node:assert/strict';

const ROOT='D:/project/Freight Audit Platform';
const DB_CONTAINER='audit-r4-preview-pg', DB_NAME='audit_r4_preview', DB_PORT=55441;
const RUNTIME_ROLE='audit_r4_preview_runtime';
const JAR=ROOT+'/target/freight-audit-platform-1.0.0.jar';
const ts=new Date().toISOString().replace(/[-:.TZ]/g,'').slice(0,14);
const OUT=`reports/tech-upgrade/S03-A/${ts}`;
mkdirSync(`${OUT}/performance`,{recursive:true});
mkdirSync(`${OUT}/db`,{recursive:true});
mkdirSync(`${OUT}/api`,{recursive:true});
mkdirSync('work/s03-a',{recursive:true});
const docker=(...args)=>execFileSync('docker',args,{encoding:'utf8',maxBuffer:64*1024*1024}).trim();
const sql=query=>docker('exec',DB_CONTAINER,'psql','-q','-U','freight','-d',DB_NAME,'-v','ON_ERROR_STOP=1','-Atc',query);
const sqlInput=(input)=>{const r=spawnSync('docker',['exec','-i',DB_CONTAINER,'psql','-q','-U','freight','-d',DB_NAME,'-At'],{input,encoding:'utf8',maxBuffer:32*1024*1024});return (r.stdout||'')+(r.stderr||'');};
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const sha=value=>createHash('sha256').update(value).digest('hex').toUpperCase();
const pct=(values,p)=>{const s=[...values].sort((a,b)=>a-b);return s[Math.min(s.length-1,Math.max(0,Math.ceil(s.length*p)-1))];};
const stats=values=>({n:values.length,p50:pct(values,.5),p95:pct(values,.95),p99:pct(values,.99),min:Math.min(...values),max:Math.max(...values),avg:values.reduce((a,b)=>a+b,0)/values.length});

// ---- isolated environment identity ----
const dbInfo=JSON.parse(docker('inspect',DB_CONTAINER))[0];
assert.equal(dbInfo.Config.Labels['audit.scope'],'r4-isolated');
assert.equal(dbInfo.NetworkSettings.Ports['5432/tcp'][0].HostIp,'127.0.0.1');
assert.equal(dbInfo.NetworkSettings.Ports['5432/tcp'][0].HostPort,String(DB_PORT));
assert.equal(sql('select current_database()'),DB_NAME);
assert.equal(sql(`select r.rolsuper or r.rolbypassrls or exists(select 1 from pg_class where relowner=r.oid) from pg_roles r where rolname='${RUNTIME_ROLE}'`),'f');
const runtimePassword=readFileSync('work/r4/preview/runtime-password.txt','utf8').trim();
const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
const jarSha=sha(readFileSync(JAR));
const result={
 started:new Date().toISOString(), output:OUT,
 environment:{databaseContainer:DB_CONTAINER,database:DB_NAME,runtimeRole:RUNTIME_ROLE,jarSha256:jarSha,
  java:execFileSync('java',['-version'],{encoding:'utf8',stdio:['ignore','pipe','pipe']}).split('\n')[0],
  os:process.platform,node:process.version},
 cache:{}, quota:{}, checks:{}
};
const save=()=>writeFileSync(`${OUT}/performance/s03a-sampling.json`,JSON.stringify(result,null,2));

const children=[];
function startApp(port,extra={},label=`app-${port}`){
 const props={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${DB_NAME}?reWriteBatchedInserts=true&ApplicationName=s03a_${label}`,
  'spring.datasource.username':RUNTIME_ROLE,'spring.datasource.password':runtimePassword,
  'spring.flyway.enabled':false,'spring.batch.jdbc.initialize-schema':'never',
  'audit.role':'web','audit.reconciliation.mode':'db',
  'audit.reconciliation.dispatch-enabled':false,'audit.reconciliation.metrics-enabled':false,
  'audit.reconciliation.publisher-enabled':false,'audit.document.worker.enabled':false,
  'audit.recover-on-startup':false,'audit.schedule.enabled':false,
  'audit.model-key':'','audit.admin-password':'','audit.runtime-password':'',
  'server.port':port,'server.address':'127.0.0.1',
  'management.tracing.export.otlp.enabled':false,'spring.main.banner-mode':'off',
  ...extra
 };
 const log=`work/s03-a/${label}.log`;const fd=openSync(log,'w');
 const child=spawn('java',['-Xms512m','-Xmx1g','-jar',JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],windowsHide:true});
 closeSync(fd);
 child.logFile=log;child.label=label;child.exited=false;child.exitCode=null;
 child.on('exit',code=>{child.exited=true;child.exitCode=code;});
 children.push(child);
 return child;
}
async function waitHealth(port,timeout=90000){
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  try{const r=await fetch(`http://127.0.0.1:${port}/health`,{signal:AbortSignal.timeout(2000)});const b=await r.json();
   if(r.status===200&&b.status==='healthy'&&b.database==='up')return b;}catch{}
  await sleep(500);
 }
 throw Error('app health timeout '+port);
}
async function stopApp(child){
 if(!child||child.exited)return;
 try{child.kill('SIGKILL');}catch{}
 const deadline=Date.now()+8000;
 while(!child.exited&&Date.now()<deadline)await sleep(100);
 if(!child.exited){try{execFileSync('taskkill',['/F','/T','/PID',String(child.pid)]);}catch{}}
}
async function stopAll(){for(const child of [...children].reverse())await stopApp(child);children.length=0;await sleep(500);}

function parsePgLog(text){
 const entries=[];
 for(const line of text.split('\n')){
  if(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d+ \w+ \[\d+\] /.test(line))entries.push(line);
  else if(entries.length&&line.trim())entries[entries.length-1]+='\n'+line;
 }
 const executed=[],overhead=[];
 for(const entry of entries){
  const m=entry.match(/duration: ([\d.]+) ms\s+(parse|bind|execute|statement|fetch)\s*[^:]*:\s*([\s\S]*)$/);
  if(!m)continue;
  const statement=m[3].split('\nDETAIL:')[0].replace(/\s+/g,' ').trim();
  if(m[2]==='parse'||m[2]==='bind')overhead.push({ms:Number(m[1]),phase:m[2],statement});
  else executed.push({ms:Number(m[1]),statement});
 }
 return {executed,overhead,overheadMs:overhead.reduce((a,s)=>a+s.ms,0)};
}
function cookiesOf(res){
 const list=res.headers.getSetCookie?res.headers.getSetCookie():[res.headers.get('set-cookie')].filter(Boolean);
 return list.map(c=>c.split(';')[0]);
}
function csrfOf(html){const m=html.match(/name="_csrf"[^>]*value="([^"]+)"/);if(!m)throw Error('缺少CSRF字段');return m[1];}
async function registerUser(port,username,password){
 let res=await fetch(`http://127.0.0.1:${port}/register`);
 let cookie=cookiesOf(res).join('; ');
 const csrf=csrfOf(await res.text());
 res=await fetch(`http://127.0.0.1:${port}/register`,{method:'POST',redirect:'manual',
  headers:{'Content-Type':'application/x-www-form-urlencoded',Cookie:cookie},
  body:new URLSearchParams({username,password,confirmPassword:password,_csrf:csrf})});
 assert.equal(res.status,302,`注册失败 ${username} ${res.status}`);
 return username;
}
async function loginSession(port,username,password){
 let res=await fetch(`http://127.0.0.1:${port}/login`);
 let cookie=cookiesOf(res).join('; ');
 const csrf=csrfOf(await res.text());
 res=await fetch(`http://127.0.0.1:${port}/login`,{method:'POST',redirect:'manual',
  headers:{'Content-Type':'application/x-www-form-urlencoded',Cookie:cookie},
  body:new URLSearchParams({username,password,_csrf:csrf})});
 assert.equal(res.status,302,`登录失败 ${username} ${res.status}`);
 const set=cookiesOf(res); if(set.length)cookie=set.join('; ');
 assert.ok(cookie.includes('JSESSIONID='),'登录未返回会话');
 const session=await (await fetch(`http://127.0.0.1:${port}/api/session`,{headers:{Cookie:cookie}})).json();
 return {cookie,csrf:session.csrfToken,csrfHeader:session.csrfHeader};
}

// ================= Phase 1: detail cache feasibility =================
let tempUsername=null;
const originalHashes={};
try{
 docker('exec',DB_CONTAINER,'psql','-U','freight','-d',DB_NAME,'-c',`ALTER ROLE ${RUNTIME_ROLE} SET log_min_duration_statement=0`);
 const app=startApp(8099,{},'cache-web');
 const health=await waitHealth(8099);
 result.cache.health=health;

 tempUsername='s03a_key_'+randomUUID().slice(0,8);
 const tempPassword=randomUUID();
 await registerUser(8099,tempUsername,tempPassword);
 const tempHash=sql(`select password_hash from app_user where username='${tempUsername}'`);
 assert.ok(tempHash.length>20);
 sql(`update app_user set role='ADMIN' where username='${tempUsername}'`);
 // Pick isolated synthetic published inputs (1200 hot, 1200 cold, 100k large).
 const pick=completed=>sql(`select i.space||'|'||i.id||'|'||i.published_run_id||'|'||r.completed_count from parcel_input_revision i join audit_run r on r.space=i.space and r.id=i.published_run_id where i.space like 'user:s02d_bench%' and r.completed_count=${completed} order by i.space limit 1`);
 const parsePick=row=>{const [space,input,run,count]=row.split('|');return {space,input,run,count:Number(count)};};
 const hot=parsePick(pick(1200));
 const coldRow=sql(`select i.space||'|'||i.id||'|'||i.published_run_id||'|'||r.completed_count from parcel_input_revision i join audit_run r on r.space=i.space and r.id=i.published_run_id where i.space like 'user:s02d_bench12%' and i.space<>'${hot.space}' and r.completed_count=1200 order by i.space limit 1`);
 const cold=parsePick(coldRow);
 const big=parsePick(pick(100000));
 result.cache.batches={hot1200:hot,cold1200:cold,big100k:big};
 for(const item of [hot,cold,big]){
  const uname=item.space.replace(/^user:/,'');
  originalHashes[uname]=sql(`select password_hash from app_user where username='${uname}'`);
  sql(`update app_user set password_hash='${tempHash}' where username='${uname}'`);
 }
 const sessions={};
 for(const item of [hot,cold,big]){
  const uname=item.space.replace(/^user:/,'');
  sessions[item.space]=await loginSession(8099,uname,tempPassword);
  const probe=await fetch(`http://127.0.0.1:8099/api/relations/${item.input}?offset=0&limit=1`,{headers:{Cookie:sessions[item.space].cookie}});
  assert.equal(probe.status,200,`detail 预检失败 ${item.space}`);
  const body=await probe.json();
  assert.equal(body.published,true);
 }
 // Fixed distribution (60 requests per round): hot 1200 = 33, big100k first = 9, big100k mid = 9, cold 1200 = 9.
 const plan=[];
 const block=[...Array(11).fill(['hot1200',0]),...Array(3).fill(['big100k',0]),...Array(3).fill(['big100k',5000]),...Array(3).fill(['cold1200',0])];
 for(let i=0;i<3;i++)plan.push(...block);
 assert.equal(plan.length,60);
 const target=label=>label==='hot1200'?hot:label==='cold1200'?cold:big;
 const requestOne=async(label,offset,limit)=>{
  const item=target(label);
  const started=performance.now();
  const res=await fetch(`http://127.0.0.1:8099/api/relations/${item.input}?offset=${offset}&limit=${limit}`,{headers:{Cookie:sessions[item.space].cookie}});
  const text=await res.text();
  const ms=performance.now()-started;
  return {label,offset,limit,status:res.status,ms,bytes:Buffer.byteLength(text),digest:sha(text),totals:res.status===200?JSON.parse(text).totals:null};
 };
 // Warmup (not counted)
 for(const [label,offset] of [['hot1200',0],['big100k',0],['cold1200',0]])for(let i=0;i<2;i++)await requestOne(label,offset,25);
 const digestByKey=new Map();
 const rounds=[];
 for(let round=1;round<=3;round++){
  const samples=[];
  const since=new Date().toISOString();
  for(const [label,offset] of plan){
   const sample=await requestOne(label,offset,25);
   assert.equal(sample.status,200,`detail 失败 ${label} ${offset}`);
   const key=`${label}:${offset}`;
   if(!digestByKey.has(key))digestByKey.set(key,sample.digest);
   else assert.equal(sample.digest,digestByKey.get(key),'同输入详情响应必须稳定');
   samples.push(sample);
  }
  await sleep(900);
  const logText=(()=>{const r=spawnSync('docker',['logs','--since',since,DB_CONTAINER],{encoding:'utf8',maxBuffer:64*1024*1024});return (r.stdout||'')+(r.stderr||'');})();
  const parsed=parsePgLog(logText);
  const stmts=parsed.executed;
  const stored=stmts.filter(s=>/select statistics::text from audit_run/.test(s.statement));
  const storedOverhead=parsed.overhead.filter(s=>/select statistics::text from audit_run/.test(s.statement)).reduce((a,s)=>a+s.ms,0);
  const totalSql=stmts.reduce((a,s)=>a+s.ms,0)+parsed.overheadMs;
  const storedSql=stored.reduce((a,s)=>a+s.ms,0)+storedOverhead;
  const latencies=samples.map(s=>s.ms);
  const byLabel={};
  for(const label of ['hot1200','cold1200','big100k']){
   const values=samples.filter(s=>s.label===label).map(s=>s.ms);
   byLabel[label]=stats(values);
  }
  rounds.push({round,requests:samples.length,errorRate:0,latency:stats(latencies),byLabel,
   sql:{statements:stmts.length,statementsPerRequest:stmts.length/samples.length,
    totalDurationMs:Number(totalSql.toFixed(3)),avgDurationMsPerRequest:Number((totalSql/samples.length).toFixed(3)),
    protocolOverheadMs:Number(parsed.overheadMs.toFixed(3)),
    storedTotalsCount:stored.length,storedTotalsPerRequest:stored.length/samples.length,
    storedTotalsDurationMs:Number(storedSql.toFixed(3)),storedTotalsSharePct:totalSql===0?0:(storedSql/totalSql*100)},
   topStatements:Object.entries(stmts.reduce((acc,s)=>{const key=s.statement.slice(0,90);const row=acc[key]||(acc[key]={count:0,ms:0});row.count++;row.ms+=s.ms;return acc;},{})).map(([statement,row])=>({statement,...row,ms:Number(row.ms.toFixed(3))})).sort((a,b)=>b.count-a.count).slice(0,20)});
  save();
 }
 // Single isolated detail request: exact statement list and durations.
 const singleSince=new Date().toISOString();
 const single=await requestOne('hot1200',0,25);
 assert.equal(single.status,200);
 await sleep(900);
 const singleLog=(()=>{const r=spawnSync('docker',['logs','--since',singleSince,DB_CONTAINER],{encoding:'utf8',maxBuffer:64*1024*1024});return (r.stdout||'')+(r.stderr||'');})();
 const singleParsed=parsePgLog(singleLog);
 const singleStmts=singleParsed.executed.map(s=>({ms:Number(s.ms.toFixed(3)),statement:s.statement.slice(0,160)}));
 result.cache.singleRequest={label:'hot1200',offset:0,limit:25,httpMs:single.ms,statements:singleStmts.length,storedTotalsStatements:singleStmts.filter(s=>/select statistics::text from audit_run/.test(s.statement)).length,
  totalSqlMs:Number(singleParsed.executed.reduce((a,s)=>a+s.ms,0).toFixed(3)),protocolOverheadMs:Number(singleParsed.overheadMs.toFixed(3)),list:singleStmts};
 result.cache.rounds=rounds;
 result.cache.overall=(()=>{
  const sqlStmts=rounds.reduce((a,r)=>a+r.sql.statements,0),reqs=rounds.reduce((a,r)=>a+r.requests,0);
  const totalSql=rounds.reduce((a,r)=>a+r.sql.totalDurationMs,0);
  const storedCount=rounds.reduce((a,r)=>a+r.sql.storedTotalsCount,0);
  const storedMs=rounds.reduce((a,r)=>a+r.sql.storedTotalsDurationMs,0);
  return {requests:reqs,statements:sqlStmts,statementsPerRequest:sqlStmts/reqs,
   storedTotalsPerRequest:storedCount/reqs,storedTotalsSharePct:totalSql===0?0:storedMs/totalSql*100,
   storedTotalsAvgMs:storedCount?storedMs/storedCount:0,totalSqlAvgMsPerRequest:totalSql/reqs};
 })();

 // ---- direct SQL benchmarks as runtime role with tenant setting ----
 const explain=(space,run)=>{
  const out=sqlInput(`SET ROLE ${RUNTIME_ROLE};\nSET audit.tenant='${space}';\nEXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) select statistics::text from audit_run where space='${space}' and id='${run}';\n`);
  const start=out.indexOf('[');const end=out.lastIndexOf(']');
  const plan=JSON.parse(out.slice(start,end+1))[0];
  return {executionMs:plan['Execution Time'],planningMs:plan['Planning Time'],plan:plan.Plan,sharedHit:plan.Plan['Shared Hit Blocks'],sharedRead:plan.Plan['Shared Read Blocks']};
 };
 const loopTiming=(space,run,n=50)=>{
  let script=`SET ROLE ${RUNTIME_ROLE};\nSET audit.tenant='${space}';\n\\timing on\n`;
  for(let i=0;i<n;i++)script+=`select statistics::text from audit_run where space='${space}' and id='${run}';\n`;
  const out=sqlInput(script);
  const times=[...out.matchAll(/^Time: ([\d.]+) ms$/gm)].map(m=>Number(m[1]));
  return {samples:times.length,stats:stats(times),raw:times};
 };
 const totalsSql=(space,input,run)=>`select
   (select count(*) from parcel_shipment_revision where space='${space}' and input_revision_id='${input}') as shipments,
   (select count(*) from input_charge where space='${space}' and input_revision_id='${input}') as charges,
   (select count(*) from charge_assessment where space='${space}' and run_id='${run}') as assessments,
   (select count(*) from charge_assessment where space='${space}' and run_id='${run}' and calculation_state='UNRATEABLE') as unrateable,
   (select count(*) from charge_assessment where space='${space}' and run_id='${run}' and quality='NEEDS_EVIDENCE') as needs_evidence,
   (select count(*) from charge_assessment where space='${space}' and run_id='${run}' and eligibility='ELIGIBLE') as eligible_count,
   (select coalesce(sum(amount),0) from expected_charge where space='${space}' and run_id='${run}') as expected_total,
   (select coalesce(sum(difference),0) from charge_assessment where space='${space}' and run_id='${run}' and eligibility='ELIGIBLE') as eligible_total,
   (select coalesce(sum(c.original_amount),0) from charge_assessment a
     join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
     join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id='${input}'
    where a.space='${space}' and a.run_id='${run}' and c.line_kind='ORIGINAL') as billed_total,
   (select coalesce(sum(a.net_billed),0) from charge_assessment a
     join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
     join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id='${input}'
    where a.space='${space}' and a.run_id='${run}' and c.line_kind='ORIGINAL') as net_billed_total,
   (select coalesce(sum(difference),0) from charge_assessment where space='${space}' and run_id='${run}' and difference>0) as over_total,
   (select count(*) from charge_adjustment where space='${space}' and state='CONFIRMED' and shipment_id in
     (select shipment_id from parcel_shipment_revision where space='${space}' and input_revision_id='${input}')) as confirmed_adjustments`;
 const fallbackExplain=(space,input,run)=>{
  const out=sqlInput(`SET ROLE ${RUNTIME_ROLE};\nSET audit.tenant='${space}';\nEXPLAIN (ANALYZE, FORMAT JSON) ${totalsSql(space,input,run)};\n`);
  const start=out.indexOf('[');const end=out.lastIndexOf(']');
  const plan=JSON.parse(out.slice(start,end+1))[0];
  return {executionMs:plan['Execution Time'],planningMs:plan['Planning Time']};
 };
 result.cache.db={
  storedTotalsExplain1200:explain(hot.space,hot.run),
  storedTotalsExplain100k:explain(big.space,big.run),
  storedTotalsLoop1200:loopTiming(hot.space,hot.run),
  storedTotalsLoop100k:loopTiming(big.space,big.run),
  fallbackTotalsExplain1200:fallbackExplain(hot.space,hot.input,hot.run),
  fallbackTotalsExplain100k:fallbackExplain(big.space,big.input,big.run)
 };
 // ---- immutability evidence ----
 result.cache.immutability={
  writers:[
   {file:'src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java',method:'completeRun',line:806,condition:'update audit_run set status=\'COMPLETED\',...,statistics=?::jsonb ... where status=\'RUNNING\' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and not cancel_requested and input_revision_id=? and chunk_offset=total_units and total_units=(select count(*) ...)'},
   {file:'src/main/java/com/example/freightaudit/batch/AuditBatch.java',method:'freightJob tasklet',line:58,condition:'legacy dataset runs only: update audit_run set statistics=?::jsonb,status=\'COMPLETED\' where id=? (input_revision_id is null for these runs)'}
  ],
  triggerDefinition:sql("select pg_get_triggerdef(oid) from pg_trigger where tgname='audit_run_terminal_guard'"),
  triggerFunction:sql("select pg_get_functiondef('audit_run_terminal_guard'::regproc)"),
  runtimeGrants:sql(`select string_agg(privilege_type,',' order by privilege_type) from information_schema.role_table_grants where table_name='audit_run' and grantee='${RUNTIME_ROLE}'`),
  statisticsUpdateAsRuntime:(()=>{
   const out=sqlInput(`SET ROLE ${RUNTIME_ROLE};\nSET audit.tenant='${hot.space}';\nBEGIN;\nSELECT 'before='||md5(statistics::text) FROM audit_run WHERE id='${hot.run}';\nUPDATE audit_run SET statistics='{"tampered":true}'::jsonb WHERE id='${hot.run}';\nSELECT 'inside='||md5(statistics::text) FROM audit_run WHERE id='${hot.run}';\nROLLBACK;\nSELECT 'after_rollback='||md5(statistics::text) FROM audit_run WHERE id='${hot.run}';\n`);
   return out.trim().split('\n').filter(l=>/before=|inside=|after_rollback=|UPDATE /.test(l));
  })(),
  statusRewriteBlocked:(()=>{
   const out=sqlInput(`SET ROLE ${RUNTIME_ROLE};\nSET audit.tenant='${hot.space}';\nBEGIN;\nUPDATE audit_run SET status='RUNNING' WHERE id='${hot.run}';\nROLLBACK;\n`);
   return out.trim().split('\n').filter(l=>/ERROR|CHECK|已结束/.test(l));
  })()
 };
 // Pool and CPU observation during a separate continuous load window (not part of SQL count window).
 {
  const basic='Basic '+Buffer.from(`${tempUsername}:${tempPassword}`).toString('base64');
  const observed={samples:0,maxActive:0,maxPending:0,maxPoolSize:0,maxProcessCpu:0,maxSystemCpu:0,requests:0,errors:0};
  let stop=false;
  const poll=async()=>{
   while(!stop){
    try{
     const r=await fetch('http://127.0.0.1:8099/actuator/prometheus',{headers:{Authorization:basic},signal:AbortSignal.timeout(2000)});
     if(r.status===200){
      observed.samples++;
      for(const line of (await r.text()).split('\n')){
       const [head,value]=line.trim().split(/\s+/);const v=Number(value);
       if(!Number.isFinite(v))continue;
       const name=head.split('{')[0];
       if(name==='hikaricp_connections_active')observed.maxActive=Math.max(observed.maxActive,v);
       if(name==='hikaricp_connections_pending')observed.maxPending=Math.max(observed.maxPending,v);
       if(name==='hikaricp_connections_max')observed.maxPoolSize=Math.max(observed.maxPoolSize,v);
       if(name==='process_cpu_usage')observed.maxProcessCpu=Math.max(observed.maxProcessCpu,v);
       if(name==='system_cpu_usage')observed.maxSystemCpu=Math.max(observed.maxSystemCpu,v);
      }
     }
    }catch{}
    await sleep(250);
   }
  };
  const poller=poll();
  const until=Date.now()+8000;
  while(Date.now()<until){
   for(const [label,offset] of [['hot1200',0],['big100k',0],['cold1200',0]]){
    const s=await requestOne(label,offset,25);
    observed.requests++;if(s.status!==200)observed.errors++;
   }
  }
  stop=true;await poller;
  observed.poolConfiguredMax=30;
  result.cache.poolCpu=observed;
 }
 save();
 await stopApp(app);
 docker('exec',DB_CONTAINER,'psql','-U','freight','-d',DB_NAME,'-c',`ALTER ROLE ${RUNTIME_ROLE} RESET log_min_duration_statement`);
}catch(error){
 result.cache.error=error.stack||String(error);save();throw error;
}finally{
 await stopAll();
 if(tempUsername){
  for(const [uname,hash] of Object.entries(originalHashes)){
   try{sql(`update app_user set password_hash='${hash}' where username='${uname}'`);}catch{}
  }
  try{sql(`update app_user set role='OWNER' where username='${tempUsername}'`);}catch{}
 }
 try{docker('exec',DB_CONTAINER,'psql','-U','freight','-d',DB_NAME,'-c',`ALTER ROLE ${RUNTIME_ROLE} RESET log_min_duration_statement`);}catch{}
}

// ================= Phase 2: multi-JVM local quota evidence =================
let fakeServer=null;
try{
 const fake={requests:0,paths:[],firstAt:null,lastAt:null};
 fakeServer=http.createServer((req,res)=>{
  let body='';req.on('data',c=>body+=c);req.on('end',()=>{
   fake.requests++;if(!fake.firstAt)fake.firstAt=new Date().toISOString();fake.lastAt=new Date().toISOString();
   fake.paths.push(req.url);
   const content=JSON.stringify({invoice_number:'INV-S03A',carrier_name:'CN',invoice_date:'2026-10-15',
    items:[{tracking_id:'S03A0000001',billed_weight:500,base_charge:10.00,fuel_surcharge:0,tax:0,grand_total:10.00}]});
   const payload=JSON.stringify({id:'s03a-'+fake.requests,object:'chat.completion',created:1,model:'deepseek-v4-flash',
    choices:[{index:0,finish_reason:'stop',message:{role:'assistant',content}}],
    usage:{prompt_tokens:10,completion_tokens:10,total_tokens:20}});
   res.writeHead(200,{'Content-Type':'application/json','Content-Length':Buffer.byteLength(payload)});res.end(payload);
  });
 });
 await new Promise(resolve=>fakeServer.listen(18080,'127.0.0.1',resolve));
 const modelProps={'audit.model-key':'local-test-only','audit.model-base-url':'http://127.0.0.1:18080','audit.model':'deepseek-v4-flash'};
 const appA=startApp(8099,modelProps,'quota-web-a');
 const appB=startApp(8100,modelProps,'quota-web-b');
 const [healthA,healthB]=await Promise.all([waitHealth(8099),waitHealth(8100)]);
 result.quota.health={a:healthA,b:healthB};
 assert.equal(healthA.model_available,true);
 assert.equal(healthB.model_available,true);
 const username='s03a_quota_'+randomUUID().slice(0,8), password=randomUUID();
 await registerUser(8099,username,password);
 const rawText='Synthetic invoice for quota sampling. Invoice INV-S03A. Carrier CN. Item S03A0000001 weight 500 base 10.00.';
 async function attempt(port,session){
  const res=await fetch(`http://127.0.0.1:${port}/api/extract`,{method:'POST',headers:{'Content-Type':'application/json',Cookie:session.cookie,[session.csrfHeader]:session.csrf},
   body:JSON.stringify({raw_text:rawText})});
  const text=await res.text();
  return {status:res.status,body:text.slice(0,200)};
 }
 async function runInstance(port,label,sessions){
  const outcomes=[];
  const beforeFake=fake.requests;
  for(let i=0;i<sessions;i++){
   const session=await loginSession(port,username,password);
   const outcome=await attempt(port,session);
   outcomes.push({session:i+1,...outcome});
  }
  return {label,port,sessions,allowed:outcomes.filter(o=>o.status===200).length,
   rejected:outcomes.filter(o=>o.status!==200).length,
   rejectionMessages:[...new Set(outcomes.filter(o=>o.status!==200).map(o=>o.body))],
   fakeModelCalls:fake.requests-beforeFake,outcomes};
 }
 const a=await runInstance(8099,'instance-a',21);
 const b=await runInstance(8100,'instance-b',21);
 result.quota.instances={a,b};
 result.quota.combined={allowed:a.allowed+b.allowed,rejected:a.rejected+b.rejected,fakeModelCalls:fake.requests,
  policyIpLimit:20,policyGlobalLimit:150,observedOverPolicy:a.allowed+b.allowed-20};
 result.quota.fakeModel={requests:fake.requests,paths:[...new Set(fake.paths)],firstAt:fake.firstAt,lastAt:fake.lastAt};
 save();
 await stopApp(appA);await stopApp(appB);
}catch(error){
 result.quota.error=error.stack||String(error);save();throw error;
}finally{
 await stopAll();
 if(fakeServer)await new Promise(resolve=>fakeServer.close(resolve));
 result.finished=new Date().toISOString();save();
}
console.log(JSON.stringify({output:OUT,jarSha256:jarSha,cacheOverall:result.cache.overall,quotaCombined:result.quota.combined},null,2));
