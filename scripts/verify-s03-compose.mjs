// S03-D isolated Compose deployment verification: two web containers share model quota, Redis fault/persistence, explicit local rollback.
import {execFileSync} from 'node:child_process';
import {existsSync,readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {randomBytes,randomUUID} from 'node:crypto';
import http from 'node:http';
import assert from 'node:assert/strict';

const ENV_FILE='work/s03-d/compose.env';
const COMPOSE=['compose','-p','freight-audit-s03','-f','compose.s03.yml','--env-file',ENV_FILE];
const BASE_A='http://127.0.0.1:8090',BASE_B='http://127.0.0.1:8091';
const ts=new Date().toISOString().replace(/[-:.TZ]/g,'').slice(0,14);
const OUT=`reports/tech-upgrade/S03-D/${ts}/compose`;
mkdirSync(OUT,{recursive:true});
mkdirSync('work/s03-d',{recursive:true});
const report={started:new Date().toISOString(),out:OUT,steps:{},checks:{}};
const save=()=>writeFileSync(`${OUT}/verification.json`,JSON.stringify(report,null,2));
const sh=(cmd,args,opts={})=>execFileSync(cmd,args,{encoding:'utf8',maxBuffer:64*1024*1024,...opts});
const compose=(...args)=>sh('docker',[...COMPOSE,...args]);
const composeText=(...args)=>{try{return compose(...args);}catch(error){return String(error.stdout||'')+String(error.stderr||'')+String(error.message||'');}};
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const secret=()=>randomBytes(24).toString('hex');
if(!existsSync(ENV_FILE)){
 const lines={
  S03_DB_PORT:'55443',S03_RABBIT_PORT:'56798',S03_REDIS_PORT:'56380',S03_WEB_PORT:'8090',S03_WEB2_PORT:'8091',
  S03_OWNER_PASSWORD:secret(),S03_RUNTIME_PASSWORD:secret(),S03_BROKER_USER:'s03_broker',S03_BROKER_PASSWORD:secret(),
  S03_REDIS_PASSWORD:secret(),S03_QUOTA_KEY_SECRET:secret(),
  S03_ADMIN_PASSWORD:secret(),S03_REVIEWER_PASSWORD:secret(),S03_VIEWER_PASSWORD:secret()
 };
 writeFileSync(ENV_FILE,Object.entries(lines).map(([k,v])=>`${k}=${v}`).join('\n')+'\n');
}
const env=Object.fromEntries(readFileSync(ENV_FILE,'utf8').split(/\r?\n/).filter(l=>l.includes('=')).map(l=>{const i=l.indexOf('=');return [l.slice(0,i),l.slice(i+1)];}));

function request(base,method,path,{headers={},body=null}={}){
 const url=new URL(path,base);
 return new Promise((resolve,reject)=>{
  const req=http.request({host:url.hostname,port:url.port,path:url.pathname+url.search,method,headers},res=>{
   const chunks=[];res.on('data',c=>chunks.push(c));res.on('end',()=>{
    const buffer=Buffer.concat(chunks);resolve({status:res.statusCode,setCookies:res.headers['set-cookie']||[],body:buffer.toString('utf8')});
   });
  });
  req.setTimeout(30000,()=>req.destroy(new Error('request timeout')));
  req.on('error',reject);if(body!==null)req.write(body);req.end();
 });
}
const cookiesFrom=res=>res.setCookies.map(c=>c.split(';')[0]);
const csrfOf=html=>{const m=html.match(/name="_csrf"[^>]*value="([^"]+)"/);if(!m)throw Error('缺少CSRF');return m[1];};
async function registerUser(base,username,password){
 let res=await request(base,'GET','/register');let cookie=cookiesFrom(res).join('; ');const csrf=csrfOf(res.body);
 res=await request(base,'POST','/register',{headers:{'Content-Type':'application/x-www-form-urlencoded',Cookie:cookie},
  body:new URLSearchParams({username,password,confirmPassword:password,_csrf:csrf}).toString()});
 assert.equal(res.status,302,`注册失败 ${username} ${res.status}`);
}
async function loginSession(base,username,password){
 let res=await request(base,'GET','/login');let cookie=cookiesFrom(res).join('; ');const csrf=csrfOf(res.body);
 res=await request(base,'POST','/login',{headers:{'Content-Type':'application/x-www-form-urlencoded',Cookie:cookie},
  body:new URLSearchParams({username,password,_csrf:csrf}).toString()});
 assert.equal(res.status,302,`登录失败 ${username} ${res.status}`);
 const set=cookiesFrom(res);if(set.length)cookie=set.join('; ');
 const session=await request(base,'GET','/api/session',{headers:{Cookie:cookie}});assert.equal(session.status,200);
 const parsed=JSON.parse(session.body);return {cookie,csrf:parsed.csrfToken,csrfHeader:parsed.csrfHeader};
}
async function extract(base,session){
 return request(base,'POST','/api/extract',{headers:{'Content-Type':'application/json',Cookie:session.cookie,[session.csrfHeader]:session.csrf},
  body:JSON.stringify({raw_text:'Synthetic invoice for S03-D compose. Invoice INV-S03D. Carrier CN. Item S03D0000001 weight 500 base 10.00.'})});
}
async function waitUntil(fn,{timeout=180000,interval=500,label='condition'}={}){
 const deadline=Date.now()+timeout;let last=null;
 while(Date.now()<deadline){try{const value=await fn();if(value)return value;last=value;}catch(error){last=error.message;}await sleep(interval);}
 throw Error(`${label} 超时: ${typeof last==='string'?last:JSON.stringify(last)}`);
}
async function health(base){return request(base,'GET','/health').then(r=>r.status===200?JSON.parse(r.body):{status:r.status});}
function pgId(){return compose('ps','-q','postgres').trim().split(/\r?\n/)[0];}
function redisId(){return compose('ps','-q','redis').trim().split(/\r?\n/)[0];}
const sql=q=>sh('docker',['exec',pgId(),'psql','-q','-U','freight','-d','audit_s03','-v','ON_ERROR_STOP=1','-Atc',q]).trim();
const redis=(...args)=>sh('docker',['exec','-e',`REDISCLI_AUTH=${env.S03_REDIS_PASSWORD}`,redisId(),'redis-cli','--no-auth-warning',...args]).trim();
function redisHash(){const out=redis('HGETALL','freight:{modelquota}');if(!out)return {};const lines=out.split(/\r?\n/);const map={};for(let i=0;i+1<lines.length;i+=2)map[lines[i]]=lines[i+1];return map;}

let localName='freight-audit-s03-web-local';
try{
 report.steps.up=compose('up','-d','--build').slice(-3000);
 const migrateId=compose('ps','-aq','migrate').trim().split(/\r?\n/)[0];
 assert.ok(migrateId);
 const migrated=await waitUntil(()=>{const state=JSON.parse(sh('docker',['inspect',migrateId]))[0].State;
  if(state.Status==='exited'){assert.equal(state.ExitCode,0,'迁移必须成功退出');return true;}return false;},{timeout:180000,interval:500,label:'migrate exit 0'});
 assert.equal(migrated,true);
 report.checks.migrationSucceeded=true;
 const [healthA,healthB]=await Promise.all([
  waitUntil(async()=>{const h=await health(BASE_A);return h.status==='healthy'&&h.database==='up'&&h.quota==='ready'&&h.quota_mode==='shared'?h:false;},{timeout:180000,label:'web quota ready'}),
  waitUntil(async()=>{const h=await health(BASE_B);return h.status==='healthy'&&h.database==='up'&&h.quota==='ready'&&h.quota_mode==='shared'?h:false;},{timeout:180000,label:'web2 quota ready'})
 ]);
 report.steps.initialHealth={a:healthA,b:healthB};
 assert.equal(healthA.role,'web');assert.equal(healthB.role,'web');assert.equal(healthA.model_available,false);
 assert.equal(Number(sql("select max(version::int) from flyway_schema_history")),49);
 assert.equal(sql("select has_table_privilege('audit_s03_runtime','audit_quota_day','SELECT') and has_table_privilege('audit_s03_runtime','audit_quota_day','INSERT')"),'t');
 assert.equal(sql("select rolsuper or rolbypassrls from pg_roles where rolname='audit_s03_runtime'"),'f');
 const sessions=sql("select coalesce(string_agg(distinct usename,','),'') from pg_stat_activity where datname='audit_s03' and usename is not null and pid<>pg_backend_pid()");
 report.databaseSessions=sessions;
 assert.ok(sessions.includes('audit_s03_runtime'),'应用必须使用 runtime 角色');
 assert.ok(!sessions.split(',').includes('freight'),'应用不得使用 owner 连接');
 report.checks.runtimeRoleOnly=true;
 const redisInspect=JSON.parse(sh('docker',['inspect',redisId()]))[0];
 assert.equal(redisInspect.Config.Labels['audit.scope'],'s03-isolated');
 assert.equal(redis('CONFIG','GET','maxmemory-policy').split(/\r?\n/)[1],'noeviction');
 assert.equal(redis('CONFIG','GET','appendonly').split(/\r?\n/)[1],'yes');
 assert.ok(redisInspect.Mounts.some(m=>m.Destination==='/data'&&m.Type==='volume'&&m.Name),'Redis 必须使用独立持久卷');
 report.redis={maxmemoryPolicy:'noeviction',appendonly:'yes',volume:redisInspect.Mounts.find(m=>m.Destination==='/data').Name};
 report.checks.redisPersistenceConfig=true;
 // Clean quota fixture on isolated deployment only.
 redis('DEL','freight:{modelquota}');sql('delete from audit_quota_day');
 const username='s03d_compose_'+randomUUID().slice(0,8),password=randomUUID();
 await registerUser(BASE_A,username,password);
 const sessionA=await loginSession(BASE_A,username,password);
 const sessionB=await loginSession(BASE_B,username,password);
 const a1=await extract(BASE_A,sessionA);
 assert.equal(a1.status,503,'无模型密钥时应在配额通过后失败于模型配置');
 assert.equal(redisHash().total,'1','容器 A 调用应共享计数');
 const b1=await extract(BASE_B,sessionB);
 assert.equal(b1.status,503);
 assert.equal(redisHash().total,'2','容器 B 调用应在同一共享计数上递增');
 report.steps.sharedQuota={aStatus:a1.status,bStatus:b1.status,redisTotal:redisHash().total};
 report.checks.twoContainersShareQuota=true;
 // Redis fault: fail-closed without fallback; web query remains healthy.
 compose('stop','redis');await sleep(800);
 const degraded=await waitUntil(async()=>{const h=await health(BASE_A);return h.status==='healthy'&&h.database==='up'&&h.quota==='degraded'?h:false;},{timeout:15000,label:'quota degraded'});
 const down=await extract(BASE_A,sessionA);
 assert.notEqual(down.status,503,'配额故障应返回配额不可用而不是进入模型配置');
 assert.ok(down.body.includes('模型配额服务暂不可用'),down.body.slice(0,160));
 const downB=await extract(BASE_B,sessionB);
 assert.ok(downB.body.includes('模型配额服务暂不可用'));
 report.steps.redisFault={degraded,downStatus:down.status,downBody:down.body.slice(0,160),downBStatus:downB.status};
 report.checks.redisFaultFailClosed=true;
 compose('start','redis');
 await waitUntil(async()=>{const h=await health(BASE_A);return h.quota==='ready'?h:false;},{timeout:30000,label:'quota recovered'});
 await waitUntil(async()=>{const h=await health(BASE_B);return h.quota==='ready'?h:false;},{timeout:30000,label:'quota recovered b'});
 assert.equal(redisHash().total,'2','Redis 重启后 AOF 应保留共享计数');
 const afterRecovery=await extract(BASE_A,sessionA);
 assert.equal(afterRecovery.status,503);
 assert.equal(redisHash().total,'3');
 report.steps.redisRecovery={total:redisHash().total,status:afterRecovery.status};
 report.checks.redisRecoveryKeepsCount=true;
 // Explicit rollback rehearsal: stop instances, start one web with local mode, verify no Redis dependency and no data loss.
 compose('stop','web','web2','worker');
 sh('docker',['rm','-f',localName],{stdio:'ignore'});
 composeText('run','-d','--no-deps','--service-ports','--name',localName,'-e','MODEL_QUOTA_MODE=local','-e','MODEL_QUOTA_KEY_SECRET=','web');
 const localHealth=await waitUntil(async()=>{const h=await health(BASE_A);return h.status==='healthy'&&h.database==='up'&&h.quota==='local'&&h.quota_mode==='local'?h:false;},{timeout:120000,label:'local rollback health'});
 const localSession=await loginSession(BASE_A,username,password);
 const localCall=await extract(BASE_A,localSession);
 assert.equal(localCall.status,503,'local 模式应回到模型配置错误而非配额不可用');
 assert.ok(!localCall.body.includes('模型配额服务暂不可用'));
 assert.equal(redisHash().total,'3','local 模式不得改动共享 Redis 计数');
 report.steps.rollback={localHealth,status:localCall.status,body:localCall.body.slice(0,160),redisTotal:redisHash().total};
 report.checks.explicitLocalRollback=true;
 sh('docker',['stop',localName],{stdio:'ignore'});
 sh('docker',['rm','-f',localName],{stdio:'ignore'});
 report.passed=true;
}catch(error){
 report.passed=false;report.error=error.stack||String(error);console.error('COMPOSE VERIFY FAILED:',error.stack||error);
}finally{
 try{sh('docker',['rm','-f',localName],{stdio:'ignore'});}catch{}
 report.steps.ps=composeText('ps');
 report.steps.down=composeText('down');
 const volumes=sh('docker',['volume','ls','--format','{{.Name}}']).split(/\r?\n/).filter(v=>v.startsWith('freight-audit-s03_'));
 report.retainedVolumes=volumes;
 report.checks.volumesRetained=volumes.includes('freight-audit-s03_s03-redis-data')&&volumes.includes('freight-audit-s03_s03-pg-data');
 report.finished=new Date().toISOString();
 save();
 console.log(JSON.stringify({out:OUT,passed:report.passed,error:report.error,checks:report.checks,retainedVolumes:volumes},null,2));
 process.exit(report.passed?0:1);
}
