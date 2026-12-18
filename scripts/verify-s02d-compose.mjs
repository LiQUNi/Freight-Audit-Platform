// S02-D isolated Compose deployment verification: migration first, runtime role, broker outage queryability.
import {registerAndLogin,csv,sleep,waitUntil} from './s02d-harness.mjs';
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {execFileSync} from 'node:child_process';
import {existsSync,readFileSync,writeFileSync,mkdirSync,copyFileSync} from 'node:fs';
import {randomBytes,randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';

const BASE='http://127.0.0.1:8098';
const ENV_FILE='work/s02-d/compose.env';
const COMPOSE=['compose','-p','freight-audit-s02-d','-f','compose.s02-d.yml','--env-file',ENV_FILE];
const out=`reports/tech-upgrade/S02-D/${new Date().toISOString().replace(/[-:.TZ]/g,'').slice(0,14)}/compose`;
mkdirSync(out,{recursive:true});
const report={started:new Date().toISOString(),base:BASE,steps:{},checks:{}};
const save=()=>writeFileSync(`${out}/verification.json`,JSON.stringify(report,null,2));
const sh=(cmd,args,opts={})=>execFileSync(cmd,args,{encoding:'utf8',maxBuffer:32*1024*1024,...opts});
const compose=(...args)=>sh('docker',[...COMPOSE,...args]);
const secret=()=>randomBytes(24).toString('base64url');
if(!existsSync(ENV_FILE)){
 const lines={
  S02D_DB_PORT:'55442',S02D_RABBIT_PORT:'56797',S02D_WEB_PORT:'8098',
  S02D_OWNER_PASSWORD:secret(),S02D_RUNTIME_PASSWORD:secret(),
  S02D_BROKER_USER:'s02d_broker',S02D_BROKER_PASSWORD:secret(),
  S02D_ADMIN_PASSWORD:secret(),S02D_REVIEWER_PASSWORD:secret(),S02D_VIEWER_PASSWORD:secret()
 };
 mkdirSync('work/s02-d',{recursive:true});
 writeFileSync(ENV_FILE,Object.entries(lines).map(([k,v])=>`${k}=${v}`).join('\n')+'\n');
}
const env=Object.fromEntries(readFileSync(ENV_FILE,'utf8').split(/\r?\n/).filter(l=>l.includes('=')).map(l=>{const i=l.indexOf('=');return [l.slice(0,i),l.slice(i+1)];}));
copyFileSync('target/freight-audit-platform-1.0.0.jar','target/java-freight-audit-1.0.0.jar');
let browser;
try{
 report.steps.up=compose('up','-d','--build').slice(-2000);
 const migrateId=compose('ps','-aq','migrate').trim().split(/\r?\n/)[0];
 const pgId=compose('ps','-q','postgres').trim().split(/\r?\n/)[0];
 const webId=compose('ps','-q','web').trim().split(/\r?\n/)[0];
 const workerId=compose('ps','-q','worker').trim().split(/\r?\n/)[0];
 assert(migrateId&&pgId&&webId&&workerId,'compose 服务未全部创建');
 const sql=q=>sh('docker',['exec',pgId,'psql','-U','freight','-d','audit_s02d','-v','ON_ERROR_STOP=1','-Atc',q]).trim();
 const sqlJson=q=>JSON.parse(sql(q));
 // Wait migration success (service exits 0) and web healthy.
 const deadline=Date.now()+180000;
 let migrated=false;
 while(Date.now()<deadline){
  const state=JSON.parse(sh('docker',['inspect',migrateId]))[0].State;
  if(state.Status==='exited'){
   assert.equal(state.ExitCode,0,'迁移服务必须先成功退出');
   migrated=true;break;
  }
  await sleep(500);
 }
 assert(migrated,'迁移服务超时');
 report.checks.migrationSucceeded=true;
 const health=await waitUntil(async()=>{try{const r=await fetch(BASE+'/health',{signal:AbortSignal.timeout(2000)});const b=await r.json();return r.status===200&&b.status==='healthy'&&b.database==='up'?b:false;}catch{return false;}},{timeout:120000,interval:500,label:'compose web health'});
 report.steps.initialHealth=health;
 assert.equal(health.role,'web');assert.equal(health.mode,'rabbit');
 // Apps must use runtime role, not owner.
 const webInspect=JSON.parse(sh('docker',['inspect',webId]))[0];
 const workerInspect=JSON.parse(sh('docker',['inspect',workerId]))[0];
 const envValue=(inspect,key)=>{const entry=(inspect.Config.Env||[]).find(v=>v.startsWith(key+'='));return entry?entry.slice(key.length+1):null;};
 assert.equal(envValue(webInspect,'DB_USER'),'audit_s02d_runtime');
 assert.equal(envValue(workerInspect,'DB_USER'),'audit_s02d_runtime');
 const roles=sql("select coalesce(string_agg(distinct usename,','),'') from pg_stat_activity where datname='audit_s02d' and usename is not null and pid<>pg_backend_pid()");
 report.databaseSessions=roles;
 assert(roles.includes('audit_s02d_runtime'),'应用连接应使用 runtime 角色');
 assert(!roles.split(',').includes('freight'),'应用不得使用 owner 连接');
 report.checks.runtimeRoleOnly=true;
 // Ordinary account workflow on compose deployment.
 browser=await chromium.launch();
 const username='s02d_compose_'+randomUUID().slice(0,8),password=randomUUID();
 const client=await registerAndLogin(browser,username,password,BASE);
 const contract='C-S02D-COMPOSE';
 const terms={carrier:'CN',contract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',
  divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,firstCents:5600,stepCents:400,
  remoteAuthorized:true,remoteCondition:'remote list confirmed in shipment facts',remoteFeeCents:1200,
  peakBps:800,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
 sql(`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
  values(gen_random_uuid(),'user:${username}','CN','${contract}',date '2026-10-01',date '2026-10-31',5000,
  '${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`);
 const data=csv(5,'CMP');
 const imported=await client.importInput({name:'S02D compose input',...data,contract});
 report.steps.imported=imported;
 // Stop broker: web remains queryable and health distinguishes scheduling degraded.
 compose('stop','rabbitmq');
 try{
  const run=await client.recalculate(imported.input);
  const degraded=await waitUntil(async()=>{const r=await fetch(BASE+'/health',{signal:AbortSignal.timeout(3000)});const b=await r.json();return r.status===200&&b.status==='healthy'&&b.database==='up'&&b.scheduling==='degraded'?b:false;},{timeout:20000,interval:300,label:'compose scheduling degraded'});
  report.steps.degradedHealth=degraded;
  const detail=await client.page.request.get(BASE+'/api/relations/'+imported.input+'?offset=0&limit=1');
  assert.equal(detail.status(),200,'broker 断开时 web 业务查询必须可用');
  report.checks.queryableDuringBrokerOutage=true;
  const outbox=sql(`select status from reconciliation_outbox where space='user:${username}' order by created_at desc limit 1`);
  assert.equal(outbox,'PENDING','broker 断开时事件保持持久待发');
  report.steps.outboxWhileBrokerDown=outbox;
  compose('start','rabbitmq');
  await client.waitRun(run,{timeout:120000});
  const ready=await waitUntil(async()=>{const r=await fetch(BASE+'/health');const b=await r.json();return r.status===200&&b.scheduling==='ready'?b:false;},{timeout:60000,interval:500,label:'compose scheduling ready'});
  report.steps.recoveredHealth=ready;
  const snapshot=sqlJson(`select json_build_object('status',status,'offset',chunk_offset,'outbox',(select status from reconciliation_outbox where space='user:${username}' order by created_at desc limit 1)) from audit_run where id='${run}'`);
  report.steps.afterBrokerRecovery=snapshot;
  assert.equal(snapshot.status,'COMPLETED');assert.equal(snapshot.outbox,'SENT');
  report.checks.brokerRecovery=true;
  report.passed=true;
 }finally{
  try{compose('start','rabbitmq');}catch{}
 }
}catch(error){
 report.passed=false;report.error=error.message;report.stack=error.stack;
}finally{
 if(browser)await browser.close();
 report.finished=new Date().toISOString();
 try{report.steps.ps=compose('ps');}catch{}
 try{report.steps.down=compose('down');}catch{}
 save();
 console.log(JSON.stringify({out,passed:report.passed,error:report.error,checks:report.checks},null,2));
 process.exit(report.passed?0:1);
}
