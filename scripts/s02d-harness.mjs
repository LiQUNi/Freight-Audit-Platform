// S02-D isolated multi-role harness: real JAR processes, isolated PG/Rabbit, ordinary-account HTTP.
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {spawn,execFileSync,spawnSync} from 'node:child_process';
import {readFileSync,writeFileSync,openSync,closeSync,mkdirSync,copyFileSync,existsSync} from 'node:fs';
import {randomUUID,createHash} from 'node:crypto';
import assert from 'node:assert/strict';

export const ROOT='D:/project/Freight Audit Platform';
export const DB_CONTAINER='audit-r4-preview-pg',DB_NAME='audit_r4_preview',DB_PORT=55441;
export const BROKER_CONTAINER='freight-audit-s02-mq-rabbitmq-1',BROKER_PORT=56796;
export const WEB_PORT=Number(process.env.S02D_WEB_PORT||8097);
export const BASE=`http://127.0.0.1:${WEB_PORT}`;
export const WORK_DIR='work/s02-d';
export const APP_JAR=ROOT+'/work/s02-d/app.jar';
export const RUNTIME_ROLE='audit_r4_preview_runtime';
export const docker=(...args)=>execFileSync('docker',args,{encoding:'utf8',maxBuffer:32*1024*1024}).trim();
export const sql=query=>docker('exec',DB_CONTAINER,'psql','-q','-U','freight','-d',DB_NAME,'-v','ON_ERROR_STOP=1','-Atc',query);
export const sqlJson=query=>JSON.parse(sql(query));
export function readSecrets(){
 const runtimePassword=readFileSync('work/r4/preview/runtime-password.txt','utf8').trim();
 const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
 const broker=JSON.parse(readFileSync('work/tech-upgrade/S02-C/broker-credentials.json','utf8'));
 const db=JSON.parse(docker('inspect',DB_CONTAINER))[0];
 if(db.Config.Labels['audit.scope']!=='r4-isolated')throw Error('隔离数据库归属不符');
 const ownerPassword=(db.Config.Env.find(v=>v.startsWith('POSTGRES_PASSWORD='))||'').slice(18);
 if(!ownerPassword)throw Error('缺少隔离数据库口令');
 return {runtimePassword,users,broker,ownerPassword};
}
export function ensureIsolated(){
 mkdirSync(WORK_DIR,{recursive:true});
 let db;
 try{db=JSON.parse(docker('inspect',DB_CONTAINER))[0];}catch{throw Error('缺少隔离数据库容器');}
 if(db.Config.Labels['audit.scope']!=='r4-isolated')throw Error('数据库归属不符');
 if(!db.State.Running){docker('start',DB_CONTAINER);}
 let broker;
 try{broker=JSON.parse(docker('inspect',BROKER_CONTAINER))[0];}catch{throw Error('缺少隔离消息容器');}
 if(broker.Config.Labels['audit.scope']!=='s02-isolated')throw Error('消息服务归属不符');
 if(!broker.State.Running){docker('start',BROKER_CONTAINER);}
 for(let i=0;i<40;i++){
  try{docker('exec',DB_CONTAINER,'pg_isready','-U','freight','-d',DB_NAME);break;}catch{execFileSync('powershell',['-NoProfile','-Command','Start-Sleep -Seconds 1']);}
 }
 for(let i=0;i<40;i++){
  try{docker('exec',BROKER_CONTAINER,'rabbitmq-diagnostics','-q','ping');break;}catch{execFileSync('powershell',['-NoProfile','-Command','Start-Sleep -Seconds 1']);}
 }
 copyFileSync('target/freight-audit-platform-1.0.0.jar',APP_JAR);
}
export function bootstrap(){
 const s=readSecrets();
 const props={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${DB_NAME}?reWriteBatchedInserts=true`,
  'spring.datasource.username':'freight','spring.datasource.password':s.ownerPassword,
  'spring.flyway.enabled':true,'spring.batch.jdbc.initialize-schema':'always',
  'audit.bootstrap-only':true,'audit.runtime-role':RUNTIME_ROLE,'audit.runtime-password':s.runtimePassword,
  'audit.reconciliation.mode':'db','audit.admin-password':s.users.admin,'audit.reviewer-password':s.users.reviewer,
  'audit.viewer-password':s.users.viewer,'audit.model-key':'','audit.schedule.enabled':false,
  'audit.recover-on-startup':false,'server.port':0,'management.tracing.export.otlp.enabled':false
 };
 const log=WORK_DIR+'/bootstrap.log';
 const fd=openSync(log,'w');
 const result=spawnSync('java',['-Xmx2g','-jar',APP_JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],timeout:180000,windowsHide:true});
 closeSync(fd);
 if(result.status!==0)throw Error('bootstrap 失败，见 '+log);
}
export function runtimeProps(extra={}){
 const s=readSecrets();
 return {
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${DB_NAME}?reWriteBatchedInserts=true`,
  'spring.datasource.username':RUNTIME_ROLE,'spring.datasource.password':s.runtimePassword,
  'spring.flyway.enabled':false,'spring.batch.jdbc.initialize-schema':'never',
  'audit.model-key':'','audit.admin-password':'','audit.runtime-password':'',
  'audit.schedule.enabled':false,'audit.recover-on-startup':false,
  'audit.reconciliation.mode':'rabbit',
  'spring.rabbitmq.host':'127.0.0.1','spring.rabbitmq.port':BROKER_PORT,
  'spring.rabbitmq.username':s.broker.user,'spring.rabbitmq.password':s.broker.password,
  'management.tracing.export.otlp.enabled':false,
  'audit.reconciliation.metrics-ms':5000,
  ...extra
 };
}
export class Cluster{
 constructor(){this.children=[];this.counter=0;}
 start(role,extra={},label=role){
  const props=runtimeProps({'audit.role':role,...extra});
  const file=WORK_DIR+`/${label}-${++this.counter}.log`;
  const fd=openSync(file,'w');
  const child=spawn('java',['-Xmx2g','-jar',APP_JAR],{
   env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props),AUDIT_ROLE:role},
   stdio:['ignore',fd,fd],windowsHide:true
  });
  closeSync(fd);
  child.logFile=file;child.label=label;child.role=role;child.exited=false;child.exitCode=null;
  child.on('exit',(code,signal)=>{child.exited=true;child.exitCode=code;child.signal=signal;});
  this.children.push(child);
  return child;
 }
 async waitStarted(child,timeout=90000){
  const deadline=Date.now()+timeout;
  while(Date.now()<deadline){
   if(child.exited)throw Error(`${child.label} 进程提前退出 code=${child.exitCode} 日志=${child.logFile}`);
   const log=existsSync(child.logFile)?readFileSync(child.logFile,'utf8'):'';
   if(log.includes('Started FreightAuditApplication'))return child;
   await sleep(250);
  }
  throw Error(`${child.label} 启动超时 日志=${child.logFile}`);
 }
 async startWeb(extra={}){
  const child=this.start('web',{'server.port':WEB_PORT,'server.address':'127.0.0.1',...extra},'web');
  await this.waitStarted(child);
  const deadline=Date.now()+60000;
  while(Date.now()<deadline){
   if(child.exited)throw Error('web 提前退出 日志='+child.logFile);
   try{
    const r=await fetch(BASE+'/health',{signal:AbortSignal.timeout(2000)});const body=await r.json();
    if(r.status===200&&body.status==='healthy'&&body.database==='up'){child.health=body;return child;}
   }catch{}
   await sleep(500);
  }
  throw Error('web 健康检查超时');
 }
 async startWorker(extra={},label='worker'){
  const child=this.start('worker',{'spring.main.web-application-type':'none',...extra},label);
  await this.waitStarted(child);
  await sleep(800);
  if(child.exited)throw Error(`${label} 启动后退出 日志=${child.logFile}`);
  const listening=execFileSync('powershell',['-NoProfile','-Command',`@(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue|Where-Object {$_.OwningProcess -eq ${child.pid}}).Count`],{encoding:'utf8'}).trim();
  assert.equal(Number(listening),0,`${label} 不得监听 HTTP 端口`);
  return child;
 }
 async kill(child,force=true){
  if(!child||child.exited)return;
  try{child.kill('SIGKILL');}catch{}
  const deadline=Date.now()+8000;
  while(!child.exited&&Date.now()<deadline)await sleep(100);
  if(!child.exited){try{execFileSync('taskkill',['/F','/T','/PID',String(child.pid)]);}catch{}}
  await sleep(200);
 }
 async stopAll(){for(const child of [...this.children].reverse())await this.kill(child);}
 log(child){return existsSync(child.logFile)?readFileSync(child.logFile,'utf8'):'';}
}
export const sleep=ms=>new Promise(r=>setTimeout(r,ms));
export async function waitUntil(check,{timeout=120000,interval=300,label='condition'}={}){
 const deadline=Date.now()+timeout;
 let last;
 while(Date.now()<deadline){
  try{last=await check();if(last)return last;}catch(error){last=error;}
  await sleep(interval);
 }
 throw Error(`等待超时 ${label} last=${last instanceof Error?last.message:JSON.stringify(last)}`);
}
export function snapshot(run){
 return sqlJson(`select json_build_object(
  'run',r.id,'status',r.status,'offset',r.chunk_offset,'total',r.total_units,'token',r.fencing_token,
  'leaseOwner',r.lease_owner,'leaseExpires',r.lease_expires_at,
  'digest',(select md5(
    coalesce((select string_agg('E|'||shipment_revision_id||'|'||fee_code||'|'||amount,',' order by shipment_revision_id,fee_code)
      from expected_charge where space=r.space and run_id=r.id),'')||'#'||
    coalesce((select string_agg('A|'||coalesce(charge_revision_id::text,'-')||'|'||calculation_state||'|'||quality||'|'
      ||conclusion||'|'||eligibility||'|'||coalesce(net_billed::text,'-')||'|'||coalesce(difference::text,'-'),
      ',' order by coalesce(charge_revision_id::text,'-'),calculation_state,conclusion,quality)
      from charge_assessment where space=r.space and run_id=r.id),''))),
  'expected',r.statistics->>'expectedTotal','publishedInput',i.published_run_id,
  'dispatchId',d.id,'dispatchState',d.state,'dispatchAttempts',d.attempts,'dispatchClaimUntil',d.claim_until,
  'generation',d.generation,'eventId',o.event_id,'outboxStatus',o.status,'outboxAttempts',o.attempts,
  'publishCount',o.publish_count,'recoveryCount',o.recovery_count,'outboxError',o.last_error_code,
  'assessments',(select count(*) from charge_assessment a where a.space=r.space and a.run_id=r.id),
  'distinctCharges',(select count(distinct a.charge_revision_id) from charge_assessment a where a.space=r.space and a.run_id=r.id),
  'alerts',(select count(*) from audit_alert al where al.space=r.space and al.business_id=coalesce(r.input_revision_id::text,r.id::text))
 ) from audit_run r
 join parcel_input_revision i on i.space=r.space and i.id=r.input_revision_id
 left join reconciliation_dispatch d on d.space=r.space and d.run_id=r.id and d.generation=(select max(x.generation) from reconciliation_dispatch x where x.space=r.space and x.run_id=r.id)
 left join reconciliation_outbox o on o.space=d.space and o.dispatch_id=d.id
 where r.id='${run}'`);
}
export function queueInfo(){
 const out=docker('exec',BROKER_CONTAINER,'rabbitmqctl','list_queues','-q','--formatter','json','name','messages_ready','messages_unacknowledged');
 const rows=JSON.parse(out);
 return rows.find(r=>r.name==='freight.reconciliation.run.v1')||{name:'freight.reconciliation.run.v1',messages_ready:0,messages_unacknowledged:0};
}
function authHeader(){
 const s=readSecrets();
 return 'Authorization: Basic '+Buffer.from(`${s.broker.user}:${s.broker.password}`).toString('base64');
}
export function exchangePublish(payload,routingKey='run.requested.v1'){
 // Isolated broker only: enable management plugin on demand and publish through its HTTP API inside the container.
 try{docker('exec',BROKER_CONTAINER,'rabbitmq-plugins','enable','rabbitmq_management');}catch{}
 const auth=authHeader();
 const body=JSON.stringify({properties:{delivery_mode:2,content_type:'application/json',message_id:randomUUID()},routing_key:routingKey,payload:typeof payload==='string'?payload:JSON.stringify(payload),payload_encoding:'string'});
 let last;
 for(let i=0;i<25;i++){
  try{
   const out=docker('exec',BROKER_CONTAINER,'wget','-qO-','--header','Content-Type: application/json','--header',auth,'--post-data',body,'http://127.0.0.1:15672/api/exchanges/%2F/freight.reconciliation.v1/publish');
   return JSON.parse(out);
  }catch(error){last=error;execFileSync('powershell',['-NoProfile','-Command','Start-Sleep -Milliseconds 700']);}
 }
 throw last;
}
export function managementRequest(method,path,body){
 const auth=authHeader();
 const args=['exec',BROKER_CONTAINER,'wget','-qO-','--header','Content-Type: application/json','--header',auth];
 if(body!==undefined)args.push('--post-data',typeof body==='string'?body:JSON.stringify(body));
 args.push('http://127.0.0.1:15672'+path);
 return docker(...args);
}
export function dlqPeek(count=20){
 try{
  const out=managementRequest('POST','/api/queues/%2F/freight.reconciliation.dlq.v1/get',{count,ackmode:'ack_requeue_true',encoding:'auto'});
  return JSON.parse(out);
 }catch{return [];}
}
export function digest(value){return createHash('sha256').update(value).digest('hex').toUpperCase();}
export async function browserSession(){
 return chromium.launch();
}
export async function registerAndLogin(browser,username,password,base=BASE){
 const context=await browser.newContext({locale:'zh-CN'});
 const page=await context.newPage();page.setDefaultTimeout(30000);
 await page.goto(base+'/login');await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.goto(base+'/login');await page.locator('[name=username]').fill(username);await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();await page.waitForURL(url=>!url.pathname.startsWith('/login'));
 await page.locator('nav').waitFor();
 const client={context,page,username,password,base};
 client.login=async()=>{await page.goto(base+'/login');await page.locator('[name=username]').fill(username);await page.locator('[name=password]').fill(password);await page.getByRole('button',{name:'登录',exact:true}).click();await page.waitForURL(url=>!url.pathname.startsWith('/login'));await page.locator('nav').waitFor();};
 client.csrf=async()=>{const value=await(await page.request.get(base+'/api/session')).json();return {[value.csrfHeader]:value.csrfToken};};
 client.post=async(path,data,status=200,timeout=600000)=>{const response=await page.request.post(base+path,{headers:await client.csrf(),...(data!==undefined?{data}:{}),timeout});assert.equal(response.status(),status,path+' '+await response.text());return response.json();};
 client.get=async(path)=>{const response=await page.request.get(base+path);assert.equal(response.status(),200,path+' '+await response.text());return response.json();};
 client.publishTariff=async(contract='C-S02D')=>{
  const tariff=await client.post('/api/tariffs',{carrier:'CN',contract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,first_cents:5600,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:800,peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'});
  for(const action of ['submit','approve','publish'])await client.post('/api/tariffs/'+tariff.id+'/'+action);
  return tariff.id;
 };
 client.importInput=async({name,warehouse,bills,contract='C-S02D',timeout=600000})=>{
  const multipart={name,carrier:'CN',contract,warehouse:{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)},bills:{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(bills)}};
  let response=await page.request.post(base+'/api/relations/preview',{headers:await client.csrf(),multipart,timeout});assert.equal(response.status(),200,await response.text());
  const preview=await response.json();
  response=await page.request.post(base+'/api/relations/import',{headers:await client.csrf(),multipart:{...multipart,confirmation:preview.hash},timeout});
  assert.equal(response.status(),202,await response.text());const imported=await response.json();
  await waitUntil(async()=>{const d=await client.get('/api/relations/'+imported.id+'?offset=0&limit=1');return d.published&&d.run?.status==='COMPLETED';},{timeout,interval:300,label:'import published'});
  return {input:imported.id,run:imported.run};
 };
 client.recalculate=async(input)=>{const body=await client.post('/api/relations/'+input+'/recalculate',undefined,202);assert.equal(body.runs.length,1);return body.runs[0];};
 client.runStatus=async(run)=>client.get('/api/relations/runs/'+run);
 client.waitRun=async(run,{timeout=600000,expect='COMPLETED'}={})=>{
  return waitUntil(async()=>{const s=await client.runStatus(run);if(s.status===expect)return s;if(['FAILED','CANCELLED','INTERRUPTED'].includes(s.status))throw Error(`run ${run} ${s.status} ${s.error||''}`);return false;},{timeout,interval:300,label:`run ${run} ${expect}`});
 };
 client.close=async()=>context.close();
 return client;
}
export async function loginExisting(browser,username,password,base=BASE){
 const context=await browser.newContext({locale:'zh-CN'});
 const page=await context.newPage();page.setDefaultTimeout(30000);
 await page.goto(base+'/login');await page.locator('[name=username]').fill(username);await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();await page.waitForURL(url=>!url.pathname.startsWith('/login'));await page.locator('nav').waitFor();
 const client={context,page,username,password,base};
 client.csrf=async()=>{const value=await(await page.request.get(base+'/api/session')).json();return {[value.csrfHeader]:value.csrfToken};};
 client.get=async(path)=>{const response=await page.request.get(base+path);return {status:response.status(),text:await response.text()};};
 client.close=async()=>context.close();
 return client;
}
export function csv(rows,prefix='CN'){
 const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n'+Array.from({length:rows},(_,i)=>`${prefix}${String(i).padStart(6,'0')},2026-10-15,500,10,10,10,否,否`).join('\n')+'\n';
 const bills='账单号,行号,运单号,费目,计费克,收费分\n'+Array.from({length:rows},(_,i)=>`OCT${prefix},L${prefix}${String(i).padStart(6,'0')},${prefix}${String(i).padStart(6,'0')},BASE,500,6960`).join('\n')+'\n';
 return {warehouse,bills};
}
export function ensureBrokerManagement(){
 try{docker('exec',BROKER_CONTAINER,'rabbitmq-plugins','enable','rabbitmq_management');}catch{}
 const auth=authHeader();
 for(let i=0;i<25;i++){
  try{docker('exec',BROKER_CONTAINER,'wget','-qO-','--header',auth,'http://127.0.0.1:15672/api/overview');return;}catch{execFileSync('powershell',['-NoProfile','-Command','Start-Sleep -Milliseconds 700']);}
 }
 throw Error('management plugin 未就绪');
}
export function waitQueueEmpty(timeout=60000){
 return waitUntil(()=>{const q=queueInfo();return Number(q.messages_ready)===0&&Number(q.messages_unacknowledged)===0;},{timeout,interval:300,label:'queue empty'});
}
