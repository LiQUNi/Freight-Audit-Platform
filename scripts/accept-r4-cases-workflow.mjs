import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {writeFileSync,readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {base,output} from './isolated.mjs';
import {waitForPublishedInput} from './reconciliation-wait.mjs';

const state=JSON.parse(readFileSync('work/r4/preview/state.json','utf8').replace(/^\uFEFF/,''));
const users=JSON.parse(readFileSync('work/r4/preview/users.json','utf8').replace(/^\uFEFF/,''));
const suffix=randomUUID().slice(0,8),username='d04_'+suffix,password=randomUUID(),readonly='d04view_'+suffix;
const errors=[],report={base,output,sha256:state.sha256,synthetic:true,username,steps:[],errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nCN001,2026-10-15,500,10,10,10,否,否\n';
const october='账单号,行号,运单号,费目,计费克,收费分\nOCT1,L1,CN001,BASE,500,1912\n';
writeFileSync(output+'/warehouse.csv',warehouse);
writeFileSync(output+'/october.csv',october);
const terms={carrier:'CN',contract:'C-D04',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
 from:'2026-10-01',through:'2026-10-31',divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,
 firstCents:1000,stepCents:0,remoteAuthorized:false,remoteCondition:'',
 remoteFeeCents:0,peakBps:0,peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
function seed(){
 const sql=`insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(gen_random_uuid(),'user:${username}','CN','C-D04',date '2026-10-01',date '2026-10-31',5000,'${JSON.stringify(terms)}'::jsonb,'${username}','PUBLISHED',now(),'${username}')`;
 execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-c',sql],{encoding:'utf8'});
}
async function waitText(page,text){await page.waitForFunction(t=>{const panels=[...document.querySelectorAll('[id$="-detail"]')].map(node=>node.textContent).join(' ');const message=document.querySelector('#message');return (panels+' '+(message&&!message.hidden?message.textContent:'')).includes(t)},text,{timeout:20000});}
async function act(page,op){
 await page.locator('form[data-op='+op+'] button').click();
}
const browser=await chromium.launch();
try{
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(20000);
 page.on('pageerror',e=>errors.push('pageerror: '+e.message));
 await page.goto(base+'/login');
 await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();
 await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);
 await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.getByText('开始第一次运费核验').waitFor();
 report.steps.push('register+login');
 seed();
 execFileSync('docker',['exec',state.container,'psql','-U','freight','-d',state.database,'-v','ON_ERROR_STOP=1','-c',
  `insert into app_user(username,password_hash,role,space) select '${readonly}',password_hash,'VIEWER','user:${username}' from app_user where username='viewer'`],{encoding:'utf8'});
 report.steps.push('published contract seeded');

 await page.goto(base+'/relations');
 await page.locator('#relation-form').waitFor();
 await page.locator('#relation-form [name=name]').fill('D04 案件闭环输入');
 await page.locator('#relation-form [name=contractKey]').selectOption({index:0});
 await page.setInputFiles('#relation-form input[name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)});
 await page.setInputFiles('#relation-form input[name=bills]',{name:'october.csv',mimeType:'text/csv',buffer:Buffer.from(october)});
 await page.locator('#relation-submit').click();
 await page.waitForFunction(()=>document.querySelector('#relation-preview')?.textContent.includes('票运单'));
 await page.locator('#relation-submit').click();
 await page.waitForURL(/\/relations\?input=/);
 await waitForPublishedInput(page);
 await waitText(page,'可建案的已确认差额');
 const eligibleText=await page.locator('#relation-detail').innerText();
 assert.ok(eligibleText.includes('9.12'),'eligible 9.12');
 report.steps.push('relation difference 9.12 eligible');
 await page.screenshot({path:output+'/eligible-1366.png',fullPage:true});

 await page.locator('.case-form button').click();
 await page.waitForURL(/\/cases\?case=/);
 await waitText(page,'案件处理');
 const caseUrl=page.url();
 assert.ok((await page.locator('#case-detail').innerText()).includes('草稿'),'draft status');
 report.steps.push('case draft created from confirmed difference');

 await act(page,'submit');await waitText(page,'待复核');
 await act(page,'approve');await waitText(page,'已批准');
 await page.locator('form[data-op=register] input[name=reference]').fill('REG-D04-1');
 await act(page,'register');await waitText(page,'已登记');
 await page.waitForTimeout(500);
 let detailText=await page.locator('#case-detail').innerText();
 assert.ok(detailText.includes('登记占用'),'allocation registered');
 report.steps.push('submit+approve+register');

 await page.locator('form[data-op=decision] input[name=reference]').fill('ACK-D04-1');
 await page.locator('form[data-op=decision] input[name=accepted]').fill('8.00');
 await page.locator('form[data-op=decision] input[name=note]').fill('承运商认可 8 元，驳回 1.12');
 await act(page,'decision');await waitText(page,'处理中');
 detailText=await page.locator('#case-detail').innerText();
 assert.ok(detailText.includes('8.00')&&detailText.includes('1.12'),'accepted/rejected facts');
 report.steps.push('carrier decision 8.00/1.12');

 await page.locator('form[data-op=payments] input[name=reference]').fill('PAY-5');
 await page.locator('form[data-op=payments] input[name=amount]').fill('5.00');
 await page.locator('form[data-op=payments] input[name=note]').fill('首笔到账');
 await act(page,'payments');await waitText(page,'5.00');
 await page.locator('form[data-op=close] input[name=reason]').fill('提前结案');
 await page.locator('form[data-op=close] button').click();
 await waitText(page,'净到账与认可金额不一致');
 report.partialCloseBlocked=(await page.locator('#message').innerText()).trim();
 assert.equal(await page.locator('#message').isVisible(),true);
 report.steps.push('partial payment cannot close');

 await page.goto(caseUrl);await waitText(page,'案件处理');
 await page.locator('form[data-op=payments] input[name=reference]').fill('PAY-3');
 await page.locator('form[data-op=payments] input[name=amount]').fill('3.00');
 await page.locator('form[data-op=payments] input[name=note]').fill('第二笔到账');
 await act(page,'payments');await waitText(page,'3.00');
 await page.locator('form[data-op=close] input[name=reason]').fill('全部收齐');
 await page.locator('form[data-op=close] button').click();
 await waitText(page,'已结案');
 detailText=await page.locator('#case-detail').innerText();
 assert.ok(detailText.includes('登记占用'),'close keeps registered allocation');
 report.steps.push('payments 5+3 and close');
 await page.screenshot({path:output+'/closed-1366.png',fullPage:true});

 await page.locator('tr:has-text("PAY-3") details summary').click();
 await page.locator('tr:has-text("PAY-3") input[name=amount]').fill('3.00');
 await page.locator('tr:has-text("PAY-3") input[name=reference]').fill('REV-3');
 await page.locator('tr:has-text("PAY-3") input[name=note]').fill('承运商退回 3 元');
 await page.locator('tr:has-text("PAY-3") form button').click();
 await waitText(page,'处理中');
 detailText=await page.locator('#case-detail').innerText();
 assert.ok(detailText.includes('5.00')&&detailText.includes('3.00'),'reversal reopens with balance 3');
 report.steps.push('reversal reopens closed case');

 await page.locator('form[data-op=payments] input[name=reference]').fill('PAY-6');
 await page.locator('form[data-op=payments] input[name=amount]').fill('3.00');
 await page.locator('form[data-op=payments] input[name=note]').fill('重新到账');
 await act(page,'payments');await waitText(page,'0.00');
 await page.locator('form[data-op=close] input[name=reason]').fill('再次收齐');
 await page.locator('form[data-op=close] button').click();
 await waitText(page,'已结案');
 report.finalText=await page.locator('#case-detail').innerText();
 report.steps.push('re-payment and close again');

 const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow<=1,'1366 overflow '+overflow);
 report.overflow1366=overflow;
 await page.screenshot({path:output+'/reopened-closed-1366.png',fullPage:true});
 await page.setViewportSize({width:390,height:844});
 await page.reload();await waitText(page,'案件处理');
 const overflow390=await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(overflow390<=1,'390 overflow '+overflow390);
 report.overflow390=overflow390;
 await page.screenshot({path:output+'/case-390.png',fullPage:true});
 report.steps.push('1366+390 case detail');

 const viewer=await browser.newPage({locale:'zh-CN',viewport:{width:390,height:844}});
 await viewer.goto(base+'/login');
 await viewer.locator('[name=username]').fill(readonly);
 await viewer.locator('[name=password]').fill(users.viewer);
 await viewer.getByRole('button',{name:'登录',exact:true}).click();
 await viewer.waitForFunction(()=>!location.pathname.endsWith('/login'));
 await viewer.goto(caseUrl);await waitText(viewer,'案件处理');
 assert.equal(await viewer.locator('.case-action').count(),0);
 assert.equal(await viewer.getByRole('button',{name:'建案'}).count(),0);
 report.viewerText=(await viewer.locator('#case-detail').innerText()).slice(0,400);
 const viewerOverflow=await viewer.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth);
 assert.ok(viewerOverflow<=1,'viewer overflow '+viewerOverflow);
 await viewer.screenshot({path:output+'/viewer-readonly-390.png',fullPage:true});
 report.steps.push('viewer read-only 390');
}finally{
 await browser.close();
}
report.commit=execFileSync('git',['rev-parse','--short','HEAD'],{encoding:'utf8'}).trim();
save();
console.log(JSON.stringify({ok:true,output,steps:report.steps},null,2));
