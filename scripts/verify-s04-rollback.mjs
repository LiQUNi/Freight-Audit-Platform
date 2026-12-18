// S04 FINAL-06: isolated backup/restore, MQ->DB rollback, Redis quota rollback and app-version rollback drill.
// Never purges queues, never deletes tables/volumes, never touches user 8086/8087 instances.
import {execFileSync,spawn} from 'node:child_process';
import {existsSync,readFileSync,writeFileSync,mkdirSync,openSync,closeSync} from 'node:fs';
import {createHash,randomUUID} from 'node:crypto';
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {registerAndLogin,loginExisting} from './s02d-harness.mjs';
import assert from 'node:assert/strict';

const OUT=process.env.S04_OUT||'reports/tech-upgrade/S04/20261218124837';
const DIR=OUT+'/rollback';mkdirSync(DIR,{recursive:true});
const ENV_FILE='work/s03-d/compose.env';
const COMPOSE=['compose','-p','freight-audit-s03','-f','compose.s03.yml','--env-file',ENV_FILE];
const BASE='http://127.0.0.1:8090',BASE2='http://127.0.0.1:8091';
const env=Object.fromEntries(readFileSync(ENV_FILE,'utf8').split(/\r?\n/).filter(l=>l.includes('=')).map(l=>{const i=l.indexOf('=');return [l.slice(0,i),l.slice(i+1)];}));
const report={synthetic:true,started:new Date().toISOString(),out:DIR,checks:{},steps:{}};
const save=()=>writeFileSync(DIR+'/rollback-drill.json',JSON.stringify(report,null,2));
const sh=(cmd,args,opts={})=>execFileSync(cmd,args,{encoding:'utf8',maxBuffer:64*1024*1024,...opts});
const compose=(...args)=>sh('docker',[...COMPOSE,...args]);
const composeText=(...args)=>{try{return compose(...args);}catch(error){return String(error.stdout||'')+String(error.stderr||'')+String(error.message||'');}};
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const sha256=path=>createHash('sha256').update(readFileSync(path)).digest('hex').toUpperCase();
async function waitUntil(fn,{timeout=180000,interval=500,label='condition'}={}){
 const deadline=Date.now()+timeout;let last;
 while(Date.now()<deadline){try{const v=await fn();if(v)return v;last=v;}catch(error){last=error.message;}await sleep(interval);}
 throw Error(`${label} 超时 last=${typeof last==='string'?last:JSON.stringify(last)}`);
}
async function health(base){const r=await fetch(base+'/health',{signal:AbortSignal.timeout(3000)});const b=await r.json();return {...b,httpStatus:r.status};}
function pgId(){return compose('ps','-q','postgres').trim().split(/\r?\n/)[0];}
function rabbitId(){return compose('ps','-q','rabbitmq').trim().split(/\r?\n/)[0];}
function redisId(){return compose('ps','-q','redis').trim().split(/\r?\n/)[0];}
const sql=(db,q,opts={})=>sh('docker',['exec',pgId(),'psql','-q','-U','freight','-d',db,'-v','ON_ERROR_STOP=1','-Atc',q],opts).trim();
const sqlJson=(db,q)=>JSON.parse(sql(db,q));
const redis=(...args)=>sh('docker',['exec','-e',`REDISCLI_AUTH=${env.S03_REDIS_PASSWORD}`,redisId(),'redis-cli','--no-auth-warning',...args]).trim();
function redisHash(){const out=redis('HGETALL','freight:{modelquota}');if(!out)return {};const lines=out.split(/\r?\n/);const map={};for(let i=0;i+1<lines.length;i+=2)map[lines[i]]=lines[i+1];return map;}
function queueInfo(){
 try{
  const out=sh('docker',['exec',rabbitId(),'rabbitmqctl','list_queues','-q','--formatter','json','name','messages_ready','messages_unacknowledged']);
  const rows=JSON.parse(out);return rows.find(r=>r.name==='freight.reconciliation.run.v1')||{name:'freight.reconciliation.run.v1',messages_ready:0,messages_unacknowledged:0};
 }catch{return {name:'freight.reconciliation.run.v1',messages_ready:null,messages_unacknowledged:null};}
}
function tableCounts(db){return sqlJson(db,`select json_build_object('users',(select count(*) from app_user),'tariffs',(select count(*) from tariff_version),'inputs',(select count(*) from parcel_input_revision),'runs',(select count(*) from audit_run),'outbox',(select count(*) from reconciliation_outbox),'dispatch',(select count(*) from reconciliation_dispatch),'events',(select count(*) from audit_event))`);}
function schemaHistory(db){return sqlJson(db,`select json_build_object('count',count(*),'maxVersion',max(version::int),'failed',count(*) filter(where not success),'last',(array_agg(version order by installed_rank desc))[1]) from flyway_schema_history`);}
function resetDb(db){sql('postgres',`select pg_terminate_backend(pid) from pg_stat_activity where datname='${db}' and pid<>pg_backend_pid()`);sql('postgres',`drop database if exists "${db}"`);sql('postgres',`create database "${db}" owner freight`);}

