// S04 FINAL-05: observability, metric safety, log/config secret scan and frozen-source checks.
import {execFileSync} from 'node:child_process';
import {existsSync,readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {registerAndLogin} from './s02d-harness.mjs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';

const OUT=process.env.S04_OUT||'reports/tech-upgrade/S04/20261218124837';
const DIR=OUT+'/security';
mkdirSync(DIR,{recursive:true});
const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const BASE=`http://127.0.0.1:${state.port}`;
const report={synthetic:true,started:new Date().toISOString(),base:BASE,checks:{},metrics:{},logs:{},secrets:{},git:{},database:{}};
const save=()=>writeFileSync(DIR+'/observability-security.json',JSON.stringify(report,null,2));
const sh=(cmd,args,opts={})=>execFileSync(cmd,args,{encoding:'utf8',maxBuffer:64*1024*1024,...opts});
const sql=q=>sh('docker',['exec',state.container,'psql','-q','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-Atc',q]).trim();
const sqlJson=q=>JSON.parse(sql(q));
let adminAuth='';
const sleep=ms=>new Promise(r=>setTimeout(r,ms));

async function fetchText(path,{auth=false,timeout=15000}={}){
 const res=await fetch(BASE+path,{headers:auth?{Authorization:adminAuth}:{},signal:AbortSignal.timeout(timeout)});
 return {status:res.status,text:await res.text()};
}
function parseMetrics(text){
 const lines=text.split(/\r?\n/);
 const families=new Set(),labelKeys=new Set(),labelValues=[];const samples=[];
 for(const line of lines){
  if(!line||line.startsWith('#'))continue;
  const m=line.match(/^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{([^}]*)\})?\s+([^\s]+)/);
  if(!m)continue;
  families.add(m[1].replace(/_(total|bucket|sum|count|max)$/,''));
  samples.push({name:m[1],value:m[3],labels:m[2]||''});
  if(m[2]){
   for(const part of m[2].split(',')){
    const eq=part.indexOf('=');if(eq<0)continue;
    const key=part.slice(0,eq).trim();const raw=part.slice(eq+1).trim().replace(/^"|"$/g,'');
    labelKeys.add(key);labelValues.push({name:m[1],key,value:raw});
   }
  }
 }
 return {families,labelKeys,labelValues,samples,lineCount:lines.length};
}
function collectSecretValues(){
 const values=new Set();
 const add=v=>{if(typeof v==='string'&&v.length>=12)values.add(v);};
 const addObj=o=>{if(!o)return;if(typeof o==='string'){add(o);return;}if(Array.isArray(o)){o.forEach(addObj);return;}if(typeof o==='object')Object.values(o).forEach(addObj);};
 for(const file of ['work/r4/preview/runtime-password.txt','work/r4/preview/users.json','work/tech-upgrade/S02-C/broker-credentials.json','work/s02-d/compose.env','work/s03-d/compose.env','work/s04/migration-secrets.json']){
  if(!existsSync(file))continue;
  const text=readFileSync(file,'utf8').replace(/^\uFEFF/,'');
  try{addObj(JSON.parse(text));}catch{}
  for(const line of text.split(/\r?\n/)){
   if(!line.includes('=')){if(!text.trim().startsWith('{'))add(line.trim());continue;}
   const i=line.indexOf('=');const key=line.slice(0,i);const value=line.slice(i+1);
   if(/PASSWORD|SECRET|USER|KEY/i.test(key))add(value);
  }
 }
 return [...values];
}
const secrets=collectSecretValues();
writeFileSync('work/s04/secret-values.txt',secrets.join('\n')+'\n');

