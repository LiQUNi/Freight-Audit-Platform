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
const docker=(...args)=>execFileSync('docker',args,{encoding:'utf8'}).trim();
const query=(db,q)=>execFileSync('docker',['exec','-i','audit-v3-pg','psql','-U','freight','-d',db,'-At','-v','ON_ERROR_STOP=1'],{input:q,encoding:'utf8'}).trim();
const pause=ms=>new Promise(r=>setTimeout(r,ms));
const counts="select json_build_object('datasets',(select count(*) from dataset),'runs',(select count(*) from audit_run),'results',(select count(*) from shipment_result),'cases',(select count(*) from dispute_case),'refunds',(select count(*) from refund_entry),'payments',(select coalesce(sum(amount),0) from refund_entry))::text";
try{
 const p=await register(names[0]);const beforeFinance=query('audit_v3',"select coalesce(md5(string_agg(concat(case_id,reference,amount),'' order by id)),'empty') from refund_entry");
 const source=JSON.parse(readFileSync('fixtures/parcel/dataset.json','utf8'));
 const byId=new Map();source.statements.flatMap(s=>s.lines).forEach(l=>byId.set(l.trackingId,[...(byId.get(l.trackingId)||[]),l]));
 const shipments=[],lines=[],size=4000;
 for(let i=0;i<size;i++){const s=source.shipments[i%source.shipments.length],trackingId='RESILIENCE-'+i;shipments.push({...s,trackingId});for(const l of byId.get(s.trackingId)||[])lines.push({...l,trackingId,lineId:'RES-L-'+lines.length})}
 const input={...source,name:'Synthetic recovery '+randomUUID(),shipments,statements:[{statementId:'RES',lines}]};
 const bytes=Buffer.from(JSON.stringify(input));assert(bytes.length<2*1024*1024);
 const upload=await p.request.post(base+'/datasets/import',{headers:await csrf(p),multipart:{file:{name:'resilience.json',mimeType:'application/json',buffer:bytes}}});assert(upload.ok());
 const datasetId=new URL(upload.url()).searchParams.get('dataset');assert(datasetId);
 const launch=await p.request.post(base+'/runs',{headers:await csrf(p),form:{datasetId}});assert(launch.ok());
 const run=new URL(launch.url()).searchParams.get('run');assert(run);
 let state;
 for(let i=0;i<150;i++){
  state=(await (await p.request.get(base+'/api/runs')).json()).find(r=>r.id===run);
  if(state.status==='RUNNING'&&state.completed_count>=100&&state.completed_count<size)break;
  if(state.status==='COMPLETED')throw Error('Task completed before kill, no fault was injected');
  await pause(5)
 }
 assert(state.status==='RUNNING'&&state.completed_count>=100&&state.completed_count<size);
 report.observedBeforeKill=state.completed_count;report.jar=docker('exec','audit-v3-web','sha256sum','/app/app.jar').split(' ')[0];
 docker('kill','--signal','KILL','audit-v3-web');const began=Date.now();docker('start','audit-v3-web');
 for(let i=0;i<60;i++){try{if((await fetch(base+'/health')).ok)break}catch{}await pause(1000)}
 await p.goto(base+'/login');await p.fill('[name=username]',names[0]);await p.fill('[name=password]',pw);await click(p,'登录');await p.locator('nav a.active').waitFor();
 state=(await (await p.request.get(base+'/api/runs')).json()).find(r=>r.id===run);assert.equal(state.status,'FAILED');
 assert.equal((await p.request.get(base+'/api/results/'+run)).status(),503);
 assert.equal((await p.request.get(base+'/api/results/'+run+'/page')).status(),503);
 assert.equal((await p.request.get(base+'/export/'+run)).status(),503);
 const restart=await p.request.post(base+'/runs/'+run+'/restart',{headers:await csrf(p)});assert(restart.ok());
 for(let i=0;i<150;i++){state=(await (await p.request.get(base+'/api/runs')).json()).find(r=>r.id===run);if(state.status==='COMPLETED')break;await pause(100)}
 assert.equal(state.status,'COMPLETED');assert.equal(state.completed_count,size);
 const rows=await (await p.request.get(base+'/api/results/'+run)).json();assert.equal(rows.length,size);
 assert.equal(new Set(rows.map(r=>r.trackingId)).size,size);
 assert.equal(beforeFinance,query('audit_v3',"select coalesce(md5(string_agg(concat(case_id,reference,amount),'' order by id)),'empty') from refund_entry"));
 report.recoveryMillis=Date.now()-began;report.finalRows=rows.length;report.duplicates=0;report.financePreserved=true;
 docker('exec','audit-v3-pg','pg_dump','-U','freight','-d','audit_v3','-Fc','-f','/tmp/acceptance.dump');
 docker('cp','audit-v3-pg:/tmp/acceptance.dump','work/v3/acceptance.dump');
 const restored='acceptance_restore_'+Date.now();
 docker('exec','audit-v3-pg','createdb','-U','freight',restored);
 docker('exec','audit-v3-pg','pg_restore','-U','freight','-d',restored,'--exit-on-error','/tmp/acceptance.dump');
 report.beforeBackup=JSON.parse(query('audit_v3',counts));report.afterRestore=JSON.parse(query(restored,counts));
 assert.deepEqual(report.beforeBackup,report.afterRestore);
 report.restoreDatabase=restored;
 const current=JSON.parse(query('audit_v3',"select json_agg(version order by installed_rank) from flyway_schema_history where success"));
 report.migrations=current;report.backupRestored=true;
 const traces=await (await fetch('http://127.0.0.1:8092/api/traces?service=java-freight-audit&limit=20')).json();
 assert(traces.data.length>0);report.traceSamples=traces.data.length;
 writeFileSync(output+'/traces.json',JSON.stringify(traces));
 report.passed=true;console.log('Actual process kill, checkpoint recovery, backup restore and trace verified');
}finally{save();await browser.close()}