let browser=null;let baseline=null;const rollbackName='s04-rollback-db';
try{
 // Start isolated S03 Compose stack.
 report.steps.up=compose('up','-d').slice(-2000);
 const migrateId=compose('ps','-aq','migrate').trim().split(/\r?\n/)[0];
 assert.ok(migrateId);
 await waitUntil(()=>{const st=JSON.parse(sh('docker',['inspect',migrateId]))[0].State;if(st.Status==='exited'){assert.equal(st.ExitCode,0,'迁移服务必须成功退出');return true;}return false;},{timeout:180000,label:'migrate exit'});
 const [hA,hB]=await Promise.all([waitUntil(async()=>{const h=await health(BASE);return h.status==='healthy'&&h.database==='up'&&h.quota==='ready'?h:false;},{timeout:180000,label:'web health'}),waitUntil(async()=>{const h=await health(BASE2);return h.status==='healthy'&&h.database==='up'&&h.quota==='ready'?h:false;},{timeout:180000,label:'web2 health'})]);
 report.steps.initialHealth={a:hA,b:hB};
 assert.equal(sql('audit_s03','select max(version::int) from flyway_schema_history'),'49');
 assert.equal(sql('audit_s03',"select rolsuper or rolbypassrls or exists(select 1 from pg_class where relowner=r.oid) from pg_roles r where rolname='audit_s03_runtime'"),'f');

 // 1. DB backup + schema history + isolated restore.
 const dumpPath=DIR+'/audit_s03-v49.dump';
 sh('docker',['exec',pgId(),'pg_dump','-U','freight','-Fc','-d','audit_s03','-f','/tmp/s04-rollback.dump']);
 sh('docker',['cp',`${pgId()}:/tmp/s04-rollback.dump`,dumpPath]);
 const dumpSha=sha256(dumpPath);
 const beforeHistory=schemaHistory('audit_s03'),beforeCounts=tableCounts('audit_s03');
 resetDb('audit_s04_rollback_restore');
 sh('docker',['cp',dumpPath,`${pgId()}:/tmp/s04-rollback-restore.dump`]);
 const restoreCmd=`docker exec ${pgId()} pg_restore -U freight -d audit_s04_rollback_restore --exit-on-error /tmp/s04-rollback-restore.dump`;
 sh('docker',['exec',pgId(),'pg_restore','-U','freight','-d','audit_s04_rollback_restore','--exit-on-error','/tmp/s04-rollback-restore.dump']);
 const afterHistory=schemaHistory('audit_s04_rollback_restore'),afterCounts=tableCounts('audit_s04_rollback_restore');
 assert.equal(afterHistory.maxVersion,49);assert.equal(afterHistory.failed,0);assert.equal(afterHistory.count,beforeHistory.count);
 assert.deepEqual(afterCounts,beforeCounts);
 report.dbBackup={path:dumpPath,sha256:dumpSha,beforeHistory,afterHistory,beforeCounts,afterCounts,restoreCommand:restoreCmd,isolatedDatabase:'audit_s04_rollback_restore'};
 report.checks.dbBackupRestoreVerified=true;save();

 // 2. Shared Redis quota baseline, fail-closed degradation, recovery, and explicit local rollback.
 browser=await chromium.launch();
 const username='s04roll_'+randomUUID().slice(0,8),password=randomUUID();
 const seed=await registerAndLogin(browser,username,password,BASE);
 const contract='C-S04-ROLL';
 const tariff=await seed.post('/api/tariffs',{carrier:'CN',contract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'});
 for(const action of ['submit','approve','publish'])await seed.post('/api/tariffs/'+tariff.id+'/'+action);
 const imported=await seed.importInput({name:'S04 rollback input',contract,...(await import('./s02d-harness.mjs')).csv(5,'S04RB')});
 await seed.close();
 const quotaClient=await loginExisting(browser,username,password,BASE);
 const extractOnce=async client=>{const r=await client.page.request.post(client.base+'/api/extract',{headers:await client.csrf(),data:{raw_text:'S04 rollback quota synthetic'}});return {status:r.status(),text:(await r.text()).slice(0,180)};};
 const quotaBefore=redisHash();
 const e1=await extractOnce(quotaClient);assert.equal(e1.status,503,'无模型密钥应返回 503');
 const quotaAfter=redisHash();assert.ok(Number(quotaAfter.total||0)>Number(quotaBefore.total||0),'共享配额计数应递增');
 const quotaDay=sql('audit_s03',`select count(*) from audit_quota_day`);
 report.steps.sharedQuota={before:quotaBefore.total||'0',after:quotaAfter.total,auditQuotaDayRows:Number(quotaDay),extractStatus:e1.status};
 compose('stop','redis');await sleep(800);
 const degraded=await waitUntil(async()=>{const h=await health(BASE);return h.status==='healthy'&&h.database==='up'&&h.quota==='degraded'?h:false;},{timeout:20000,label:'quota degraded'});
 const down=await extractOnce(quotaClient);
 assert.notEqual(down.status,503,'配额故障不得静默进入模型配置');assert.ok(down.text.includes('模型配额服务暂不可用'));
 const down2=await loginExisting(browser,username,password,BASE2);
 const downB=await extractOnce(down2);assert.ok(downB.text.includes('模型配额服务暂不可用'));await down2.close();
 report.steps.redisFault={degradedHealth:degraded,status:down.status,body:down.text,statusB:downB.status,bodyB:downB.text};
 compose('start','redis');
 await waitUntil(async()=>{const h=await health(BASE);return h.quota==='ready'?h:false;},{timeout:30000,label:'quota recovered'});
 await waitUntil(async()=>{const h=await health(BASE2);return h.quota==='ready'?h:false;},{timeout:30000,label:'quota recovered b'});
 const quotaRecovered=redisHash();assert.equal(quotaRecovered.total,quotaAfter.total,'Redis AOF 应保留当日配额计数');
 report.steps.redisRecovery={total:quotaRecovered.total,dayRows:Number(sql('audit_s03',`select count(*) from audit_quota_day`))};
 report.checks.redisFailClosedAndRecovery=true;save();

 // 3. MQ -> DB mode rollback: stop worker, leave durable message in queue, stop web intake, process in DB mode.
 compose('stop','worker');
 await sleep(800);
 const recalc=await quotaClient.page.request.post(BASE+'/api/relations/'+imported.input+'/recalculate',{headers:await quotaClient.csrf()});
 assert.equal(recalc.status(),202,'提交复算应返回 202: '+await recalc.text());
 const runId=(await recalc.json()).runs[0];
 await waitUntil(async()=>{const s=sql('audit_s03',`select status from reconciliation_outbox where space='user:${username}' order by created_at desc limit 1`);const q=queueInfo();return s==='SENT'&&Number(q.messages_ready)>=1?true:false;},{timeout:60000,label:'outbox sent and queue ready'});
 const queueBeforeStop=queueInfo();
 const dbBeforeStop=sqlJson('audit_s03',`select json_build_object('run',r.status,'dispatch',coalesce(d.state,'NONE'),'outbox',coalesce(o.status,'NONE'),'leaseOwner',r.lease_owner,'leaseExpires',r.lease_expires_at) from audit_run r left join reconciliation_dispatch d on d.space=r.space and d.run_id=r.id left join reconciliation_outbox o on o.space=d.space and o.dispatch_id=d.id where r.id='${runId}'`);
 assert.equal(dbBeforeStop.run,'QUEUED');assert.ok(['READY','CLAIMED'].includes(dbBeforeStop.dispatch));assert.equal(dbBeforeStop.outbox,'SENT');
 compose('stop','web','web2');
 await sleep(800);
 const queueAfterStop=queueInfo();
 assert.equal(Number(queueAfterStop.messages_ready),Number(queueBeforeStop.messages_ready),'停止 web 不得清空队列');
 report.steps.mqRollback={run:runId,queueBeforeStop,queueAfterStop,dbBeforeStop};
 sh('docker',['rm','-f',rollbackName],{stdio:'ignore'});
 const runOut=composeText('run','-d','--no-deps','--service-ports','--name',rollbackName,
  '-e','RECONCILIATION_MODE=db','-e','RECONCILIATION_PUBLISHER_ENABLED=false','-e','RECONCILIATION_CONSUMER_ENABLED=false',
  '-e','MODEL_QUOTA_MODE=local','-e','MODEL_QUOTA_KEY_SECRET=','-e','AUDIT_ROLE=all','-e','PORT=8086','web');
 report.steps.dbModeRun=runOut.slice(-500);
 const dbHealth=await waitUntil(async()=>{const h=await health(BASE);return h.status==='healthy'&&h.database==='up'&&h.mode==='db'&&h.quota==='local'&&h.role==='all'?h:false;},{timeout:120000,label:'db mode rollback health'});
 await waitUntil(()=>sql('audit_s03',`select status from audit_run where id='${runId}'`)==='COMPLETED',{timeout:120000,label:'db mode completes persisted run'});
 const queueAfterDb=queueInfo();const dbAfter=sqlJson('audit_s03',`select json_build_object('run',status,'dispatch',(select state from reconciliation_dispatch where space='user:${username}' and run_id='${runId}'),'outbox',(select status from reconciliation_outbox where space='user:${username}' and run_id='${runId}' limit 1)) from audit_run where id='${runId}'`);
 assert.ok(Number(queueAfterDb.messages_ready)>=Number(queueAfterStop.messages_ready),'DB 模式回退不得清理原 Rabbit 队列');
 assert.equal(dbAfter.run,'COMPLETED');
 const localQuotaClient=await loginExisting(browser,username,password,BASE);
 const localExtract=await extractOnce(localQuotaClient);assert.equal(localExtract.status,503);assert.ok(!localExtract.text.includes('模型配额服务暂不可用'),'显式 local 回退应回到模型配置错误而非配额错误');
 const redisAfterLocal=redisHash();assert.equal(redisAfterLocal.total,quotaRecovered.total,'显式 local 模式不得改动共享配额计数');
 await localQuotaClient.close();await quotaClient.close();
 report.steps.dbModeResult={dbHealth,dbAfter,queueAfterDb,localExtractStatus:localExtract.status,localExtractBody:localExtract.text,redisAfterLocal:redisAfterLocal.total};
 report.checks.mqDbModeRollbackWithoutQueuePurge=true;report.checks.explicitLocalQuotaRollback=true;save();
 sh('docker',['rm','-f',rollbackName],{stdio:'ignore'});

 // 4. App-version rollback: previous S01-C (MyBatis) JAR against isolated restored V34 backup.
 const v34Dump=OUT+'/db/v34-synthetic.dump';
 assert.ok(existsSync(v34Dump),'缺少 V34 合成备份');
 const previewPg='audit-r4-preview-pg';
 const pSql=(q,opts={})=>sh('docker',['exec',previewPg,'psql','-q','-U','freight','-d','postgres','-v','ON_ERROR_STOP=1','-Atc',q],opts).trim();
 pSql(`select pg_terminate_backend(pid) from pg_stat_activity where datname='audit_s04_rollback_v34' and pid<>pg_backend_pid()`);
 pSql(`drop database if exists audit_s04_rollback_v34`);pSql(`create database audit_s04_rollback_v34 owner freight`);
 sh('docker',['cp',v34Dump,`${previewPg}:/tmp/s04-rollback-v34.dump`]);
 sh('docker',['exec',previewPg,'pg_restore','-U','freight','-d','audit_s04_rollback_v34','--exit-on-error','/tmp/s04-rollback-v34.dump']);
 const mig=JSON.parse(readFileSync('work/s04/migration-secrets.json','utf8'));
 const baselineJar='work/tech-upgrade/S02-A/baseline-S01.jar';
 const startBaseline=async(db,role,rolePassword,port,logPath)=>{
  const props={
   'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${port===8095&&db==='audit_s04_rollback_v34'?55441:55443}/${db}?reWriteBatchedInserts=true`,
   'spring.datasource.username':role,'spring.datasource.password':rolePassword,
   'spring.flyway.enabled':false,'spring.batch.jdbc.initialize-schema':'never',
   'audit.model-key':'','audit.admin-password':'','audit.runtime-password':'',
   'audit.schedule.enabled':false,'audit.recover-on-startup':false,
   'server.port':port,'server.address':'127.0.0.1','management.tracing.export.otlp.enabled':false
  };
  const fd=openSync(logPath,'w');
  const child=spawn('java',['-Xmx2g','-jar',baselineJar],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],windowsHide:true});
  closeSync(fd);
  const base=`http://127.0.0.1:${port}`;
  for(let i=0;i<120;i++){
   if(child.exitCode!==null)throw Error('基线应用退出 code='+child.exitCode+' log='+logPath);
   try{const r=await fetch(base+'/health');if(r.status===200)break;}catch{}
   await sleep(500);
   if(i===119)throw Error('基线应用健康检查超时');
  }
  return {child,base};
 };
 const v34App=await startBaseline('audit_s04_rollback_v34','audit_s04_v34_src_rt',mig.v34SourceRuntime,8095,DIR+'/baseline-v34.log');
 try{
  const v34Health=await health(v34App.base);
  const v34Client=await loginExisting(browser,'admin',mig.secrets.admin,v34App.base);
  const rel=await v34Client.get('/api/relations');const tar=await v34Client.get('/api/tariffs');
  assert.equal(rel.status,200);assert.equal(tar.status,200);
  await v34Client.close();
  report.steps.appRollbackV34={health:v34Health,relationsStatus:rel.status,tariffsStatus:tar.status,jarSha256:sha256(baselineJar)};
  report.checks.previousAppOnRestoredV34Backup=true;
 }finally{v34App.child.kill('SIGKILL');await sleep(500);}
 // Optional compatibility probe on additive V49 schema (does not replace restore-based rollback).
 let v49Compat;
 try{
  const v49App=await startBaseline('audit_s03','audit_s03_runtime',env.S03_RUNTIME_PASSWORD,8095,DIR+'/baseline-v49.log');
  try{
   const h=await health(v49App.base);
   const c=await loginExisting(browser,'admin',env.S03_ADMIN_PASSWORD,v49App.base);
   const rel=await c.get('/api/relations');await c.close();
   v49Compat={status:'PASSED',health:h,relationsStatus:rel.status};
  }finally{v49App.child.kill('SIGKILL');await sleep(500);}
 }catch(error){v49Compat={status:'FAILED',error:error.message};}
 report.steps.appRollbackV49Probe=v49Compat;
 report.checks.rollbackUsesIsolatedBackup=true;
 report.passed=true;report.finished=new Date().toISOString();save();
 console.log(JSON.stringify({out:DIR,passed:true,checks:report.checks,dbBackup:report.dbBackup,steps:report.steps},null,2));
}catch(error){
 report.passed=false;report.error=error.stack||String(error);save();console.error('S04 ROLLBACK DRILL FAILED:',error.stack||error);process.exitCode=1;
}finally{
 try{if(browser)await browser.close();}catch{}
 try{sh('docker',['rm','-f',rollbackName],{stdio:'ignore'});}catch{}
 try{if(baseline&&baseline.exitCode===null)baseline.kill('SIGKILL');}catch{}
 try{report.steps.finalPs=composeText('ps');report.steps.down=composeText('down');}catch{}
 const volumes=sh('docker',['volume','ls','--format','{{.Name}}']).split(/\r?\n/).filter(v=>v.startsWith('freight-audit-s03_'));
 report.retainedVolumes=volumes;report.checks.volumesRetained=volumes.includes('freight-audit-s03_s03-pg-data')&&volumes.includes('freight-audit-s03_s03-rabbit-data')&&volumes.includes('freight-audit-s03_s03-redis-data');
 save();
}
