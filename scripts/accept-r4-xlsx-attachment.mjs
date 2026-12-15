import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),password=randomUUID(),errors=[];
const names=['rate_owner','rate_other'].map(x=>x+'_'+randomUUID().slice(0,8));
const report={base,synthetic:true,modelCalls:0,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function register(username){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 p.setDefaultTimeout(30000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');await p.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await p.locator('[name='+key+']').fill(value);
 await p.getByRole('button',{name:'注册',exact:true}).click();await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(password);await p.getByRole('button',{name:'登录',exact:true}).click();
 await p.getByText('开始第一次运费核验').waitFor();return p;
}
const workbook=readFileSync('reports/r4/R4-03-03/fixtures/rate-attachment.xlsx');
const fields=[['divisor',1],['firstGrams',2],['stepGrams',4],['stepCents',5],['remoteFeeCents',6],['peakBps',7],['firstCents',3]];
try{
 const owner=await register(names[0]),other=await register(names[1]);
 await owner.goto(base+'/tariffs');await owner.locator('#tariff').waitFor();
 // 1. Draft a complete contract revision that the workbook will be attached to.
 const contract='RATE-'+randomUUID().slice(0,8);
 const values={carrier:'CN',contract,from:'2026-01-01',through:'2026-12-31',divisor:'5000',firstGrams:'500',stepGrams:'100',
  firstCents:'2800',stepCents:'400',remoteAuthorized:'true',remoteCondition:'偏远地区在交运时已确认授权方可收取',remoteFeeCents:'1200',peakBps:'800'};
 for(const [key,value] of Object.entries(values)){
  const field=owner.locator('#tariff [name='+key+']');
  if(key==='remoteAuthorized')await field.selectOption('true');else await field.fill(value);
 }
 const draftResponse=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs')&&r.request().method()==='POST');
 await owner.locator('#tariff button').click();
 const draft=await (await draftResponse).json();report.version=draft.id;
 await owner.getByText('CN / '+contract,{exact:false}).waitFor();
 // 2. Upload the rate workbook; sheets and cell values render in the panel.
 await owner.locator('[data-rates="'+draft.id+'"]').click();
 await owner.locator('#rateAttachments').waitFor();
 const uploadResponse=owner.waitForResponse(r=>r.url()===base+'/api/tariffs/'+draft.id+'/attachments'&&r.request().method()==='POST');
 await owner.locator('#rateUpload input[type=file]').setInputFiles({name:'rate-attachment.xlsx',mimeType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',buffer:workbook});
 await owner.locator('#rateUpload button').click();
 const attachment=await (await uploadResponse).json();report.attachment=attachment.id;
 assert.equal(attachment.diagnostic,'',JSON.stringify(attachment));
 assert.equal(attachment.sheets.length,2,JSON.stringify(attachment.sheets));
 await owner.locator('#rateStatus').filter({hasText:'已解析'}).waitFor();
 await owner.locator('[data-rate-sheet]').nth(1).click();
 await owner.getByText('合成费率样例',{exact:false}).waitFor();
 await owner.locator('[data-rate-sheet]').nth(0).click();
 await owner.locator('[data-rate-row="2"][data-rate-col="1"]').filter({hasText:'5000'}).waitFor();
 const rows=await (await owner.request.get(base+'/api/tariffs/attachments/'+attachment.id+'/rows?sheet=1&offset=0&limit=50')).json();
 assert.equal(rows.total,2);assert.equal(rows.sheets.length,2);
 // 3. A wrong cell is reported as a conflict instead of being accepted.
 await owner.locator('[data-rate-row="2"][data-rate-col="2"]').click();
 await owner.locator('[name=rateField]').selectOption('firstCents');
 await owner.locator('#rateMap').click();
 await owner.locator('#rateStatus').filter({hasText:'不一致'}).waitFor();
 await owner.locator('#rateMappings').getByText('冲突').waitFor();
 // 4. Review is blocked while required fee columns are unconfirmed.
 await owner.locator('[data-submit="'+draft.id+'"]').click();
 await owner.locator('[data-approve="'+draft.id+'"]').waitFor();
 await owner.locator('[data-approve="'+draft.id+'"]').click();
 await owner.locator('#message').filter({hasText:'请先在费率附件中确认'}).waitFor();
 report.blockedApproval=await owner.locator('#message').textContent();
 // 5. Confirm every fee column from the workbook cells.
 await owner.locator('[data-rates="'+draft.id+'"]').click();
 await owner.locator('#rateAttachments [data-rate-row="2"]').first().waitFor();
 for(const [index,[field,column]] of fields.entries()){
  await owner.locator('[data-rate-row="2"][data-rate-col="'+column+'"]').click();
  const chooser=owner.locator('[name=rateField]');
  await chooser.selectOption(field);
  assert.equal(await chooser.inputValue(),field);
  const mapped=owner.waitForResponse(r=>r.url()===base+'/api/tariffs/attachments/'+attachment.id+'/mapping'&&r.request().method()==='POST');
  await owner.locator('#rateMap').click();
  const result=await (await mapped).json();
  assert.equal(result.field,field,JSON.stringify(result));
  assert.equal(result.value,({divisor:5000,firstGrams:500,firstCents:2800,stepGrams:100,stepCents:400,remoteFeeCents:1200,peakBps:800})[field],field+' '+JSON.stringify(result));
  // The panel re-renders after every confirmation; wait for the new row before the next cell.
  await owner.waitForFunction(count=>document.querySelectorAll('#rateMappings tbody tr').length>=count,index+1);
 }
 await owner.locator('#rateMappings').getByText('体积除数').first().waitFor();
 // Wait for the panel to reflect the corrected final mapping, not a stale table.
 await owner.waitForFunction(()=>{const el=document.querySelector('#rateMappings');return el&&!el.textContent.includes('冲突')});
 assert.equal(await owner.locator('#rateMappings').getByText('冲突').count(),0,'no conflict remains');
 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  await owner.locator('#rateAttachments').scrollIntoViewIfNeeded();
  await owner.screenshot({path:output+'/rate-attachment-'+width+'.png',fullPage:false});
 }
 // 6. The original workbook is downloadable and other tenants cannot read it.
 const source=await owner.request.get(base+'/api/tariffs/attachments/'+attachment.id+'/source');
 assert.equal(source.status(),200);assert.equal(source.headers()['content-type'],'application/octet-stream');
 assert((await source.body()).length>1000);
 assert.equal((await other.request.get(base+'/api/tariffs/'+draft.id+'/attachments')).ok(),true);
 assert.deepEqual(await (await other.request.get(base+'/api/tariffs/'+draft.id+'/attachments')).json(),[]);
 assert.equal((await other.request.get(base+'/api/tariffs/attachments/'+attachment.id+'/rows?sheet=1')).status(),404);
 // 7. A consistent attachment lets the same revision be reviewed and published.
 await owner.locator('[data-approve="'+draft.id+'"]').click();
 await owner.locator('[data-release="'+draft.id+'"]').waitFor();
 await owner.locator('[data-release="'+draft.id+'"]').click();
 await owner.locator('[data-withdraw="'+draft.id+'"]').waitFor();
 const versions=await (await owner.request.get(base+'/api/tariffs')).json();
 const published=versions.find(x=>x.id===draft.id);
 assert.equal(published.status,'PUBLISHED');
 report.published=published.status;
 await owner.screenshot({path:output+'/rate-published-1366.png',fullPage:false});
 assert.deepEqual(errors,[]);
 report.result='PASS';save();console.log(output);
}catch(e){report.result='FAIL';report.error=e.message;save();console.error(e);process.exitCode=1}
finally{await browser.close()}
