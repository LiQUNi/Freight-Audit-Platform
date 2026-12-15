import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),errors=[],pw=randomUUID();
const names=['a','b'].map(x=>'check_'+x+'_'+randomUUID().slice(0,8));
const report={base,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function visit(p,path){await p.goto(base+path);await p.locator('nav a.active').waitFor()}
async function click(p,name){await p.getByRole('button',{name,exact:true}).first().click()}
async function register(name){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:768}});
 p.setDefaultTimeout(10000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');
 await p.getByText('立即注册').click();
 for(const [key,val] of Object.entries({username:name,password:pw,confirmPassword:pw}))await p.locator('[name='+key+']').fill(val);
 await click(p,'注册');await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(pw);await click(p,'登录');await p.getByText('开始第一次运费核验').waitFor();return p;
}
async function start(p){
 await click(p,'运行对账');await p.waitForURL(/tasks\?run=/);
 const run=new URL(p.url()).searchParams.get('run');
 await p.locator('a[href="/results?run='+run+'"]').first().click({timeout:35000});
 await p.locator('tbody a').first().waitFor();return run;
}
async function download(p,locator){
 const [file]=await Promise.all([p.waitForEvent('download'),locator.click()]);
 return readFileSync(await file.path(),'utf8')
}
async function csrf(p){const s=await (await p.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken}}
import {execFileSync} from 'node:child_process';
const sql=q=>execFileSync('docker',['exec','-i','audit-v3-pg','psql','-U','freight','-d','audit_v3','-At','-v','ON_ERROR_STOP=1'],{input:q,encoding:'utf8'}).trim();
let ticker;
try{
 const p=await register(names[0]);await click(p,'导入 UPS 合成样例');const sourceRun=await start(p);
 const workspace=await (await p.request.get(base+'/api/workspace')).json();const dataset=workspace.datasets[0].id;
 const data=randomUUID(),run=randomUUID(),sha=randomUUID().replaceAll('-','')+randomUUID().replaceAll('-','');
 sql("begin; insert into dataset(id,name,kind,sha256,body,created_by,space) select '"+data+"','Synthetic query-only benchmark',kind,'"+sha+"',body,'"+names[0]+"',space from dataset where id='"+dataset+"'; insert into audit_run(id,dataset_id,status,rule_version,as_of_date,completed_count,statistics) values('"+run+"','"+data+"','COMPLETED','QUERY-BENCHMARK',current_date,100000,'{}'); insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) select '"+run+"','PERF-'||lpad(i::text,7,'0'),s.currency,s.status,s.recoverable,jsonb_set(s.body,'{trackingId}',to_jsonb('PERF-'||lpad(i::text,7,'0'))) from (select * from shipment_result where run_id='"+sourceRun+"' limit 1) s cross join generate_series(1,100000) i; commit; analyze shipment_result;");
 const cookies=(await p.context().cookies()).map(c=>c.name+'='+c.value).join('; ');
 const request=async i=>{
 const t=performance.now(),response=await fetch(base+'/api/results/'+run+'/page?limit=50&offset='+((i%100)*50),{headers:{Cookie:cookies}});
 assert.equal(response.status,200);const body=await response.json();assert.equal(body.rows.length,50);assert.equal(body.total,100000);
 return +(performance.now()-t).toFixed(2)
 };
 const warmupMillis=60000,durationMillis=300000;
 let next=0,errorsCount=0,phase='warmup';const samples=[];
 ticker=setInterval(()=>console.log('HTTP load '+phase+', samples='+samples.length+', errors='+errorsCount),60000);
 let deadline=performance.now()+warmupMillis;
 await Promise.all(Array.from({length:50},async()=>{while(performance.now()<deadline)await request(next++)}));
 phase='measurement';const began=performance.now();deadline=began+durationMillis;
 await Promise.all(Array.from({length:50},async()=>{while(performance.now()<deadline){const i=next++;try{samples.push(await request(i))}catch(e){errorsCount++;errors.push(e.message)}}}));
 samples.sort((a,b)=>a-b);
 report.passed=errorsCount===0;report.scope='real TCP HTTP, session authentication, PostgreSQL, JSON parsing; 100000 pre-seeded query results, excludes import and batch';
 report.client='Node native fetch, avoids browser automation IPC';report.concurrency=50;report.requests=samples.length+errorsCount;report.warmupMillis=warmupMillis;report.measurementMillis=durationMillis;report.errorsCount=errorsCount;report.elapsedMillis=+(performance.now()-began).toFixed(2);
 report.p50=samples[Math.ceil(samples.length*.5)-1];report.p95=samples[Math.ceil(samples.length*.95)-1];report.p99=samples[Math.ceil(samples.length*.99)-1];report.targetMet=report.p95<=300&&errorsCount===0;report.samples=samples;
 report.explain=sql("explain(analyze,buffers) select body from shipment_result where run_id='"+run+"' order by tracking_id limit 50 offset 4950");
 console.log('HTTP paging P95='+report.p95+' ms');
}finally{clearInterval(ticker);save();await browser.close()}

