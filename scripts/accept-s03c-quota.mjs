// S03-C acceptance: real two-JVM shared model quota with isolated PostgreSQL + Redis + deterministic fake gateway.
import {spawn,spawnSync,execFileSync} from 'node:child_process';
import {readFileSync,writeFileSync,mkdirSync,existsSync,openSync,closeSync} from 'node:fs';
import {randomUUID,randomBytes,createHash} from 'node:crypto';
import http from 'node:http';
import assert from 'node:assert/strict';

const ROOT='D:/project/Freight Audit Platform';
const DB_CONTAINER='audit-r4-preview-pg', DB_NAME='audit_r4_preview', DB_PORT=55441;
const RUNTIME_ROLE='audit_r4_preview_runtime';
const REDIS_CONTAINER='freight-audit-s03c-redis', REDIS_PORT=56379, REDIS_VOLUME='freight-audit-s03c-redis-data';
const FAKE_PORT=18080;
const JAR=ROOT+'/target/freight-audit-platform-1.0.0.jar';
const ts=new Date().toISOString().replace(/[-:.TZ]/g,'').slice(0,14);
const OUT=`reports/tech-upgrade/S03-C/${ts}`;
mkdirSync(`${OUT}/quota`,{recursive:true});
mkdirSync('work/s03-c',{recursive:true});
mkdirSync('work/tech-upgrade/S03-C',{recursive:true});
const docker=(...args)=>execFileSync('docker',args,{encoding:'utf8',maxBuffer:64*1024*1024}).trim();
const sql=query=>docker('exec',DB_CONTAINER,'psql','-q','-U','freight','-d',DB_NAME,'-v','ON_ERROR_STOP=1','-Atc',query);
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const sha=b=>createHash('sha256').update(b).digest('hex').toUpperCase();
const result={started:new Date().toISOString(),output:OUT,environment:{},scenarios:{},checks:{}};
const save=()=>writeFileSync(`${OUT}/quota/acceptance.json`,JSON.stringify(result,null,2));
const children=[];
const redisSecretPath='work/tech-upgrade/S03-C/redis-credentials.json';
const quotaSecretPath='work/tech-upgrade/S03-C/quota-key-secret.txt';
if(!existsSync(redisSecretPath))writeFileSync(redisSecretPath,JSON.stringify({password:randomBytes(24).toString('hex')},null,2));
if(!existsSync(quotaSecretPath))writeFileSync(quotaSecretPath,randomBytes(24).toString('hex'));
const redisPassword=JSON.parse(readFileSync(redisSecretPath,'utf8')).password;
const quotaKeySecret=readFileSync(quotaSecretPath,'utf8').trim();
const runtimePassword=readFileSync('work/r4/preview/runtime-password.txt','utf8').trim();
const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
const dbInspect=JSON.parse(docker('inspect',DB_CONTAINER))[0];
assert.equal(dbInspect.Config.Labels['audit.scope'],'r4-isolated');
const ownerPassword=(dbInspect.Config.Env.find(v=>v.startsWith('POSTGRES_PASSWORD='))||'').slice(18);
assert.ok(ownerPassword);
const jarSha=sha(readFileSync(JAR));
result.environment={databaseContainer:DB_CONTAINER,database:DB_NAME,redisContainer:REDIS_CONTAINER,redisPort:REDIS_PORT,
 redisVolume:REDIS_VOLUME,jarSha256:jarSha,node:process.version,platform:process.platform};

