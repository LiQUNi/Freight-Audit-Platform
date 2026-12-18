// S02-D real multi-process failure/recovery acceptance. Uses isolated PG/Rabbit only.
import {
 Cluster,ensureIsolated,bootstrap,ensureBrokerManagement,registerAndLogin,loginExisting,csv,sql,sqlJson,
 snapshot,queueInfo,exchangePublish,dlqPeek,waitUntil,sleep,readSecrets,BASE,docker,APP_JAR,
 BROKER_CONTAINER,DB_CONTAINER
} from './s02d-harness.mjs';
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {mkdirSync,writeFileSync,copyFileSync,existsSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import assert from 'node:assert/strict';

const selected=(process.env.S02D_SCENARIOS||'').split(',').map(v=>v.trim()).filter(Boolean);
const outputRoot=`reports/tech-upgrade/S02-D/${new Date().toISOString().replace(/[-:.TZ]/g,'').slice(0,14)}/cluster`;
mkdirSync(outputRoot,{recursive:true});
const results=[];
const activeRuns=()=>Number(sql("select count(*) from audit_run where input_revision_id is not null and status in ('QUEUED','RUNNING')"));
async function freshClient(browser,prefix){
 const username='s02d_'+prefix.toLowerCase()+'_'+randomUUID().slice(0,8),password=randomUUID();
 const client=await registerAndLogin(browser,username,password);
 const contractName='C-S02D-'+prefix;
 const addContract=name=>{
  const terms={carrier:'CN',contract:name,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
   from:'2026-10-01',through:'2026-10-31',divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,
   firstCents:5600,stepCents:400,remoteAuthorized:true,remoteCondition:'remote list confirmed in shipment facts',
   remoteFeeCents:1200,peakBps:800,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
  sql(`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
   values(gen_random_uuid(),'user:${username}','CN','${name}',date '2026-10-01',date '2026-10-31',5000,
   '${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`);
  return name;
 };
 addContract(contractName);
 return {client,username,password,contract:contractName,addContract};
}
async function prepareInput(browser,prefix,rows=1200){
 const c=await freshClient(browser,prefix);
 const data=csv(rows,prefix.toUpperCase().replace(/[^A-Z0-9]/g,'').slice(0,4)||'CN');
 const imported=await c.client.importInput({name:'S02D '+prefix+' input',...data,contract:c.contract});
 return {...c,input:imported.input,importRun:imported.run,data,rows};
}
async function resetQueue(){
 try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','purge_queue','freight.reconciliation.run.v1');}catch{}
 await waitUntil(()=>{const q=queueInfo();return Number(q.messages_ready)===0&&Number(q.messages_unacknowledged)===0;},{timeout:15000,interval:250,label:'队列清空'}).catch(()=>{});
}
async function saveScenario(name,fn,browser){
 const out=`${outputRoot}/${name}`;mkdirSync(out,{recursive:true});
 const report={scenario:name,started:new Date().toISOString(),steps:[],before:{},after:{},checks:{}};
 const cluster=new Cluster();
 const started=Date.now();
 try{
  await resetQueue();
  await fn({cluster,report,out,browser});
  report.passed=true;
 }catch(error){
  report.passed=false;report.error=error.message;report.stack=error.stack;
  throw error;
 }finally{
  report.durationMs=Date.now()-started;report.finished=new Date().toISOString();
  for(const child of cluster.children){
   if(existsSync(child.logFile)){
    try{copyFileSync(child.logFile,`${out}/${child.label}-${child.pid}.log`);}catch{}
   }
  }
  await cluster.stopAll();
  writeFileSync(`${out}/result.json`,JSON.stringify(report,null,2));
  results.push({scenario:name,passed:report.passed,durationMs:report.durationMs,error:report.error,out});
  if(report.passed){
   await waitUntil(()=>activeRuns()===0,{timeout:30000,interval:300,label:`${name} 结束后无在途复算`}).catch(()=>{});
  }
 }
}
function logHas(child,text){return readFileSync(child.logFile,'utf8').includes(text);}
function assertNoHttp(pid){
 const listening=Number(execFileSyncPowershell(`@(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue|Where-Object {$_.OwningProcess -eq ${pid}}).Count`));
 assert.equal(listening,0,'worker 不得监听 HTTP 端口');
}
function execFileSyncPowershell(command){return execFileSync('powershell',['-NoProfile','-Command',command],{encoding:'utf8'}).trim();}

const scenarios={};
scenarios['role-isolation']=async({cluster,report,out,browser})=>{
 const legacyRun=sql(`with d as (insert into dataset(id,space,name,kind,sha256,body,created_by)
  values(gen_random_uuid(),'user:legacy_${randomUUID().slice(0,6)}','legacy-s02d','SAMPLE',md5(random()::text)||md5(random()::text),'{}'::jsonb,'owner') returning id,space)
  insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date)
  select gen_random_uuid(),d.space,d.id,'STARTING','RULES-V1',date '2026-01-01' from d returning id`);
 const adminHashBefore=sql("select password_hash from app_user where username='admin'");
 const s=readSecrets();
 // Deliberately misconfigured worker (owner DB + allow-owner + admin password + recovery/schedule on)
 // must still not seed, recover legacy batches, start HTTP, or enable model calls.
 const worker=await cluster.startWorker({
  'spring.datasource.username':'freight','spring.datasource.password':s.ownerPassword,
  'audit.database-allow-owner':true,'audit.admin-password':'worker-seed-forbidden',
  'audit.recover-on-startup':true,'audit.schedule.enabled':true,'audit.reconciliation.mode':'rabbit'
 },'worker-misconfigured');
 await sleep(2500);
 assert.equal(worker.exited,false,'worker 应保持运行');
 const workerLog=readFileSync(worker.logFile,'utf8');
 assert(!workerLog.includes('Tomcat started')&&!workerLog.includes('Starting Servlet engine'),'worker 不得启动 Web 容器');
 assert(workerLog.includes('Created new connection'),'worker 应作为 Rabbit consumer 连接');
 assert.equal(sql("select password_hash from app_user where username='admin'"),adminHashBefore,'worker 不得执行用户 seed');
 assert.equal(sql(`select status from audit_run where id='${legacyRun}'`),'STARTING','worker 不得执行 AuditBatch 启动恢复');
 report.checks.workerNoHttp=true;report.checks.workerNoSeed=true;report.checks.workerNoBatchRecovery=true;
 await cluster.kill(worker);
 const web=await cluster.startWeb({'audit.recover-on-startup':true});
 assert.equal(sql(`select status from audit_run where id='${legacyRun}'`),'FAILED','web 角色执行 AuditBatch 启动恢复');
 const health=await (await fetch(BASE+'/health')).json();
 assert.equal(health.role,'web');assert.equal(health.mode,'rabbit');assert.equal(health.database,'up');
 assert(health.scheduling==='ready'||health.scheduling==='degraded');
 report.after.health=health;report.checks.webRecovery=true;report.checks.webHealthRole=true;
 report.steps.push('worker 仅消费与恢复；web 承担 HTTP/文档任务/恢复与发布');
};
scenarios['commit-before-publish']=async({cluster,report,out,browser})=>{
 let web=await cluster.startWeb();
 await cluster.startWorker({},'worker');
 const p=await prepareInput(browser,'B1',5);
 const baseline=snapshot(p.importRun);
 await cluster.kill(web);
 web=await cluster.startWeb({'audit.reconciliation.publisher-enabled':false});
 await p.client.login();
 const run=await p.client.recalculate(p.input);
 await waitUntil(()=>{const s=snapshot(run);return s.outboxStatus==='PENDING'&&s.dispatchState==='READY';},{timeout:20000,label:'outbox PENDING'});
 const before=snapshot(run);report.before=before;
 await cluster.kill(web);
 assert(web.exited,'web 应在事务提交后、发布前被杀死');
 assert.equal(snapshot(run).outboxStatus,'PENDING','杀死 web 后事件仍持久化待发布');
 web=await cluster.startWeb();
 await waitUntil(()=>snapshot(run).status==='COMPLETED'&&snapshot(run).outboxStatus==='SENT',{timeout:60000,label:'恢复发布并完成'});
 const after=snapshot(run);report.after=after;
 assert.equal(after.eventId,before.eventId,'恢复必须复用同一事件ID');
 assert.equal(after.assessments,5);assert.equal(after.distinctCharges,5);
 assert.equal(after.digest,baseline.digest,'重算摘要与导入发布一致');
 assert.equal(after.dispatchAttempts,1);assert.equal(after.outboxStatus,'SENT');
 report.checks.sameEventId=true;report.checks.singleExecution=true;
 report.steps.push('202 后杀死 web，重启后同一事件被投递一次且只完成一次');
};
scenarios['confirm-before-sent']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb({'audit.failpoint':'HALT_AFTER_CONFIRM_BEFORE_SENT'});
 await cluster.startWorker({},'worker');
 const c=await freshClient(browser,'B2');
 const data=csv(5,'B2');
 const multipart={name:'S02D B2 input',carrier:'CN',contract:c.contract,warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(data.warehouse)},bills:{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(data.bills)}};
 let response=await c.client.page.request.post(BASE+'/api/relations/preview',{headers:await c.client.csrf(),multipart});
 assert.equal(response.status(),200,await response.text());
 const preview=await response.json();
 response=await c.client.page.request.post(BASE+'/api/relations/import',{headers:await c.client.csrf(),multipart:{...multipart,confirmation:preview.hash}});
 assert.equal(response.status(),202,await response.text());
 const imported=await response.json();const run=imported.run;
 await waitUntil(()=>web.exited,{timeout:30000,interval:200,label:'web 在 confirm 后 SENT 前退出'});
 const mid=snapshot(run);report.before=mid;
 assert.equal(mid.outboxStatus,'SENDING','broker 已确认但 SENT 未写入');
 assert.notEqual(web.exitCode,0,'故障点必须真实终止进程');
 // Worker completes from delivered message; restart publisher to retry same event id.
 await waitUntil(()=>snapshot(run).status==='COMPLETED',{timeout:30000,label:'worker 完成'});
 const web2=await cluster.startWeb();
 await waitUntil(()=>snapshot(run).outboxStatus==='SENT',{timeout:60000,label:'发布者租约到期后重投同事件'});
 const after=snapshot(run);report.after=after;
 assert.equal(after.eventId,mid.eventId);assert.equal(after.assessments,5);assert.equal(after.distinctCharges,5);
 assert.equal(after.dispatchAttempts,1);assert.equal(after.outboxStatus,'SENT');
 report.checks.sameEventRedelivery=true;report.checks.singleExecution=true;
 report.steps.push('confirm 后 SENT 前 kill，重启复用同 event_id，重复投递幂等');
};
scenarios['complete-before-ack']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 const worker1=await cluster.startWorker({'audit.failpoint':'HALT_AFTER_COMPLETE_BEFORE_ACK'},'worker-kill');
 const c=await freshClient(browser,'C1');
 const data=csv(5,'C1');
 const multipart={name:'S02D C1 input',carrier:'CN',contract:c.contract,warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(data.warehouse)},bills:{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(data.bills)}};
 let response=await c.client.page.request.post(BASE+'/api/relations/preview',{headers:await c.client.csrf(),multipart});
 assert.equal(response.status(),200,await response.text());const preview=await response.json();
 response=await c.client.page.request.post(BASE+'/api/relations/import',{headers:await c.client.csrf(),multipart:{...multipart,confirmation:preview.hash}});
 assert.equal(response.status(),202,await response.text());const imported=await response.json();const run=imported.run;
 await waitUntil(()=>worker1.exited,{timeout:30000,interval:200,label:'完成事务后 ACK 前 kill worker'});
 const mid=snapshot(run);report.before=mid;
 assert.equal(mid.status,'COMPLETED');assert.equal(mid.dispatchState,'DONE');assert.equal(mid.dispatchAttempts,1);
 assert.equal(mid.assessments,5);
 await waitUntil(()=>Number(queueInfo().messages_ready)>=1,{timeout:15000,label:'未 ACK 消息重新入队'});
 const worker2=await cluster.startWorker({},'worker-redeliver');
 await waitUntil(()=>{const q=queueInfo();return Number(q.messages_ready)===0&&Number(q.messages_unacknowledged)===0;},{timeout:30000,label:'重复投递被确认'});
 const after=snapshot(run);report.after=after;
 assert.equal(after.digest,mid.digest);assert.equal(after.assessments,5);assert.equal(after.dispatchAttempts,1);
 assert.equal(logHas(worker2,'复算执行活跃'),false,'重复消息不得再次执行');
 report.checks.redeliveryNoop=true;
 report.steps.push('完成事务提交后 ACK 前 kill，broker 重投由第二 worker 幂等确认');
};
scenarios['active-lease-not-stolen']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 const worker1=await cluster.startWorker({'audit.failpoint':'HOLD_IN_CHUNK','audit.failpoint-hold-ms':6000,'audit.reconciliation.lease-seconds':30},'worker-hold');
 const p=await prepareInput(browser,'D1',1200);
 const run=await p.client.recalculate(p.input);
 const claimed=await waitUntil(()=>{const s=snapshot(run);return s.status==='RUNNING'&&s.leaseOwner?s:false;},{timeout:20000,interval:100,label:'worker1 持有效租约'});
 report.before=claimed;
 const msg={eventId:claimed.eventId,dispatchId:claimed.dispatchId,runId:run,generation:claimed.generation,schemaVersion:1};
 const publishResult=exchangePublish(msg);report.duplicatePublish=publishResult;
 const worker2=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-contender');
 await p.client.waitRun(run,{timeout:60000});
 const after=snapshot(run);report.after=after;
 assert.equal(publishResult.routed,true);
 assert.equal(after.dispatchAttempts,1,'有效租约期间不得被第二 worker 抢占');
 assert.equal(after.token,claimed.token,'fencing token 不得变化');
 assert.equal(after.assessments,1200);assert.equal(after.distinctCharges,1200);
 assert.equal(logHas(worker2,'复算执行活跃'),false,'第二 worker 不得执行');
 report.checks.leaseProtected=true;
 report.steps.push('两 worker 同时收到同事件，有效租约与执行权唯一');
};
scenarios['lease-expiry-old-token']=async({cluster,report,out,browser})=>{
 let web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'E1',1200);
 const baseline=snapshot(p.importRun);
 await cluster.kill(worker);
 worker=await cluster.startWorker({'audit.failpoint':'HOLD_IN_CHUNK','audit.failpoint-hold-ms':9000,'audit.reconciliation.lease-seconds':3},'worker-old');
 const run=await p.client.recalculate(p.input);
 const claimed=await waitUntil(()=>{const s=snapshot(run);return s.status==='RUNNING'&&s.leaseOwner?s:false;},{timeout:15000,interval:100,label:'旧执行者持租约'});
 report.before=claimed;
 // Old worker's lease (3s) expires during its hold; its chunk commit is fenced.
 await waitUntil(()=>logHas(worker,'执行权已失效'),{timeout:25000,interval:200,label:'旧执行者写入被 fencing 拒绝'});
 const fenced=snapshot(run);report.fenced=fenced;
 assert.equal(fenced.token,claimed.token,'旧执行者未获得新执行权');
 assert.equal(fenced.assessments,0,'旧执行者不得写入任何收费结果');
 assert.equal(fenced.status,'RUNNING');
 await cluster.kill(worker);
 const worker2=await cluster.startWorker({'audit.reconciliation.lease-seconds':3},'worker-takeover');
 await p.client.waitRun(run,{timeout:90000});
 const after=snapshot(run);report.after=after;
 assert(after.token>claimed.token,'接管者应提升 fencing token');
 assert.equal(after.assessments,1200);assert.equal(after.distinctCharges,1200);
 assert.equal(after.digest,baseline.digest);
 const oldLog=readFileSync(worker.logFile,'utf8');
 assert(oldLog.includes('执行权已失效')||oldLog.includes('执行权已被其他执行者接管'),'旧执行者写入必须被 fencing 拒绝');
 assert.equal(after.publishedInput,run,'新执行者发布完整结果');
 assert.equal(logHas(worker2,'复算执行活跃'),true,'接管者执行复算');
 report.checks.oldTokenRejected=true;report.checks.singleResult=true;
 report.steps.push('租约过期后旧 token 写入被拒绝且无结果，第二 worker 接管并发布完整结果');
};
scenarios['mid-chunk-kill']=async({cluster,report,out,browser})=>{
 let web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'F1',1200);
 const baseline=snapshot(p.importRun);
 await cluster.kill(worker);
 worker=await cluster.startWorker({'audit.failpoint':'HALT_MID_CHUNK','audit.reconciliation.lease-seconds':3},'worker-kill');
 const run=await p.client.recalculate(p.input);
 await waitUntil(()=>worker.exited,{timeout:30000,interval:150,label:'chunk 写入中 kill'});
 const before=snapshot(run);report.before=before;
 assert.equal(before.status,'RUNNING');assert.equal(before.offset,0,'未提交的 chunk 必须回滚');
 assert.equal(before.assessments,0,'chunk 中途崩溃不得留下部分收费结果');
 assert.equal(before.publishedInput,p.importRun,'发布指针不得改变');
 await waitUntil(()=>sql(`select (r.lease_expires_at<clock_timestamp()) and coalesce((select max(d.claim_until) from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id and d.generation=(select max(x.generation) from reconciliation_dispatch x where x.space=r.space and x.run_id=r.id)),'-infinity'::timestamptz)<clock_timestamp() from audit_run r where r.id='${run}'`)==='t',{timeout:20000,interval:200,label:'过期租约可恢复'});
 const worker2=await cluster.startWorker({'audit.reconciliation.lease-seconds':3,'audit.recover-on-startup':true},'worker-recover');
 await p.client.waitRun(run,{timeout:90000});
 const after=snapshot(run);report.after=after;
 assert.equal(after.offset,1200);assert.equal(after.assessments,1200);assert.equal(after.distinctCharges,1200);
 assert.equal(after.digest,baseline.digest);assert.equal(after.dispatchState,'DONE');
 assert.equal(after.publishedInput,run);
 report.checks.rollback=true;report.checks.recovered=true;
 report.steps.push('chunk 事务写入中崩溃回滚，过期后由第二 worker 从头完成且无重复');
};
scenarios['after-chunk2-kill']=async({cluster,report,out,browser})=>{
 let web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'F2',1200);
 const baseline=snapshot(p.importRun);
 await cluster.kill(worker);
 worker=await cluster.startWorker({'audit.failpoint':'HALT_AFTER_CHUNK_2','audit.reconciliation.lease-seconds':3},'worker-kill');
 const run=await p.client.recalculate(p.input);
 await waitUntil(()=>worker.exited,{timeout:30000,interval:150,label:'第2块提交后 kill'});
 const before=snapshot(run);report.before=before;
 assert.equal(before.offset,1000,'应保留前两个 500 票检查点');
 assert.equal(before.assessments,1000);assert.equal(before.status,'RUNNING');
 assert.equal(before.publishedInput,p.importRun,'未完成前不得发布半批结果');
 await waitUntil(()=>sql(`select (r.lease_expires_at<clock_timestamp()) and coalesce((select max(d.claim_until) from reconciliation_dispatch d where d.space=r.space and d.run_id=r.id and d.generation=(select max(x.generation) from reconciliation_dispatch x where x.space=r.space and x.run_id=r.id)),'-infinity'::timestamptz)<clock_timestamp() from audit_run r where r.id='${run}'`)==='t',{timeout:20000,interval:200,label:'过期租约可恢复'});
 const worker2=await cluster.startWorker({'audit.reconciliation.lease-seconds':3,'audit.recover-on-startup':true},'worker-recover');
 await p.client.waitRun(run,{timeout:90000});
 const after=snapshot(run);report.after=after;
 assert.equal(after.offset,1200);assert.equal(after.assessments,1200);assert.equal(after.distinctCharges,1200);
 assert.equal(after.digest,baseline.digest);assert.equal(after.publishedInput,run);
 report.checks.checkpointResume=true;report.checks.noDuplicates=true;
 report.steps.push('1200票第2块提交后 kill，续算仅处理剩余200票且结果无重复');
};
scenarios['cancel-final-publish-race']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'H1',1200);
 await cluster.kill(worker);
 worker=await cluster.startWorker({'audit.failpoint':'HOLD_BEFORE_FINAL_PUBLISH','audit.failpoint-hold-ms':8000,'audit.reconciliation.lease-seconds':30},'worker-hold');
 const run=await p.client.recalculate(p.input);
 const before=await waitUntil(()=>{const s=snapshot(run);return s.offset===1200&&s.status==='RUNNING'?s:false;},{timeout:30000,interval:100,label:'全部块已提交等待最终发布'});
 report.before=before;
 const cancelled=await p.client.post('/api/relations/runs/'+run+'/cancel',undefined,200);
 report.cancelResponse=cancelled;
 await p.client.waitRun(run,{timeout:30000,expect:'CANCELLED'});
 const after=snapshot(run);report.after=after;
 assert.equal(after.publishedInput,p.importRun,'取消后不得发布半批结果');
 assert.equal(sql(`select statistics is null from audit_run where id='${run}'`),'t','取消批次不得写入完成统计');
 report.checks.cancelWins=true;
 report.steps.push('最终发布事务前收到取消请求，仅确认取消且不发布半批结果');
};
scenarios['revoke-mid-execution']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'I1',1200);
 const baseline=snapshot(p.importRun);
 await cluster.kill(worker);
 worker=await cluster.startWorker({'audit.failpoint':'HOLD_IN_CHUNK','audit.failpoint-hold-ms':5000,'audit.reconciliation.lease-seconds':30},'worker-hold');
 const run=await p.client.recalculate(p.input);
 await waitUntil(()=>{const s=snapshot(run);return s.status==='RUNNING'&&s.leaseOwner;},{timeout:15000,interval:100,label:'执行中'});
 sql(`update app_user set enabled=false where username='${p.username}'`);
 try{
  await waitUntil(()=>sql(`select status from audit_run where id='${run}'`)==='FAILED',{timeout:30000,interval:200,label:'撤权后批次失败'});
  const failed=snapshot(run);report.before=failed;
  assert.equal(failed.assessments,0,'撤权后不得写入收费结果');
  assert.equal(failed.publishedInput,p.importRun);
  assert.match(String(sql(`select error from audit_run where id='${run}'`)),/AUTHORIZATION_REVOKED/);
  assert.equal(failed.dispatchState,'DEAD');
  sql(`update app_user set enabled=true where username='${p.username}'`);
  await cluster.kill(worker);
  const worker2=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-resume');
  await p.client.login();
  const resumed=await p.client.post('/api/relations/runs/'+run+'/resume',undefined,202);
  report.resumeResponse=resumed;
  await p.client.waitRun(run,{timeout:90000});
  const after=snapshot(run);report.after=after;
  assert(after.generation>failed.generation,'授权恢复生成新调度代次');
  assert.equal(after.assessments,1200);assert.equal(after.digest,baseline.digest);
  report.checks.revokedMidway=true;report.checks.authorizedResume=true;
  report.steps.push('执行中途撤权失败且无结果；恢复授权后手工继续从检查点完成');
 }finally{sql(`update app_user set enabled=true where username='${p.username}'`);}
};
scenarios['broker-restart-persist']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'G1',1200);
 const baseline=snapshot(p.importRun);
 await cluster.kill(worker);
 const run=await p.client.recalculate(p.input);
 const sent=await waitUntil(()=>{const s=snapshot(run);const q=queueInfo();return s.outboxStatus==='SENT'&&Number(q.messages_ready)>=1?s:false;},{timeout:20000,interval:200,label:'消息持久入队'});
 report.before=sent;report.queueBeforeRestart=queueInfo();
 docker('restart',BROKER_CONTAINER);
 for(let i=0;i<60;i++){try{docker('exec',BROKER_CONTAINER,'rabbitmq-diagnostics','-q','check_running');break;}catch{await sleep(500);}}
 await sleep(1000);
 report.queueAfterRestart=queueInfo();
 assert(Number(report.queueAfterRestart.messages_ready)>=1,'持久卷重启后消息仍在队列');
 const worker2=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-after-restart');
 await p.client.waitRun(run,{timeout:90000});
 const after=snapshot(run);report.after=after;
 assert.equal(after.eventId,sent.eventId);assert.equal(after.assessments,1200);assert.equal(after.digest,baseline.digest);
 report.checks.messageSurvivesRestart=true;
 report.steps.push('broker 持久卷重启后未消费消息保留并由新 worker 完成');
 // Broker down: web stays queryable, scheduling degraded; queued task completes after broker returns.
 docker('stop',BROKER_CONTAINER);
 try{
  const run2=await p.client.recalculate(p.input);
  const degraded=await waitUntil(async()=>{const h=await (await fetch(BASE+'/health')).json();return h.scheduling==='degraded'?h:false;},{timeout:20000,interval:300,label:'调度 degraded'});
  report.degradedHealth=degraded;
  const detail=await p.client.page.request.get(BASE+'/api/relations/'+p.input+'?offset=0&limit=1');
  assert.equal(detail.status(),200,'broker 断开时 web 业务查询仍可用');
  report.duringBrokerOutageQuery=200;
  assert.equal(snapshot(run2).outboxStatus,'PENDING','broker 断开时事件持久待发');
  docker('start',BROKER_CONTAINER);
  for(let i=0;i<60;i++){try{docker('exec',BROKER_CONTAINER,'rabbitmq-diagnostics','-q','check_running');break;}catch{await sleep(500);}}
  await p.client.waitRun(run2,{timeout:90000});
  const recovered=await waitUntil(async()=>{const h=await (await fetch(BASE+'/health')).json();return h.scheduling==='ready'?h:false;},{timeout:30000,interval:500,label:'调度恢复 ready'});
  report.recoveredHealth=recovered;
  report.checks.webQueryableDuringBrokerOutage=true;report.checks.brokerRecovery=true;
  report.steps.push('broker 断开期间 web 查询可用且调度 degraded，恢复后自动投递完成');
 }finally{
  try{docker('start',BROKER_CONTAINER);}catch{}
 }
};
scenarios['db-pause-recovery']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 let worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'G2',1200);
 const baseline=snapshot(p.importRun);
 await cluster.kill(worker);
 worker=await cluster.startWorker({'audit.failpoint':'HOLD_IN_CHUNK','audit.failpoint-hold-ms':7000,'audit.reconciliation.lease-seconds':30},'worker-hold');
 const run=await p.client.recalculate(p.input);
 await waitUntil(()=>{const s=snapshot(run);return s.status==='RUNNING'&&s.leaseOwner;},{timeout:15000,interval:100,label:'执行中'});
 docker('pause',DB_CONTAINER);
 const pausedAt=Date.now();
 try{
  const response=await fetch(BASE+'/health',{signal:AbortSignal.timeout(12000)});
  const body=await response.json();
  report.dbPauseHealth={status:response.status,body,elapsedMs:Date.now()-pausedAt};
  assert.equal(response.status,503,'核心数据库不可用返回 503');
  assert.equal(body.database,'down');assert.equal(body.scheduling,'unknown');
  await sleep(2000);
 }finally{docker('unpause',DB_CONTAINER);}
 const healthy=await waitUntil(async()=>{const r=await fetch(BASE+'/health');const b=await r.json();return r.status===200&&b.database==='up'?b:false;},{timeout:20000,interval:500,label:'数据库恢复健康'});
 report.recoveredHealth=healthy;
 await p.client.waitRun(run,{timeout:90000});
 const after=snapshot(run);report.after=after;
 assert.equal(after.assessments,1200);assert.equal(after.digest,baseline.digest);assert.equal(after.distinctCharges,1200);
 report.checks.dbPauseDistinguished=true;report.checks.resumedAfterPause=true;
 report.steps.push('数据库暂停期间健康 503 区分核心故障，恢复后任务完成且无重复');
};
scenarios['consumer-timeout']=async({cluster,report,out,browser})=>{
 // Use a dedicated short consumer timeout on the isolated queue, then restore.
 try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','delete_queue','freight.reconciliation.run.v1');}catch{}
 const web=await cluster.startWeb({'audit.reconciliation.consumer-timeout-ms':4000});
 const prep=await cluster.startWorker({'audit.reconciliation.consumer-timeout-ms':4000,'audit.reconciliation.lease-seconds':30},'worker-prep');
 const p=await prepareInput(browser,'G3',5);
 await cluster.kill(prep);
 const worker=await cluster.startWorker({'audit.reconciliation.consumer-timeout-ms':4000,'audit.failpoint':'HOLD_IN_CHUNK','audit.failpoint-hold-ms':9000,'audit.reconciliation.lease-seconds':30},'worker-timeout');
 const since=new Date(Date.now()-2000).toISOString();
 const run=await p.client.recalculate(p.input);
 await sleep(12000);
 const brokerLogs=execFileSync('docker',['logs','--since',since,BROKER_CONTAINER],{encoding:'utf8',stdio:['ignore','pipe','pipe']}).toString();
 report.brokerTimeoutObserved=/consumer_timeout|consumer timeout|timed out/i.test(brokerLogs);
 const worker2=await cluster.startWorker({'audit.reconciliation.consumer-timeout-ms':4000,'audit.reconciliation.lease-seconds':30},'worker-after-timeout');
 await p.client.waitRun(run,{timeout:90000});
 const after=snapshot(run);report.after=after;
 assert.equal(after.assessments,5);assert.equal(after.distinctCharges,5);
 const timeoutLog=readFileSync(worker.logFile,'utf8');
 report.workerLogHasChannelError=/consumer|channel|Shutdown|Exception/i.test(timeoutLog);
 report.workerTimeoutObserved=/Cancel received|ConsumerCancelledException/.test(timeoutLog);
 assert(report.workerTimeoutObserved,'worker 日志应出现 broker 消费超时取消');
 report.checks.consumerTimeoutRecovered=true;
 report.steps.push('消费超时后 broker 重投，任务最终只完成一次');
 await cluster.stopAll();
 try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','delete_queue','freight.reconciliation.run.v1');}catch{}
};
scenarios['malicious-dlq']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 const worker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker');
 try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','purge_queue','freight.reconciliation.dlq.v1');}catch{}
 const forged={eventId:randomUUID(),dispatchId:randomUUID(),runId:randomUUID(),generation:1,schemaVersion:1};
 const beforeDispatches=sql('select count(*) from reconciliation_dispatch');
 exchangePublish('not-json-attacker-secret-'+randomUUID());
 exchangePublish(forged);
 await waitUntil(()=>{const q=queueInfo();return Number(q.messages_ready)===0&&Number(q.messages_unacknowledged)===0;},{timeout:30000,label:'恶意消息被隔离'});
 await sleep(1000);
 const dlq=dlqPeek(50);
 report.dlqCount=dlq.length;report.dlqPayloads=dlq.map(m=>m.payload);
 assert(dlq.length>=2,'恶意消息进入 DLQ');
 assert(dlq.every(m=>typeof m.payload==='string'&&m.payload.length<200&&!m.payload.includes('attacker-secret')),'DLQ 不得保留攻击者原文');
 assert(dlq.some(m=>String(m.payload).includes('INVALID_ENVELOPE')));
 assert(dlq.some(m=>String(m.payload).includes('UNKNOWN_OR_MISMATCHED_EVENT')));
 assert.equal(sql('select count(*) from reconciliation_dispatch'),beforeDispatches,'伪造消息不得创建调度');
 assert.equal(sql(`select count(*) from audit_run where id='${forged.runId}'`),'0');
 report.checks.sanitizedDlq=true;report.checks.noForgedWrite=true;
 report.steps.push('非法/伪造消息被安全隔离，DLQ 仅保留原因码且无数据库写入');
};
scenarios['tenant-load-metrics']=async({cluster,report,out,browser})=>{
 const web=await cluster.startWeb();
 await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker1');
 await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker2');
 const a=await freshClient(browser,'KA');
 const b=await freshClient(browser,'KB');
 const inputsA=[],inputsB=[];
 for(let i=0;i<3;i++){
  const dataA=csv(400,'KA'+i),dataB=csv(400,'KB'+i);
  const contractA=a.addContract('C-S02D-KA'+i),contractB=b.addContract('C-S02D-KB'+i);
  const [ia,ib]=await Promise.all([
   a.client.importInput({name:'S02D KA input '+i,...dataA,contract:contractA}),
   b.client.importInput({name:'S02D KB input '+i,...dataB,contract:contractB})
  ]);
  inputsA.push(ia);inputsB.push(ib);
 }
 // Concurrent submissions from two tenants while a normal query loop measures availability.
 const queryLatencies=[];let queryErrors=0;let stopQueries=false;
 const queryLoop=(async()=>{while(!stopQueries){const t=performance.now();try{const r=await a.client.page.request.get(BASE+'/api/relations/'+inputsA[0].input+'?offset=0&limit=1');if(r.status()!==200)queryErrors++;}catch{queryErrors++;}queryLatencies.push(performance.now()-t);await sleep(100);}})();
 const submissions=[];
 for(let i=0;i<3;i++){
  submissions.push(a.client.recalculate(inputsA[i].input));
  submissions.push(b.client.recalculate(inputsB[i].input));
  await sleep(50);
 }
 const runs=await Promise.all(submissions);
 const runsA=runs.filter((_,i)=>i%2===0),runsB=runs.filter((_,i)=>i%2===1);
 stopQueries=true;await queryLoop;
 report.queryCount=queryLatencies.length;report.queryErrors=queryErrors;
 report.queryP95Ms=[...queryLatencies].sort((x,y)=>x-y)[Math.max(0,Math.ceil(queryLatencies.length*.95)-1)];
 assert.equal(queryErrors,0,'普通查询不得失败');
 for(const run of runsA)await a.client.waitRun(run,{timeout:180000});
 for(const run of runsB)await b.client.waitRun(run,{timeout:180000});
 for(let i=0;i<3;i++){
  const sa=snapshot(runsA[i]),sb=snapshot(runsB[i]);
  assert.equal(sa.assessments,400);assert.equal(sb.assessments,400);
  assert.equal(sa.digest,snapshot(inputsA[i].run).digest);assert.equal(sb.digest,snapshot(inputsB[i].run).digest);
 }
 // Cross-tenant isolation on a normal query.
 const cross=await b.client.page.request.get(BASE+'/api/relations/'+inputsA[0].input+'?offset=0&limit=1');
 report.crossTenantStatus=cross.status();
 assert([403,404].includes(cross.status()),'跨租户读取必须拒绝');
 // Low-cardinality metrics scrape with a synthetic ADMIN account (basic auth like monitoring config).
 const metricsUser='s02d_metrics_'+randomUUID().slice(0,8),metricsPass=randomUUID();
 const metricsSession=await registerAndLogin(browser,metricsUser,metricsPass);await metricsSession.close();
 sql(`update app_user set role='ADMIN' where username='${metricsUser}'`);
 const auth='Basic '+Buffer.from(metricsUser+':'+metricsPass).toString('base64');
 const promResponse=await fetch(BASE+'/actuator/prometheus',{headers:{Authorization:auth}});
 assert.equal(promResponse.status,200,'管理员可抓取指标');
 const text=await promResponse.text();
 const metricNames=['audit_reconciliation_dispatch','audit_reconciliation_publish','audit_reconciliation_confirm',
  'audit_reconciliation_return','audit_reconciliation_retry','audit_reconciliation_dead','audit_reconciliation_queue_depth',
  'audit_reconciliation_queue_age_seconds','audit_reconciliation_run_duration','audit_reconciliation_chunk_duration',
  'audit_reconciliation_lease_lost','audit_reconciliation_active','audit_reconciliation_outbox_pending'];
 report.metrics={};
 for(const name of metricNames){
  const lines=text.split('\n').filter(l=>l.startsWith(name));
  report.metrics[name]=lines.length;
  assert(lines.length>0,`缺少指标 ${name}`);
  assert(lines.every(l=>!/tenant=|space=/.test(l)),'指标不得包含租户标签');
 }
 report.metricsSample=text.split('\n').filter(l=>l.startsWith('audit_reconciliation_')&&!l.startsWith('#')).slice(0,30);
 report.checks.twoTenantLoad=true;report.checks.metricsLowCardinality=true;
 report.steps.push('两租户并发提交期间普通查询稳定；指标低基数且无租户标签');
};
scenarios['mode-rollback']=async({cluster,report,out,browser})=>{
 // Start from rabbit cluster with drained state; switch to db mode and back.
 const web=await cluster.startWeb();
 await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker1');
 await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'worker2');
 const p=await prepareInput(browser,'R1',1200);
 await waitUntil(()=>activeRuns()===0,{timeout:30000,label:'排空在途'});
 await cluster.stopAll();
 await waitUntil(()=>activeRuns()===0,{timeout:30000,label:'停止后无在途'});
 assert.equal(Number(queueInfo().messages_ready),0,'切换前队列需排空');
 // db mode: web role only serves HTTP, worker role executes DB polling.
 const dbWeb=await cluster.startWeb({'audit.reconciliation.mode':'db'});
 const dbWorker=await cluster.startWorker({'audit.reconciliation.mode':'db','audit.reconciliation.lease-seconds':30},'db-worker');
 assert.equal(dbWeb.health.mode,'db');
 await p.client.login();
 const runDb=await p.client.recalculate(p.input);
 await p.client.waitRun(runDb,{timeout:120000});
 const dbSnap=snapshot(runDb);report.dbMode=dbSnap;
 assert.equal(dbSnap.assessments,1200);assert.equal(dbSnap.dispatchState,'DONE');
 assert.equal(logHas(dbWeb,'复算执行活跃'),false,'web 角色不得执行复算');
 await cluster.stopAll();
 // switch back to rabbit: stale outbox events are delivered as harmless wakeups, no double execution.
 const rabbitWeb=await cluster.startWeb({'audit.reconciliation.lease-seconds':30});
 const rabbitWorker=await cluster.startWorker({'audit.reconciliation.lease-seconds':30},'rabbit-worker');
 await sleep(3000);
 await p.client.login();
 const runRabbit=await p.client.recalculate(p.input);
 await p.client.waitRun(runRabbit,{timeout:120000});
 const rabbitSnap=snapshot(runRabbit);report.rabbitMode=rabbitSnap;
 assert.equal(rabbitSnap.assessments,1200);assert.equal(rabbitSnap.digest,dbSnap.digest);
 assert.equal(rabbitSnap.dispatchAttempts,1);
 assert.equal(rabbitSnap.digest,snapshot(p.importRun).digest);
 report.checks.dbModeWorks=true;report.checks.rollbackNoDoubleExecution=true;
 report.steps.push('rabbit→db→rabbit 切换排空后无重复执行，普通账号流程连续可用');
};
function managementDelete(path){
 const {broker}=readSecrets();
 const auth='Authorization: Basic '+Buffer.from(`${broker.user}:${broker.password}`).toString('base64');
 return docker('exec',BROKER_CONTAINER,'wget','-qO-','--header',auth,'--method','DELETE','http://127.0.0.1:15672'+path);
}

