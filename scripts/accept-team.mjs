import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),errors=[],pw=randomUUID();
const names=['manager','logistics','reviewer','cashier','outsider'].map(x=>'check_'+x+'_'+randomUUID().slice(0,8));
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
async function post(p,path,form){return p.request.post(base+path,{form,headers:await csrf(p)})}
try{
 const [m,l,r,c,o]=await Promise.all(names.map(register));
 await visit(m,'/organizations');await m.fill('[name=name]','协作验收企业');await click(m,'创建并切换');
 await m.getByText('当前空间 · 协作验收企业').waitFor();
 for(const [page,name,role] of [[l,names[1],'LOGISTICS'],[r,names[2],'REVIEWER'],[c,names[3],'CASHIER']]){
  await m.fill('input[name=username][type=text]',name);await m.selectOption('select[name=role]',role);await click(m,'生成邀请码');
  await m.locator('#invite:not(:empty)').waitFor();const code=(await m.locator('#invite').innerText()).split(' ').at(-1);
  await visit(page,'/organizations');await page.fill('[name=code]',code);await click(page,'加入并切换');
  await page.getByText('当前空间 · 协作验收企业').waitFor();
  await m.reload();await m.locator('input[name=username][type=text]').waitFor()
 }
 await visit(l,'/');await click(l,'导入中美小包合成样例');const run=await start(l);
 const results=await (await l.request.get(base+'/api/results/'+run)).json();
 const item=results.find(x=>x.recoverable>=8&&!x.qualityIssues.length);assert(item);
 await l.fill('input[name=q]',item.trackingId);await click(l,'筛选');await l.getByText(item.trackingId,{exact:true}).click();
 await click(l,'创建复核记录');await l.locator('textarea').fill('合成凭证已复核，请审核');await click(l,'保存草稿');
 assert(await l.getByRole('button',{name:'确认并登记提交',exact:true}).isDisabled());
 const state=await (await l.request.get(base+'/api/workspace')).json();const id=state.cases[0].id;
 assert.equal((await post(l,'/cases/'+id+'/submit',{version:'1'})).status(),403);
 await r.goto(base+'/shipments/'+run+'/'+item.trackingId);
 await r.fill('[name=reason]','补齐合同依据');await click(r,'退回补证');await r.getByText(/退回补证 · 补齐合同依据/).waitFor();
 await l.reload();await l.locator('textarea').fill('补齐合同编号和费用行，申请财务复核');await click(l,'保存草稿');
 await r.reload();await click(r,'确认并登记提交');await r.getByText(/当前状态 已登记提交/).waitFor();
 const proof=await download(r,r.getByText('下载函件 TXT'));assert(proof.includes('补齐合同编号'));
 const denied={};
 for(const path of ['/api/results/'+run,'/api/results/'+run+'/page','/api/queue/'+run,'/export/'+run,'/shipments/'+run+'/'+item.trackingId,'/cases/'+id+'/download']){
  const response=await o.request.get(base+path);denied[path]=response.status();assert.equal(response.status(),404)
 }
 const mutations=[['/runs',{datasetId:state.datasets[0].id}],['/runs/'+run+'/restart',{}],['/cases/open',{run,tracking:item.trackingId}],
 ['/cases/'+id+'/draft',{version:'1',draft:'bad'}],['/cases/'+id+'/submit',{version:'1'}],
 ['/api/recovery/'+id+'/decision',{currency:'CNY',reference:'bad',amount:'8',note:'bad'}],
 ['/api/recovery/'+id+'/payment',{currency:'CNY',reference:'bad',amount:'1',note:'bad'}]];
 for(const [path,form] of mutations){
  const response=await post(o,path,form);denied[path]=response.status();assert.equal(response.status(),404)
 }
 await visit(r,'/recovery');await r.locator('.settlement>summary').click();
 const decision=r.locator('form[data-op=decision]');
 for(const [name,value] of Object.entries({amount:'8',reference:'TEAM-DECISION',note:'合成回执'}))await decision.locator('[name='+name+']').fill(value);
 await decision.locator('button').click();await r.locator('.settlement>summary').filter({hasText:'待核销 8.00'}).waitFor();
 assert.equal((await post(r,'/api/recovery/'+id+'/payment',{currency:'CNY',reference:'bad',amount:'1',note:'bad'})).status(),403);
 assert.equal((await post(c,'/api/recovery/'+id+'/decision',{currency:'CNY',reference:'bad',amount:'8',note:'bad'})).status(),403);
 await visit(c,'/recovery');await c.locator('.settlement>summary').click();
 for(const [amount,reference,left] of [['5','TEAM-P1','待核销 3.00'],['3','TEAM-P2','已结清']]){
  const form=c.locator('.settlement>form[data-op=payment]');
  for(const [key,value] of Object.entries({amount,reference,note:'合成到账'}))await form.locator('[name='+key+']').fill(value);
  await form.locator('button').click();await c.locator('.settlement>summary').filter({hasText:left}).waitFor();
 }
 const balance=await (await c.request.get(base+'/api/recovery')).json();assert.equal(balance.cases[0].paid,8);
 await c.screenshot({path:output+'/team-closed.png',fullPage:true});
 assert.deepEqual(errors,[]);report.passed=true;report.foreignAccess=denied;report.balance=balance.cases[0];
 console.log('Team review, correction, settlement and isolation passed');
}finally{save();await browser.close()}