function redisCli(...args){
 const r=spawnSync('docker',['exec','-e',`REDISCLI_AUTH=${redisPassword}`,REDIS_CONTAINER,'redis-cli','--no-auth-warning',...args],{encoding:'utf8',maxBuffer:8*1024*1024});
 return ((r.stdout||'')+(r.stderr||'')).trim();
}
async function waitRedis(timeout=30000){
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  try{if(redisCli('PING').includes('PONG'))return true;}catch{}
  await sleep(300);
 }
 throw Error('Redis 未就绪');
}
function ensureRedis(){
 let info=null;
 try{info=JSON.parse(docker('inspect',REDIS_CONTAINER))[0];}catch{}
 if(info){
  assert.equal(info.Config.Labels['audit.scope'],'s03-isolated','Redis 容器归属不符');
  if(!info.State.Running)docker('start',REDIS_CONTAINER);
  return;
 }
 docker('run','-d','--name',REDIS_CONTAINER,'--label','audit.scope=s03-isolated',
  '-p',`127.0.0.1:${REDIS_PORT}:6379`,'-v',`${REDIS_VOLUME}:/data`,'redis:7',
  'redis-server','--appendonly','yes','--appendfsync','always','--maxmemory','64mb','--maxmemory-policy','noeviction','--requirepass',redisPassword);
}
function bootstrap(){
 const props={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${DB_NAME}?reWriteBatchedInserts=true`,
  'spring.datasource.username':'freight','spring.datasource.password':ownerPassword,
  'spring.flyway.enabled':true,'spring.batch.jdbc.initialize-schema':'always',
  'audit.bootstrap-only':true,'audit.runtime-role':RUNTIME_ROLE,'audit.runtime-password':runtimePassword,
  'audit.reconciliation.mode':'db','audit.admin-password':users.admin,'audit.reviewer-password':users.reviewer,
  'audit.viewer-password':users.viewer,'audit.model-key':'','audit.schedule.enabled':false,
  'audit.recover-on-startup':false,'server.port':0,'management.tracing.export.otlp.enabled':false
 };
 const log='work/s03-c/bootstrap.log';const fd=openSync(log,'w');
 const r=spawnSync('java',['-Xmx2g','-jar',JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],timeout:180000,windowsHide:true});
 closeSync(fd);
 if(r.status!==0)throw Error('bootstrap 失败，见 '+log);
}
function resetFixture(){
 redisCli('DEL','freight:{modelquota}');
 sql('delete from audit_quota_day');
}
function redisHash(){
 const out=redisCli('HGETALL','freight:{modelquota}');
 if(!out)return {};
 const lines=out.split(/\r?\n/);const map={};
 for(let i=0;i+1<lines.length;i+=2)map[lines[i]]=lines[i+1];
 return map;
}
function redisInfo(section){
 const map={};
 for(const line of redisCli('INFO',section).split(/\r?\n/)){
  if(line.includes(':')){const idx=line.indexOf(':');map[line.slice(0,idx)]=line.slice(idx+1);}
 }
 return map;
}

function startApp(port,extra={},label=`app-${port}`){
 const props={
  'spring.datasource.url':`jdbc:postgresql://127.0.0.1:${DB_PORT}/${DB_NAME}?reWriteBatchedInserts=true&ApplicationName=s03c_${label}`,
  'spring.datasource.username':RUNTIME_ROLE,'spring.datasource.password':runtimePassword,
  'spring.flyway.enabled':false,'spring.batch.jdbc.initialize-schema':'never',
  'audit.role':'web','audit.reconciliation.mode':'db',
  'audit.reconciliation.dispatch-enabled':false,'audit.reconciliation.metrics-enabled':false,
  'audit.reconciliation.publisher-enabled':false,'audit.document.worker.enabled':false,
  'audit.recover-on-startup':false,'audit.schedule.enabled':false,
  'audit.quota.mode':'shared','audit.quota.key-secret':quotaKeySecret,
  'spring.data.redis.host':'127.0.0.1','spring.data.redis.port':REDIS_PORT,'spring.data.redis.password':redisPassword,
  'spring.data.redis.timeout':'200ms','spring.data.redis.connect-timeout':'200ms',
  'audit.model-key':'local-test-only','audit.model-base-url':`http://127.0.0.1:${FAKE_PORT}`,'audit.model':'deepseek-v4-flash',
  'audit.admin-password':'','audit.runtime-password':'',
  'server.port':port,'server.address':'127.0.0.1',
  'management.tracing.export.otlp.enabled':false,'spring.main.banner-mode':'off',...extra
 };
 const log=`work/s03-c/${label}.log`;const fd=openSync(log,'w');
 const child=spawn('java',['-Xms512m','-Xmx1g','-jar',JAR],{env:{...process.env,SPRING_APPLICATION_JSON:JSON.stringify(props)},stdio:['ignore',fd,fd],windowsHide:true});
 closeSync(fd);
 child.logFile=log;child.label=label;child.exited=false;child.exitCode=null;
 child.on('exit',code=>{child.exited=true;child.exitCode=code;});
 children.push(child);
 return child;
}
async function stopApp(child){
 if(!child||child.exited)return;
 try{child.kill('SIGKILL');}catch{}
 const deadline=Date.now()+8000;
 while(!child.exited&&Date.now()<deadline)await sleep(100);
 if(!child.exited){try{execFileSync('taskkill',['/F','/T','/PID',String(child.pid)]);}catch{}}
}
async function stopAll(){for(const c of [...children].reverse())await stopApp(c);children.length=0;await sleep(400);}
async function waitHealth(port,timeout=90000){
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  try{const r=await request(port,'GET','/health');if(r.status===200){const b=JSON.parse(r.body);if(b.status==='healthy'&&b.database==='up')return b;}}catch{}
  await sleep(400);
 }
 throw Error('健康检查超时 '+port);
}
async function waitQuotaReady(port,timeout=15000){
 const deadline=Date.now()+timeout;
 let last=null;
 while(Date.now()<deadline){
  try{const r=await request(port,'GET','/health');if(r.status===200){last=JSON.parse(r.body);if(last.quota==='ready')return last;}}catch{}
  await sleep(300);
 }
 throw Error(`配额未就绪 ${port}: ${JSON.stringify(last)}`);
}
function request(port,method,path,{headers={},body=null,localAddress}={}){
 return new Promise((resolve,reject)=>{
  const req=http.request({host:'127.0.0.1',port,path,method,headers,localAddress},res=>{
   const chunks=[];res.on('data',c=>chunks.push(c));res.on('end',()=>{
    const buffer=Buffer.concat(chunks);
    resolve({status:res.statusCode,headers:res.headers,setCookies:res.headers['set-cookie']||[],body:buffer.toString('utf8'),buffer});
   });
  });
  req.setTimeout(30000,()=>req.destroy(new Error('request timeout')));
  req.on('error',reject);
  if(body!==null&&body!==undefined)req.write(body);
  req.end();
 });
}
function cookiesFrom(res){return res.setCookies.map(c=>c.split(';')[0]);}
function csrfOf(html){const m=html.match(/name="_csrf"[^>]*value="([^"]+)"/);if(!m)throw Error('缺少CSRF');return m[1];}
async function registerUser(port,username,password){
 let res=await request(port,'GET','/register');
 let cookie=cookiesFrom(res).join('; ');
 const csrf=csrfOf(res.body);
 res=await request(port,'POST','/register',{headers:{'Content-Type':'application/x-www-form-urlencoded',Cookie:cookie},
  body:new URLSearchParams({username,password,confirmPassword:password,_csrf:csrf}).toString()});
 assert.equal(res.status,302,`注册失败 ${username} ${res.status}`);
 return username;
}
async function loginSession(port,username,password){
 let res=await request(port,'GET','/login');
 let cookie=cookiesFrom(res).join('; ');
 const csrf=csrfOf(res.body);
 res=await request(port,'POST','/login',{headers:{'Content-Type':'application/x-www-form-urlencoded',Cookie:cookie},
  body:new URLSearchParams({username,password,_csrf:csrf}).toString()});
 assert.equal(res.status,302,`登录失败 ${username} ${res.status}`);
 const set=cookiesFrom(res);if(set.length)cookie=set.join('; ');
 assert.ok(cookie.includes('JSESSIONID='),'登录缺少会话');
 const session=await request(port,'GET','/api/session',{headers:{Cookie:cookie}});
 assert.equal(session.status,200);
 const parsed=JSON.parse(session.body);
 return {cookie,csrf:parsed.csrfToken,csrfHeader:parsed.csrfHeader,sessionId:cookie.match(/JSESSIONID=([^;]+)/)?.[1]||''};
}
async function mapLimit(items,limit,fn){
 const results=new Array(items.length);let next=0;
 async function worker(){
  while(true){const i=next++;if(i>=items.length)return;results[i]=await fn(items[i],i);}
 }
 await Promise.all(Array.from({length:Math.min(limit,items.length)},worker));
 return results;
}
const rawText='Synthetic invoice for S03-C shared quota. Invoice INV-S03C. Carrier CN. Item S03C0000001 weight 500 base 10.00.';
async function extract(port,session,{localAddress,raw=rawText,extraHeaders={}}={}){
 return request(port,'POST','/api/extract',{localAddress,headers:{'Content-Type':'application/json',Cookie:session.cookie,[session.csrfHeader]:session.csrf,...extraHeaders},
  body:JSON.stringify({raw_text:raw})});
}
function assertRejected(response,expectedFragment,label){
 assert.notEqual(response.status,200,`${label} 不应成功: ${response.status} ${response.body.slice(0,160)}`);
 if(expectedFragment)assert.ok(response.body.includes(expectedFragment),`${label} 错误提示不符: ${response.body.slice(0,200)}`);
}

