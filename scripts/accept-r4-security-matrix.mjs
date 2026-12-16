import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
// R4-06-01: two enterprises, same tracking and same original file, then every
// this-round resource endpoint, revocation and platform scope.
const browser=await chromium.launch(),errors=[],pw=randomUUID();
const names=['a','b','c','d'].map(x=>'check_'+x+'_'+randomUUID().slice(0,8));
const report={base,names,errors,checks:[],denied:{}};
const save=()=>writeFileSync(output+'/security.json',JSON.stringify(report,null,2));
save();
async function visit(p,path){await p.goto(base+path);await p.locator('nav a.active').waitFor({timeout:5000})}
async function click(p,name){await p.getByRole('button',{name,exact:true}).first().click()}
async function register(name){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:768}});
 p.setDefaultTimeout(20000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');await p.getByText('立即注册').click();
 for(const [k,v] of Object.entries({username:name,password:pw,confirmPassword:pw}))await p.locator('[name='+k+']').fill(v);
 await click(p,'注册');await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(pw);await click(p,'登录');await p.getByText('开始第一次运费核验').waitFor();return p;
}
async function csrf(p){const s=await (await p.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken}}
async function post(p,path,form){return p.request.post(base+path,{form,headers:await csrf(p)})}
async function create(p,name){await visit(p,'/organizations');await p.fill('[name=name]',name);await click(p,'创建并切换');await p.getByText('当前空间 · '+name).waitFor()}
async function upload(p,buffer,name,mime){
 await p.goto(base+'/tariffs');await p.locator('#uploadTasks').waitFor();await p.locator('#contractPdf [type=file]').setInputFiles({name,mimeType:mime,buffer});
 const response=p.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await p.locator('#contractPdf button').click();
 const result=await response;assert.equal(result.status(),200,await result.text());return await result.json();
}
async function ready(p,taskId,timeout=120000){
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  const status=await (await p.request.get(base+'/api/tariffs/uploads/'+taskId)).json();
  if(status.status==='READY')return status;
  if(['FAILED','CANCELLED'].includes(status.status))return status;
  await new Promise(r=>setTimeout(r,1000));
 }
 throw new Error('task timeout');
}
async function sampleRun(p){
 await visit(p,'/');await click(p,'导入中美小包合成样例');await click(p,'运行对账');await p.waitForURL(/tasks\?run=/);
 return new URL(p.url()).searchParams.get('run');
}
try{
 const [a,b,c,d]=await Promise.all(names.map(register));
 await create(a,'测试企业甲');await create(b,'测试企业乙');
 // The creator is MANAGER; operations need a LOGISTICS member, matching the page rules.
 await a.fill('[name=username]',names[2]);await click(a,'生成邀请码');
 const codeA=(await a.locator('#invite').getByText(/邀请码/).or(a.locator('#invite:not(:empty)')).first().innerText()).split(' ').at(-1);
 await visit(c,'/organizations');await c.fill('[name=code]',codeA);await click(c,'加入并切换');await c.getByText('当前空间 · 测试企业甲').waitFor();
 await b.fill('[name=username]',names[3]);await click(b,'生成邀请码');
 const codeB=(await b.locator('#invite').getByText(/邀请码/).or(b.locator('#invite:not(:empty)')).first().innerText()).split(' ').at(-1);
 await visit(d,'/organizations');await d.fill('[name=code]',codeB);await click(d,'加入并切换');await d.getByText('当前空间 · 测试企业乙').waitFor();
 report.checks.push('two enterprises + logistics members join');
 // Same original file and same tracking in both enterprises.
 const file=readFileSync('fixtures/r4/documents-v2/holdout/inputs/contract-pdf_text-0.pdf');
 const uploadA=await upload(c,file,'same-contract.pdf','application/pdf');
 const statusA=await ready(c,uploadA.taskId);assert.equal(statusA.status,'READY');const candidate=statusA.id;assert(candidate);
 const uploadB=await upload(d,file,'same-contract.pdf','application/pdf');
 const statusB=await ready(d,uploadB.taskId);assert.equal(statusB.status,'READY');assert.notEqual(statusB.id,candidate);
 const run=await sampleRun(c);await sampleRun(d);
 report.candidate=candidate;report.run=run;
 const pagesBefore=await (await c.request.get(base+'/api/tariffs/candidates/'+candidate+'/pages')).json();
 // Same enterprise manager and member may read; the other enterprise must not.
 assert.equal((await a.request.get(base+'/api/tariffs/candidates/'+candidate+'/pages')).status(),200);
 for(const path of ['/api/tariffs/candidates/'+candidate+'/pages','/api/tariffs/candidates/'+candidate+'/blocks','/api/tariffs/candidates/'+candidate+'/source','/api/tariffs/uploads/'+uploadA.taskId,'/api/results/'+run,'/api/results/'+run+'/page','/api/queue/'+run,'/export/'+run]){
  const response=await d.request.get(base+path);report.denied[path]=response.status();
  assert([403,404].includes(response.status()),path+' returned '+response.status());
 }
 assert([400,403,404].includes((await post(d,'/api/tariffs/uploads/'+uploadA.taskId+'/cancel',{})).status()));
 assert([400,403,404].includes((await post(d,'/api/tariffs/candidates/'+candidate+'/confirm',{version:'1'})).status()));
 assert.equal((await post(d,'/api/organizations/switch',{space:(await (await c.request.get(base+'/api/organizations')).json()).current})).status(),403);
 // Background failure is visible only inside the owning enterprise.
 const broken=Buffer.from('%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n');
 const failed=await upload(c,broken,'broken.pdf','application/pdf');
 const failedStatus=await ready(c,failed.taskId);assert.equal(failedStatus.status,'FAILED');
 let alertsA=[];
 for(let i=0;i<30&&alertsA.length===0;i++){await new Promise(r=>setTimeout(r,1000));alertsA=(await (await c.request.get(base+'/api/alerts')).json()).alerts;}
 const alertsB=(await (await d.request.get(base+'/api/alerts')).json()).alerts;
 assert(alertsA.length>0,'owner should see a failure alert');
 assert.equal(alertsB.length,0,'other enterprise must not see alerts');
 const tracesB=await (await d.request.get(base+'/api/traces?business='+encodeURIComponent(uploadA.taskId))).json();
 assert.equal((tracesB.events||[]).length,0);assert.equal((tracesB.alerts||[]).length,0);
 report.checks.push('candidate/task/source/pages/blocks/alerts/traces cross-enterprise denied');
 // Denied writes leave no side effect in the owner space.
 const pagesAfter=await (await c.request.get(base+'/api/tariffs/candidates/'+candidate+'/pages')).json();
 assert.equal(pagesAfter.length,pagesBefore.length);
 // Revocation removes the member's existing session access.
 await a.reload();a.once('dialog',x=>x.accept());await click(a,'移除');
 await a.waitForResponse(r=>r.url().endsWith('/api/organizations')&&r.request().method()==='GET');
 const revoked={};
 for(const path of ['/api/tariffs/candidates/'+candidate+'/pages','/api/tariffs/candidates/'+candidate+'/source']){
  const response=await c.request.get(base+path);
  revoked[path]={status:response.status(),type:response.headers()['content-type']||''};
  const denied=[401,403,404].includes(response.status())||(response.status()===200&&/text\/html/.test(revoked[path].type));
  assert(denied,path+' leaked '+JSON.stringify(revoked[path]));
 }
 const stale=await post(c,'/api/tariffs/candidates/'+candidate+'/confirm',{version:'1'});
 revoked.confirm=stale.status();assert([400,401,403,404].includes(stale.status()));
 report.revoked=revoked;
 report.checks.push('revocation revokes existing session and stale CSRF');
 report.platformNote='platform admin default access not asserted here; covered by TENANT/RLS tests';
 assert.deepEqual(errors,[]);report.status='PASS';
}catch(e){report.status='FAIL';report.error=e.stack}
finally{save();await browser.close();}
if(report.status!=='PASS'){console.error(report.error);process.exit(1);}
console.log('security matrix passed');