ensureIsolated();
bootstrap();
ensureBrokerManagement();
const idle=activeRuns();
if(idle>0){
 if(process.env.S02D_RESET!=='1')throw Error(`隔离库存在 ${idle} 个在途复算，停止运行以避免干扰`);
 sql("update audit_run set status='CANCELLED',error='TEST_RESET',finished_at=now(),lease_owner=null,lease_expires_at=null where status in ('QUEUED','RUNNING') and input_revision_id is not null");
}
// Isolated test DB only: neutralize leftovers from earlier aborted runs so scenarios start clean.
sql("update reconciliation_outbox set status='SENT', lease_owner=null, lease_until=null, last_error_code=null where status in ('PENDING','SENDING')");
sql("update reconciliation_dispatch set state='DEAD', last_error_code='SUPERSEDED', claim_owner=null, claim_until=null, updated_at=now() where state in ('READY','CLAIMED')");
try{docker('exec',BROKER_CONTAINER,'rabbitmqctl','purge_queue','freight.reconciliation.run.v1');}catch{}
const browser=await chromium.launch();
try{
 for(const [name,fn] of Object.entries(scenarios)){
  if(selected.length&&!selected.includes(name))continue;
  console.log(`[S02-D] ${name} ...`);
  await saveScenario(name,fn,browser);
  console.log(`[S02-D] ${name} PASS`);
 }
}finally{
 await browser.close();
 writeFileSync(`${outputRoot}/summary.json`,JSON.stringify({started:new Date().toISOString(),results,outputRoot},null,2));
 console.log(JSON.stringify({outputRoot,results},null,2));
}