// fake OpenAI-compatible gateway with deterministic attempts counter
const fake={mode:'ok',requests:0,attempts:[],server:null};
function startFake(){
 fake.server=http.createServer((req,res)=>{
  let body='';req.on('data',c=>body+=c);req.on('end',()=>{
   fake.requests++;fake.attempts.push({at:new Date().toISOString(),mode:fake.mode});
   if(fake.mode==='error'){
    const payload=JSON.stringify({error:{message:'synthetic upstream failure',type:'server_error'}});
    res.writeHead(500,{'Content-Type':'application/json','Content-Length':Buffer.byteLength(payload)});res.end(payload);return;
   }
   const content=JSON.stringify({invoice_number:'INV-S03C',carrier_name:'CN',invoice_date:'2026-10-15',
    items:[{tracking_id:'S03C0000001',billed_weight:500,base_charge:10.00,fuel_surcharge:0,tax:0,grand_total:10.00}]});
   const payload=JSON.stringify({id:'s03c-'+fake.requests,object:'chat.completion',created:1,model:'deepseek-v4-flash',
    choices:[{index:0,finish_reason:'stop',message:{role:'assistant',content}}],
    usage:{prompt_tokens:10,completion_tokens:10,total_tokens:20}});
   res.writeHead(200,{'Content-Type':'application/json','Content-Length':Buffer.byteLength(payload)});res.end(payload);
  });
 });
 return new Promise(resolve=>fake.server.listen(FAKE_PORT,'127.0.0.1',resolve));
}
function fakeDelta(before){return fake.requests-before;}

