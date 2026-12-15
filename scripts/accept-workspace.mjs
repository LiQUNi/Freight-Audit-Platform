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
try{
 const a=await register(names[0]),b=await register(names[1]);report.register=true;
 await click(a,'导入中美小包合成样例');
 const run=await start(a);report.run=run;
 await a.screenshot({path:output+'/results.png'});
 const result=await (await a.request.get(base+'/api/results/'+run)).json();
 assert.equal(result.length,252);
 const item=result.find(x=>x.recoverable>0);
 await a.locator('input[name=q]').fill(item.trackingId);await click(a,'筛选');
 await a.getByText(item.trackingId,{exact:true}).click();
 await click(a,'创建复核记录');await a.locator('textarea').fill('复核凭证 '+item.trackingId);
 await click(a,'保存草稿');
 assert((await download(a,a.getByText('下载函件 TXT'))).includes(item.trackingId));
 await click(a,'确认并登记提交');await a.getByText(/当前状态 已登记提交/).waitFor();
 await a.getByText('返回对账列表').click();
 await a.locator('input[name=q]').waitFor();
 assert.equal(await a.locator('input[name=q]').inputValue(),item.trackingId);
 report.filterPreserved=true;
 const info=await (await a.request.get(base+'/api/workspace')).json();
 const c=info.cases[0].id,ds=info.datasets[0].id;
 await visit(a,'/');await click(a,'退出登录');await a.locator('[name=username]').fill(names[0]);await a.locator('[name=password]').fill(pw);await click(a,'登录');
 await a.getByText('处理历史').click();await a.getByText('已登记提交').waitFor();report.relogin=true;
 const ids={};
 for(const url of ['/api/results/'+run,'/api/queue/'+run,'/export/'+run,'/shipments/'+run+'/'+item.trackingId,'/cases/'+c+'/download','/api/workspace?dataset='+ds,'/admin']){
  let r=await b.request.get(base+url);ids[url]=r.status();assert([403,404].includes(r.status()),url+' '+r.status());
 }
 const headers=await csrf(b);
 const denied=await b.request.post(base+'/bulk/'+run,{headers,data:{[item.trackingId]:'-1'}});
 assert([403,404].includes(denied.status()));ids['/bulk/'+run]=denied.status();
 for(const [url,form] of [['/runs',{datasetId:ds}],['/runs/'+run+'/restart',{}],['/cases/'+c+'/submit',{version:'0'}],['/cases/open',{run,tracking:item.trackingId}]]){
 let r=await b.request.post(base+url,{headers,form});ids[url]=r.status();assert([403,404].includes(r.status()),url+' '+r.status())}
 await click(b,'导入中美小包合成样例');await b.getByText('运行对账').waitFor();
 const bd=await (await b.request.get(base+'/api/datasets')).json();assert.notEqual(bd[0].id,ds);report.isolation=ids;save();
 await visit(a,'/upload');
 const form=a.locator('#bundle');
 for(const [key,value] of Object.entries({name:'跨期验证',carrier:'TEST',contract:'CN-US'}))await form.locator('[name='+key+']').fill(value);
 const files={};
 for(const [key,name] of [['rates','费率模板'],['warehouse','运单模板'],['bills','账单模板']]){
 const csv=await download(a,a.getByText(name,{exact:true}));
 files[key]={name:key+'.csv',mimeType:'text/csv',buffer:Buffer.from(csv)};
 await form.locator('[name='+key+']').setInputFiles(files[key])
 }
 const rates=form.locator('[name=rates]');
 await rates.setInputFiles({...files.rates,buffer:Buffer.from(files.rates.buffer.toString().replace('2026-10-16','2026-10-15'))});
 await click(a,'预览并校验');await a.getByText(/生效区间与/).waitFor();
 await rates.setInputFiles(files.rates);await click(a,'预览并校验');await click(a,'确认导入');
 const csvRun=await start(a);
 const check=await (await a.request.get(base+'/api/results/'+csvRun)).json();
 assert.deepEqual(check.map(x=>[x.trackingId,x.expected,x.recoverable]),[['CN001',28.8,0],['CN002',47.2,4.8]]);
 const exported=await download(a,a.getByText('导出筛选结果'));assert(exported.includes('CN002'));report.csv=true;
 await visit(a,'/tasks');await click(a,'导入 UPS 合成样例');await a.waitForURL(/tasks\?dataset=/);
 const ups=await start(a);await a.getByText('导出 UPS 待提交清单').waitFor();
 const portal=await download(a,a.getByText('导出 UPS 待提交清单'));
 writeFileSync(output+'/portal.csv',portal);
 assert(portal.includes('Carrier_Invoice_Number'));assert(portal.includes('10.15'));
 await a.getByText(/预览批量审批/).click();await click(a,'确认批量登记');await a.locator('#message').getByText(/已登记/).waitFor();
 const after=await download(a,a.getByText('导出 UPS 待提交清单'));
 assert(after.length<portal.length&&after.includes('10.15'));report.bulk={before:portal.trim().split('\n').length-1,after:after.trim().split('\n').length-1};
 const timing=[];
 for(let i=0;i<35;i++){
  const t=performance.now();const response=await a.request.get(base+'/api/queue/'+ups);
  assert.equal((await response.json()).rows.length,50);
  if(i>=5)timing.push(+(performance.now()-t).toFixed(2));
 }
 timing.sort((a,b)=>a-b);
 report.http={concurrency:1,warmups:5,requests:30,errors:0,rows:50,p50ms:timing[14],p95ms:timing[28],maxms:timing[29]};
 for(const width of [1366,390]){
 await a.setViewportSize({width,height:width===390?844:768});
 for(const path of ['/','/carriers','/rates','/warehouse','/upload','/bills','/tasks','/results','/claims','/history','/analysis','/tariffs','/organizations','/recovery']){
 await visit(a,path);await a.locator('#root section').first().waitFor();
 if(await a.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1))errors.push(path+' overflow '+width);
 if(path==='/')await a.screenshot({path:output+'/home-'+width+'.png',fullPage:true});
 }
 }
 assert.deepEqual(errors,[]);report.passed=true;console.log('Browser acceptance passed');
}finally{save();await browser.close()}
