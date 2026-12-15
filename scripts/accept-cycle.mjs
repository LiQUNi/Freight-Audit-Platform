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
 const p=await register(names[0]);
 await visit(p,'/tariffs');
 for(const [from,through,firstCents] of [['2026-10-01','2026-10-15','2600'],['2026-10-16','2026-10-31','2800']]){
  for(const [k,v] of Object.entries({carrier:'ABC',contract:'US',from,through,firstCents,peakBps:'800'}))
   await p.fill('#tariff [name='+k+']',v);
  await click(p,'保存草稿');await click(p,'确认发布');await p.getByText(from,{exact:false}).waitFor();
  await p.locator('[data-release]').waitFor({state:'detached'});
 }
 await visit(p,'/upload');
 for(const [k,v] of Object.entries({carrier:'ABC',contract:'US',name:'十月核验'}))await p.fill('#bundle [name='+k+']',v);
 for(const [name,file] of Object.entries({warehouse:'运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nCN001,2026-10-16,620,30,20,10,否,否\nCN002,2026-10-15,620,30,20,10,否,否',bills:'账单号,行号,运单号,费目,计费克,收费分\nS1,L1,CN001,BASE,1200,6960\nS1,L2,CN002,BASE,1200,5832'}))
  await p.locator('#bundle [name='+name+']').setInputFiles({name:name+'.csv',mimeType:'text/csv',buffer:Buffer.from(file)});
 await click(p,'预览并校验');await click(p,'确认导入');
 const run=await start(p);
 const rows=await (await p.request.get(base+'/api/results/'+run)).json();
 report.amounts=rows.map(x=>[x.expected,x.recoverable]);
 assert.deepEqual(report.amounts,[[60.48,9.12],[58.32,0]]);
 await p.getByText('CN001',{exact:true}).click();await click(p,'创建复核记录');
 await p.locator('textarea').fill('请核实附加差额 9.12 元，凭证 S1-L1。');await click(p,'保存草稿');
 await click(p,'确认并登记提交');await p.getByText(/当前状态 已登记提交/).waitFor();
 report.submitted=true;
 await p.getByText('查看回执与核销').click();await p.locator('.settlement>summary').click();
 async function record(selector,amount,ref,expected){
 const f=p.locator(selector);
 if(amount!==null)await f.locator('[name=amount]').fill(amount);
 await f.locator('[name=reference]').fill(ref);
 await f.locator('[name=note]').fill('合成回执');
 await f.locator('button').click();
 await p.locator('.settlement>summary').getByText(expected).or(p.locator('.settlement>summary').filter({hasText:expected})).first().waitFor();
 }
 await record('[data-op=decision]','8','A01','待核销 8.00');
 await record('.settlement>form[data-op=payment]','5','P01','待核销 3.00');
 const balance=async()=> (await p.request.get(base+'/api/recovery')).json();
 const row=(await balance()).cases[0];
 const headers=await csrf(p);
 async function pay(reference,amount,currency='CNY'){
 return p.request.post(base+'/api/recovery/'+row.id+'/payment',{headers,form:{reference,amount,currency,note:'合成回执'}})
 }
 assert((await (await pay('P01','5')).json()).duplicate);
 assert.equal((await pay('P03','4')).status(),400);
 assert.equal((await pay('P04','3','USD')).status(),400);
 const file={name:'refund.csv',mimeType:'text/csv',buffer:Buffer.from('币种,流水号,金额元,凭证说明\nCNY,P02,3,合成回执')};
 const upload=p.locator('form[data-op="payments/import"]');
 await p.getByText('导入本案退款明细',{exact:true}).click();
 await upload.locator('input[type=file]').setInputFiles(file);
 await upload.locator('button').click();
 await p.locator('.settlement>summary').filter({hasText:'已结清'}).waitFor();
 const duplicateFile=await p.request.post(base+'/api/recovery/'+row.id+'/payments/import',{headers,multipart:{file}});
 assert.equal(duplicateFile.status(),200);
 assert.equal((await duplicateFile.json()).duplicates,1);
 const closed=(await balance()).cases[0];
 assert.equal(closed.paid,8);assert.equal(closed.rejected,1.12);assert.equal(closed.remaining,0);
 report.closed=closed;await p.screenshot({path:output+'/closed.png',fullPage:true});
 const reversal=p.locator('tr').filter({hasText:'P02'});await reversal.locator('summary').click();
 await record('tr:has-text("P02") form',null,'R02','待核销 3.00');
 const attempts=await Promise.all([pay('P05','3'),pay('P06','3')]);
 assert.deepEqual(attempts.map(r=>r.status()).sort(),[200,400]);
 assert.equal((await balance()).cases[0].paid,8);report.concurrent=true;
 await p.reload();await p.getByText(/已结清/).waitFor();report.passed=true;assert.deepEqual(errors,[]);console.log('two tariffs and submission passed');
}catch(e){console.log((await browser.contexts()[0].pages()[0].locator('body').innerText()).slice(0,400));throw e}finally{save();await browser.close()}