let appA=null,appB=null;
const quotaUser='s03c_user_'+randomUUID().slice(0,8),quotaPass=randomUUID();
let adminUser=null,adminPass=null;
try{
 ensureRedis();await waitRedis();
 redisCli('CONFIG','SET','maxmemory-policy','noeviction');
 redisCli('CONFIG','SET','maxmemory','64mb');
 redisCli('CONFIG','SET','appendonly','yes');
 for(let i=0;i<20;i++){if(redisInfo('persistence').aof_enabled==='1')break;await sleep(250);}
 bootstrap();
 const maxVersion=sql("select max(version::int) from flyway_schema_history");
 assert.equal(Number(maxVersion),49,'V49 应已应用');
 assert.equal(sql(`select has_table_privilege('${RUNTIME_ROLE}','audit_quota_day','SELECT') and has_table_privilege('${RUNTIME_ROLE}','audit_quota_day','INSERT')`),'t');
 assert.equal(sql(`select rolsuper or rolbypassrls from pg_roles where rolname='${RUNTIME_ROLE}'`),'f');
 result.checks.migration={maxVersion:Number(maxVersion),runtimeControlPrivilege:true,runtimeUnprivileged:true};
 await startFake();
 appA=startApp(8099,{},'web-a');
 appB=startApp(8100,{},'web-b');
 const [healthA,healthB]=await Promise.all([waitHealth(8099),waitHealth(8100)]);
 assert.equal(healthA.quota,'ready');assert.equal(healthB.quota,'ready');
 assert.equal(healthA.quota_mode,'shared');assert.equal(healthA.model_available,true);
 result.scenarios.startup={healthA,healthB};
 await registerUser(8099,quotaUser,quotaPass);
 adminUser='s03c_admin_'+randomUUID().slice(0,8);adminPass=randomUUID();
 await registerUser(8099,adminUser,adminPass);
 sql(`update app_user set role='ADMIN' where username='${adminUser}'`);

 // ---- RD-10: 160 concurrent distinct sessions/IPs across two JVMs; global exactly 150 ----
 {
  resetFixture();
  const before=fake.requests;
  const sessions=await mapLimit(Array.from({length:160},(_,i)=>i),24,async i=>{
   const session=await loginSession(i%2===0?8099:8100,quotaUser,quotaPass);
   return {i,session};
  });
  const responses=await Promise.all(sessions.map(async ({i,session})=>{
   const res=await extract(i%2===0?8099:8100,session,{localAddress:`127.0.0.${i+2}`});
   return {i,status:res.status,body:res.body.slice(0,160),sessionId:session.sessionId,ip:`127.0.0.${i+2}`};
  }));
  const allowed=responses.filter(r=>r.status===200).length;
  const rejected=responses.filter(r=>r.status!==200);
  const calls=fakeDelta(before);
  const hash=redisHash();
  assert.equal(allowed,150,'全局应恰 150 获准');
  assert.equal(rejected.length,10);
  assert.ok(rejected.every(r=>r.body.includes('今日模型额度已用完')),'超额拒绝应保持原中文提示');
  assert.equal(calls,150,'实际模型调用数应等于获准数');
  assert.equal(hash.total,'150');
  assert.equal(Number(sql('select count(*) from audit_quota_day')),1);
  const serialized=JSON.stringify(hash);
  assert.ok(!serialized.includes('127.0.0.'),'Redis hash 不应包含原始 IP');
  for(const sample of responses.slice(0,5))assert.ok(!serialized.includes(sample.sessionId),'Redis hash 不应包含原始 session');
  result.scenarios.global150={requests:160,allowed,rejected:rejected.length,fakeModelCalls:calls,redisTotal:hash.total,hashFieldCount:Object.keys(hash).length,errorSamples:[...new Set(rejected.map(r=>r.body))]};
  save();
 }

 // ---- IP limit 20 shared across two instances ----
 {
  resetFixture();
  const before=fake.requests;
  const sessions=await mapLimit(Array.from({length:21},(_,i)=>i),12,async i=>({i,session:await loginSession(i<11?8099:8100,quotaUser,quotaPass)}));
  const responses=await Promise.all(sessions.map(async ({i,session})=>{
   // Spoofed client forwarding headers must not change the trusted server-side remote address.
   const res=await extract(i<11?8099:8100,session,{extraHeaders:{'X-Forwarded-For':`203.0.113.${i+1}`}});
   return {i,status:res.status,body:res.body.slice(0,160)};
  }));
  const allowed=responses.filter(r=>r.status===200).length;
  const rejected=responses.filter(r=>r.status!==200);
  assert.equal(allowed,20);assert.equal(rejected.length,1);
  assert.ok(rejected[0].body.includes('今日模型额度已用完'));
  assert.equal(fakeDelta(before),20);
  assert.equal(redisHash().total,'20');
  result.scenarios.ipLimit20={allowed,rejected:rejected.length,fakeModelCalls:fakeDelta(before),redisTotal:redisHash().total,spoofedXffIgnored:true};
  save();
 }

 // ---- real-time cooldown via HTTP (immediate reject, 5.15s later allow) ----
 {
  resetFixture();
  const before=fake.requests;
  const session=await loginSession(8099,quotaUser,quotaPass);
  const first=await extract(8099,session);
  assert.equal(first.status,200);
  const immediate=await extract(8099,session);
  assertRejected(immediate,'请间隔5秒后再调用','冷却立即拒绝');
  assert.equal(fakeDelta(before),1);
  assert.equal(redisHash().total,'1');
  await sleep(5150);
  const later=await extract(8099,session);
  assert.equal(later.status,200);
  assert.equal(fakeDelta(before),2);
  assert.equal(redisHash().total,'2');
  result.scenarios.cooldownHttp={immediateStatus:immediate.status,immediateMessage:immediate.body.slice(0,120),laterStatus:later.status,fakeModelCalls:fakeDelta(before),redisTotal:redisHash().total};
  save();
 }

 // ---- model failure still consumes quota ----
 {
  resetFixture();
  const before=fake.requests;
  fake.mode='error';
  const session=await loginSession(8099,quotaUser,quotaPass);
  const failed=await extract(8099,session);
  assertRejected(failed,null,'模型失败');
  assert.equal(fakeDelta(before),1);
  assert.equal(redisHash().total,'1');
  const cooldown=await extract(8099,session);
  assertRejected(cooldown,'请间隔5秒后再调用','模型失败后冷却');
  assert.equal(fakeDelta(before),1,'冷却拒绝不得调用模型');
  fake.mode='ok';
  result.scenarios.modelFailure={failureStatus:failed.status,nextStatus:cooldown.status,nextMessage:cooldown.body.slice(0,120),fakeModelCalls:fakeDelta(before),redisTotal:redisHash().total};
  save();
 }

 // ---- Redis timeout via CLIENT PAUSE: fail-closed, no model call, no blind retry ----
 {
  resetFixture();
  const before=fake.requests;
  const session=await loginSession(8099,quotaUser,quotaPass);
  redisCli('CLIENT','PAUSE','1500','ALL');
  const timedOut=await extract(8099,session);
  assertRejected(timedOut,'暂不可用','Redis 超时');
  assert.equal(fakeDelta(before),0,'超时不得调用模型');
  await sleep(2000);
  const totalAfterTimeout=redisHash().total||'0';
  assert.ok(Number(totalAfterTimeout)<=1,'不得重复扣减');
  const recovered=await extract(8099,session);
  assert.equal(recovered.status,200);
  assert.equal(fakeDelta(before),1);
  result.scenarios.redisTimeout={status:timedOut.status,message:timedOut.body.slice(0,160),fakeModelCallsDuringTimeout:0,totalAfterTimeout,recoveredStatus:recovered.status,recoveredFakeModelCalls:fakeDelta(before)};
  save();
 }

 // ---- Redis down fail-closed, health degraded, restart recovery; no local fallback ----
 {
  resetFixture();
  const before=fake.requests;
  const session=await loginSession(8099,quotaUser,quotaPass);
  const sessionB=await loginSession(8100,quotaUser,quotaPass);
  docker('stop',REDIS_CONTAINER);await sleep(800);
  const down1=await extract(8099,session);
  assertRejected(down1,'暂不可用','Redis 下线');
  const down2=await extract(8100,sessionB);
  assertRejected(down2,'暂不可用','Redis 下线不回落本地');
  assert.equal(fakeDelta(before),0);
  const healthDown=JSON.parse((await request(8099,'GET','/health')).body);
  assert.equal(healthDown.status,'healthy');assert.equal(healthDown.quota,'degraded');
  docker('start',REDIS_CONTAINER);await waitRedis();
  const healthUp=await waitQuotaReady(8099);
  await waitQuotaReady(8100);
  assert.equal(healthUp.quota,'ready');
  const recovered=await extract(8099,session);
  assert.equal(recovered.status,200);
  assert.equal(fakeDelta(before),1);
  result.scenarios.redisDown={downStatus:down1.status,downMessage:down1.body.slice(0,160),secondDownStatus:down2.status,healthDown,healthUp,fakeModelCallsWhileDown:0,recoveredStatus:recovered.status,recoveredFakeModelCalls:fakeDelta(before)};
  save();
 }

 // ---- wrong policy / AOF misconfig fail-closed ----
 {
  resetFixture();
  const before=fake.requests;
  const session=await loginSession(8099,quotaUser,quotaPass);
  redisCli('CONFIG','SET','maxmemory-policy','allkeys-lru');
  const badPolicy=await extract(8099,session);
  assertRejected(badPolicy,'暂不可用','Redis 驱逐策略错误');
  const healthBad=JSON.parse((await request(8099,'GET','/health')).body);
  assert.equal(healthBad.quota,'misconfigured');
  assert.equal(fakeDelta(before),0);
  redisCli('CONFIG','SET','maxmemory-policy','noeviction');
  await sleep(100);
  const recoveredPolicy=await extract(8099,session);
  assert.equal(recoveredPolicy.status,200);
  assert.equal(fakeDelta(before),1);
  // appendonly misconfig
  redisCli('CONFIG','SET','appendonly','no');await sleep(200);
  const badAof=await extract(8100,await loginSession(8100,quotaUser,quotaPass));
  assertRejected(badAof,'暂不可用','Redis AOF 关闭');
  assert.equal(fakeDelta(before),1);
  redisCli('CONFIG','SET','appendonly','yes');
  for(let i=0;i<20;i++){if(redisInfo('persistence').aof_enabled==='1')break;await sleep(250);}
  assert.equal(redisInfo('persistence').aof_enabled,'1');
  await waitQuotaReady(8100);
  result.scenarios.misconfig={policyStatus:badPolicy.status,policyMessage:badPolicy.body.slice(0,120),healthBad,recoveredPolicyStatus:recoveredPolicy.status,aofStatus:badAof.status,aofMessage:badAof.body.slice(0,120),fakeModelCalls:fakeDelta(before)};
  save();
 }

 // ---- memory rejection under noeviction ----
 {
  resetFixture();
  const before=fake.requests;
  const s1=await loginSession(8099,quotaUser,quotaPass);
  assert.equal((await extract(8099,s1)).status,200);
  assert.equal(redisHash().total,'1');
  redisCli('CONFIG','SET','maxmemory','100kb');
  const s2=await loginSession(8099,quotaUser,quotaPass);
  const oom=await extract(8099,s2);
  assertRejected(oom,'暂不可用','内存拒绝');
  assert.equal(fakeDelta(before),1);
  redisCli('CONFIG','SET','maxmemory','64mb');
  const s3=await loginSession(8099,quotaUser,quotaPass);
  const recovered=await extract(8099,s3);
  assert.equal(recovered.status,200);
  assert.equal(fakeDelta(before),2);
  assert.equal(redisHash().total,'2','被拒绝调用不得增加计数');
  result.scenarios.memoryRejection={oomStatus:oom.status,oomMessage:oom.body.slice(0,160),recoveredStatus:recovered.status,fakeModelCalls:fakeDelta(before),redisTotal:redisHash().total};
  save();
 }

 // ---- AOF restart preserves counts (not reset) ----
 {
  resetFixture();
  const before=fake.requests;
  const sessions=await Promise.all([0,1,2].map(()=>loginSession(8099,quotaUser,quotaPass)));
  for(const s of sessions)assert.equal((await extract(8099,s)).status,200);
  assert.equal(redisHash().total,'3');
  const epochBefore=redisHash().epoch;
  const dayBefore=redisHash().day;
  docker('restart',REDIS_CONTAINER);await waitRedis();
  const hashAfterRestart=redisHash();
  assert.equal(hashAfterRestart.total,'3','AOF 重启后当日计数不得重置');
  assert.equal(hashAfterRestart.epoch,epochBefore);
  assert.equal(hashAfterRestart.day,dayBefore);
  assert.equal(redisInfo('persistence').aof_enabled,'1');
  const s4=await loginSession(8100,quotaUser,quotaPass);
  assert.equal((await extract(8100,s4)).status,200);
  assert.equal(redisHash().total,'4');
  assert.equal(fakeDelta(before),4);
  result.scenarios.restartAof={totalAfterRestart:hashAfterRestart.total,aofEnabled:redisInfo('persistence').aof_enabled,totalAfterNextCall:redisHash().total,fakeModelCalls:fakeDelta(before)};
  save();
 }

 // ---- Redis data loss detected via PG control marker; blocks current UTC day ----
 {
  const before=fake.requests;
  const dayRows=Number(sql('select count(*) from audit_quota_day'));
  redisCli('DEL','freight:{modelquota}');
  const s1=await loginSession(8099,quotaUser,quotaPass);
  const blocked1=await extract(8099,s1);
  assertRejected(blocked1,'暂不可用','数据丢失');
  const s2=await loginSession(8100,quotaUser,quotaPass);
  const blocked2=await extract(8100,s2);
  assertRejected(blocked2,'暂不可用','数据丢失持续阻断');
  assert.equal(fakeDelta(before),0);
  assert.equal(redisHash().total,undefined,'阻断期间不得重建当日计数');
  result.scenarios.dataLoss={blockedStatus:blocked1.status,blockedMessage:blocked1.body.slice(0,160),secondBlockedStatus:blocked2.status,dayRows,fakeModelCalls:0,redisHash:redisHash()};
  save();
 }

 // ---- PDF fallback + original preserved + text rejected while shared quota unavailable ----
 {
  const before=fake.requests;
  const session=await loginSession(8099,quotaUser,quotaPass);
  const textRejected=await extract(8099,session);
  assertRejected(textRejected,'暂不可用','文本接口不可伪造成功');
  const pdfPath='fixtures/realistic-20261214/运输服务合同-旧费率期.pdf';
  const pdf=readFileSync(pdfPath);
  const form=new FormData();
  form.append('file',new Blob([pdf],{type:'application/pdf'}),'contract.pdf');
  const upload=await fetch('http://127.0.0.1:8099/api/tariffs/extract-file',{method:'POST',headers:{Cookie:session.cookie,[session.csrfHeader]:session.csrf},body:form});
  const uploadText=await upload.text();
  assert.equal(upload.status,200,`PDF 原件应保留并转人工: ${upload.status} ${uploadText.slice(0,200)}`);
  const uploadJson=JSON.parse(uploadText);
  assert.ok(String(uploadJson.warning||'').includes('自动提取失败，原件已保留'),'应返回人工录入提示');
  const candidateId=uploadJson.id;
  assert.ok(candidateId);
  const source=await request(8099,'GET',`/api/tariffs/candidates/${candidateId}/source`,{headers:{Cookie:session.cookie}});
  assert.equal(source.status,200);
  assert.equal(sha(source.buffer),sha(pdf),'原件字节应完整保留');
  assert.equal(fakeDelta(before),0,'配额不可用不得调用模型');
  result.scenarios.pdfFallback={textRejectedStatus:textRejected.status,textRejectedMessage:textRejected.body.slice(0,140),uploadStatus:upload.status,warning:uploadJson.warning,candidateId,sourceShaMatches:true,fakeModelCalls:0};
  save();
  resetFixture();
 }

 // ---- metrics / privacy / logs ----
 {
  resetFixture();
  const before=fake.requests;
  const session=await loginSession(8099,quotaUser,quotaPass);
  assert.equal((await extract(8099,session)).status,200);
  assert.equal((await extract(8099,session)).status!==200,true);
  const basic='Basic '+Buffer.from(`${adminUser}:${adminPass}`).toString('base64');
  const prom=await request(8099,'GET','/actuator/prometheus',{headers:{Authorization:basic}});
  assert.equal(prom.status,200);
  const lines=prom.body.split('\n').filter(l=>l.startsWith('audit_quota_calls_total'));
  assert.ok(lines.length>0,'应暴露低基数配额指标');
  assert.ok(lines.some(l=>l.includes('mode="shared"')&&l.includes('outcome="allowed"')));
  assert.ok(lines.some(l=>l.includes('reason="COOLDOWN"')));
  assert.ok(lines.every(l=>!/(ip|session|tenant|space)=/.test(l)),'指标不得含高基数身份标签');
  const hash=redisHash();
  assert.ok(!JSON.stringify(hash).includes(session.sessionId));
  const logA=readFileSync(appA.logFile,'utf8'),logB=readFileSync(appB.logFile,'utf8');
  assert.ok(!logA.includes(session.sessionId),'日志不得包含原始 session');
  assert.ok(!logB.includes(session.sessionId),'日志不得包含原始 session');
  result.scenarios.metricsPrivacy={metricLines:lines.slice(0,12),redisHashFields:Object.keys(hash),logsContainRawSession:false,fakeModelCalls:fakeDelta(before)};
  save();
 }

 // ---- local mode with unreachable Redis + no model key still works (no Redis dependency) ----
 {
  const localApp=startApp(8101,{'audit.quota.mode':'local','audit.quota.key-secret':'','spring.data.redis.port':56399,'audit.model-key':''},'web-local');
  const health=await waitHealth(8101);
  assert.equal(health.quota,'local');assert.equal(health.quota_mode,'local');assert.equal(health.model_available,false);
  const localSession=await loginSession(8101,quotaUser,quotaPass);
  const extractRes=await extract(8101,localSession);
  assert.notEqual(extractRes.status,200);
  assert.ok(!extractRes.body.includes('模型配额服务暂不可用'),'local 模式不得受共享配额不可用影响');
  await stopApp(localApp);
  result.scenarios.localMode={health,extractStatus:extractRes.status,extractMessage:extractRes.body.slice(0,160)};
  save();
 }

 // ---- misconfigured shared secret: starts but rejects protected calls ----
 {
  const badSecretApp=startApp(8103,{'audit.quota.key-secret':''},'web-bad-secret');
  const health=await waitHealth(8103);
  assert.equal(health.quota,'misconfigured');
  const session=await loginSession(8103,quotaUser,quotaPass);
  const before=fake.requests;
  const res=await extract(8103,session);
  assertRejected(res,'暂不可用','共享密钥缺失');
  assert.equal(fakeDelta(before),0);
  await stopApp(badSecretApp);
  result.scenarios.missingSecret={health,status:res.status,message:res.body.slice(0,160),fakeModelCalls:0};
  save();
 }

 // ---- invalid quota mode fails fast at startup ----
 {
  const invalidApp=startApp(8102,{'audit.quota.mode':'bogus'},'web-invalid-mode');
  const deadline=Date.now()+30000;
  while(!invalidApp.exited&&Date.now()<deadline)await sleep(200);
  assert.equal(invalidApp.exited,true,'非法模式应启动失败');
  assert.notEqual(invalidApp.exitCode,0);
  const log=readFileSync(invalidApp.logFile,'utf8');
  assert.ok(log.includes('audit.quota.mode'),'启动失败应说明非法模式');
  result.scenarios.invalidMode={exitCode:invalidApp.exitCode,logFragment:'audit.quota.mode'};
  save();
 }

 result.finished=new Date().toISOString();
 save();
 console.log(JSON.stringify({output:OUT,scenarios:Object.fromEntries(Object.entries(result.scenarios).map(([k,v])=>[k,Object.fromEntries(Object.entries(v).filter(([kk])=>!['healthA','healthB','healthDown','healthUp','health','metricLines'].includes(kk)))])),checks:result.checks},null,2));
}catch(error){
 result.error=error.stack||String(error);save();
 console.error('ACCEPTANCE FAILED:',error.stack||error);
 process.exitCode=1;
}finally{
 await stopAll();
 if(fake.server)await new Promise(resolve=>fake.server.close(resolve));
 if(adminUser){try{sql(`update app_user set role='OWNER' where username='${adminUser}'`);}catch{}}
}