let browser=null;
try{
 // 1. Health and Actuator.
 const health=JSON.parse((await fetchText('/health')).text);
 report.health=health;
 assert.equal(health.status,'healthy');assert.equal(health.database,'up');assert.equal(health.mode,'rabbit');assert.equal(health.scheduling,'ready');assert.ok(['web','all'].includes(health.role));assert.equal(health.model_available,false);
 report.checks.healthHonest=health.model_available===false&&health.quota==='local'&&['web','all'].includes(health.role);
 const actHealth=await fetchText('/actuator/health');
 assert.equal(actHealth.status,200);report.actuatorHealth=JSON.parse(actHealth.text);
 assert.equal(report.actuatorHealth.status,'UP');
 report.checks.actuatorHealthUp=true;

 // 2. Real quota event on final JAR: ordinary account extraction with no model key -> 503, quota metric increments.
 browser=await chromium.launch();
 const username='s04audit_'+randomUUID().slice(0,8),password=randomUUID();
 const client=await registerAndLogin(browser,username,password,BASE);
 const adminUser='s04admin_'+randomUUID().slice(0,8),adminPass=randomUUID();
 const adminClient=await registerAndLogin(browser,adminUser,adminPass,BASE);
 await adminClient.close();
 sql(`update app_user set role='ADMIN' where username='${adminUser}'`);
 adminAuth='Basic '+Buffer.from(`${adminUser}:${adminPass}`).toString('base64');
 const beforeMetrics=parseMetrics((await fetchText('/actuator/prometheus',{auth:true})).text);
 const beforeQuota=Number(beforeMetrics.samples.filter(s=>s.name==='audit_quota_calls_total').reduce((a,s)=>a+Number(s.value),0));
 const extract=await client.page.request.post(BASE+'/api/extract',{headers:await client.csrf(),data:{raw_text:'S04 synthetic observability invoice INV-S04-AUDIT'}});
 assert.equal(extract.status(),503,'无模型密钥应诚实返回 503');
 await client.close();
 const metricsText=(await fetchText('/actuator/prometheus',{auth:true})).text;
 const metrics=parseMetrics(metricsText);
 const afterQuota=Number(metrics.samples.filter(s=>s.name==='audit_quota_calls_total').reduce((a,s)=>a+Number(s.value),0));
 assert.ok(afterQuota>=beforeQuota+1,'真实配额调用应反映在 Prometheus 计数');
 const required=['hikaricp_connections_active','audit_reconciliation_dispatch','audit_reconciliation_publish','audit_reconciliation_confirm','audit_reconciliation_run_duration_seconds','audit_reconciliation_chunk_duration_seconds','audit_reconciliation_queue_depth','audit_reconciliation_queue_age_seconds','audit_reconciliation_outbox_pending','audit_reconciliation_outbox_dead','audit_reconciliation_dispatch_ready','audit_reconciliation_dispatch_dead','audit_reconciliation_active','audit_reconciliation_active_tenants','audit_quota_calls','audit_reconciliation_retry','audit_reconciliation_dead','audit_reconciliation_lease_lost'];
 const present=required.filter(name=>[...metrics.families].some(f=>f===name||f.startsWith(name)));
 report.metrics={lineCount:metrics.lineCount,familyCount:metrics.families.size,requiredPresent:present,requiredMissing:required.filter(v=>!present.includes(v)),labelKeys:[...metrics.labelKeys].sort(),quotaBefore:beforeQuota,quotaAfter:afterQuota,customFamilies:[...metrics.families].filter(v=>v.startsWith('audit_')||v.startsWith('freight_')).sort()};
 assert.deepEqual(report.metrics.requiredMissing,[],'关键可观测性指标缺失');
 const forbiddenLabelKeys=/(^|_)(tenant|space|user|username|session|contract|tracking|email|token|password|secret|credential|api_?key)(_|$)/i;
 const badKeys=[...metrics.labelKeys].filter(k=>forbiddenLabelKeys.test(k));
 const uuidRe=/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;
 const badValues=metrics.labelValues.filter(v=>forbiddenLabelKeys.test(v.key)||v.value.includes('user:')||uuidRe.test(v.value)||v.value.includes(username));
 report.metrics.forbiddenLabelKeys=badKeys;report.metrics.highCardinalityOrPiiLabelValues=badValues.slice(0,20);
 assert.deepEqual(badKeys,[],'指标标签不得包含租户/PII 键');
 assert.deepEqual(badValues,[],'指标标签值不得包含租户/UUID/PII');
 report.checks.metricsRealAndLowCardinality=true;

 // 3. Real business events and alert lifecycle rows from final-JAR runs.
 const events=sqlJson(`select json_build_object('total',count(*),'actions',coalesce(json_agg(distinct action),'[]'::json)) from audit_event`);
 const alerts=sqlJson(`select json_build_object('total',count(*),'open',count(*) filter(where state='OPEN'),'ack',count(*) filter(where state='ACKNOWLEDGED'),'resolved',count(*) filter(where state='RESOLVED'),'codes',coalesce(json_agg(distinct code),'[]'::json)) from audit_alert`);
 const outbox=sqlJson(`select json_build_object('sent',count(*) filter(where status='SENT'),'pending',count(*) filter(where status='PENDING'),'sending',count(*) filter(where status='SENDING'),'dead',count(*) filter(where status='DEAD')) from reconciliation_outbox`);
 const dispatches=sqlJson(`select json_build_object('done',count(*) filter(where state='DONE'),'dead',count(*) filter(where state='DEAD'),'ready',count(*) filter(where state='READY'),'claimed',count(*) filter(where state='CLAIMED')) from reconciliation_dispatch`);
 const runs=sqlJson(`select json_build_object('completed',count(*) filter(where status='COMPLETED'),'cancelled',count(*) filter(where status='CANCELLED'),'failed',count(*) filter(where status='FAILED'),'queued',count(*) filter(where status='QUEUED'),'running',count(*) filter(where status='RUNNING')) from audit_run`);
 report.database={events,alerts,outbox,dispatches,runs};
 assert.ok(events.total>0&&events.actions.length>0,'应有真实业务事件');
 assert.ok(alerts.total>0,'最终构建验收应包含真实告警记录');
 assert.ok(outbox.sent>0,'最终构建应有真实消息发送记录');
 report.checks.eventsAndAlertsObservable=true;

 // 4. Secret scans: tracked git files, preview logs, sensitive filenames.
 let gitLeak='';try{gitLeak=sh('git',['grep','-n','-F','-f','work/s04/secret-values.txt','--','.']);}catch(error){gitLeak='';}
 const logFiles=['work/r4/preview/app.log','work/r4/preview/error.log','work/r4/preview/bootstrap.log'].filter(existsSync);
 const logLeaks=[];
 for(const file of logFiles){const text=readFileSync(file,'utf8');for(const secret of secrets){if(text.includes(secret))logLeaks.push({file,match:'known-secret'});}}
 const patternHits=[];
 const patterns={cookie:/JSESSIONID=/i,authHeader:/Authorization:\s*Basic/i,deepseekKey:/DEEPSEEK_API_KEY\s*=\s*[^\s"']+/i,skToken:/sk-[A-Za-z0-9_-]{16,}/,privateKey:/BEGIN (?:RSA |EC )?PRIVATE KEY/,rawModelText:/raw_text|prompt\s*[:=]/i};
 for(const file of logFiles){const text=readFileSync(file,'utf8');for(const [name,re] of Object.entries(patterns)){if(re.test(text))patternHits.push({file,pattern:name});}}
 let trackedSensitive=[];try{trackedSensitive=sh('git',['ls-files']).split(/\r?\n/).filter(f=>/(^|\/)(\.env|.*password.*\.txt|users\.json|.*credentials.*\.json|compose\.env|secret-values\.txt)$/i.test(f));}catch{}
 report.secrets={trackedSecretLeak:gitLeak?gitLeak.split(/\r?\n/).slice(0,20):[],logSecretLeaks:logLeaks,logPatternHits:patternHits,trackedSensitiveFiles:trackedSensitive,knownSecretValuesChecked:secrets.length,logsChecked:logFiles};
 assert.equal(gitLeak,'','跟踪文件不得包含已知密钥');
 assert.deepEqual(logLeaks,[],'预览日志不得泄漏已知密钥/会话');
 assert.deepEqual(patternHits,[],'预览日志不得出现会话/密钥/模型原文模式');
 assert.deepEqual(trackedSensitive,[],'仓库不得跟踪凭据文件');
 report.checks.noSecretOrSessionLeak=true;

 // 5. Frozen source/eval unchanged and migration immutability.
 const sourceDiff=sh('git',['diff','--name-only','HEAD','--','src','fixtures','pom.xml','Dockerfile.jar','compose.s02-d.yml','compose.s03.yml']).trim();
 report.git={head:sh('git',['rev-parse','HEAD']).trim(),sourceDiff:sourceDiff?sourceDiff.split(/\r?\n/):[],fixturesTree:null};
 try{report.git.fixturesTree=sh('git',['rev-parse','HEAD:fixtures/r4']).trim();}catch{}
 assert.equal(sourceDiff,'','业务源码、迁移与冻结样本不得改动');
 report.checks.frozenSourceAndFixturesUnchanged=true;

 report.passed=true;report.finished=new Date().toISOString();save();
 console.log(JSON.stringify({out:DIR,passed:true,checks:report.checks,metrics:{requiredPresent:present.length,labelKeys:report.metrics.labelKeys.length,quotaBefore:beforeQuota,quotaAfter:afterQuota},database:report.database,secrets:{checked:secrets.length,logs:logFiles.length,leaks:0},git:report.git},null,2));
}catch(error){
 report.passed=false;report.error=error.stack||String(error);save();console.error('S04 OBSERVABILITY/SECURITY AUDIT FAILED:',error.stack||error);process.exitCode=1;
}finally{
 try{if(browser)await browser.close();}catch{}
}
