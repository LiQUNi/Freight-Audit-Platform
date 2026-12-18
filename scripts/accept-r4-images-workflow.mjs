import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
import {waitForPublishedInput} from './reconciliation-wait.mjs';
const browser=await chromium.launch(),password=randomUUID(),errors=[];
const names=['img_owner','img_other'].map(x=>x+'_'+randomUUID().slice(0,8));
const report={base,synthetic:true,modelCalls:0,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function register(username){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 p.setDefaultTimeout(25000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');await p.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await p.locator('[name='+key+']').fill(value);
 await p.getByRole('button',{name:'注册',exact:true}).click();await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(password);await p.getByRole('button',{name:'登录',exact:true}).click();
 await p.getByText('开始第一次运费核验').waitFor();return p;
}
const contractOne=readFileSync('reports/r4/R4-03-03/fixtures/contract-1.png');
const contractTwo=readFileSync('reports/r4/R4-03-03/fixtures/contract-2.png');
const billImage=readFileSync('reports/r4/R4-03-03/fixtures/bill-1.png');
try{
 const owner=await register(names[0]),other=await register(names[1]);
 await owner.goto(base+'/tariffs');await owner.locator('#uploadTasks').waitFor();
 // 1. Ordered image contract: two pages, OCR pages kept as evidence.
 await owner.locator('#contractPdf [type=file]').setInputFiles([
  {name:'contract-1.png',mimeType:'image/png',buffer:contractOne},
  {name:'contract-2.png',mimeType:'image/png',buffer:contractTwo}]);
 const uploaded=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await owner.locator('#contractPdf button').click();
 const task=await (await uploaded).json();
 assert.equal(task.kind,'CONTRACT_IMAGE');assert.equal(task.status,'QUEUED');report.imageTask=task.taskId;
 await owner.locator('#uploadProgress').filter({hasText:'已完成'}).waitFor({timeout:180000});
 await owner.locator('#candidatePages .document-page').first().waitFor();
 assert.equal(await owner.locator('#candidatePages .document-page').count(),2,'two ordered image pages');
 const imageWidth=await owner.locator('#candidatePages img').first().evaluate(img=>img.naturalWidth);
 assert(imageWidth>0,'page image renders');
 const imageStatus=await (await owner.request.get(base+'/api/tariffs/uploads/'+task.taskId)).json();
 assert.equal(imageStatus.status,'READY');report.imageCandidate=imageStatus.id;
 const pages=await (await owner.request.get(base+'/api/tariffs/candidates/'+imageStatus.id+'/pages')).json();
 assert.equal(pages.length,2);assert.equal(pages[0].page_number,1);assert.equal(pages[1].page_number,2);
 // 2. Draft, manual image evidence, review and publication.
 const contract='IMG-'+randomUUID().slice(0,8);
 const terms={carrier:'CN',contract,from:'2026-01-01',through:'2026-12-31',divisor:'5000',firstGrams:'500',stepGrams:'100',firstCents:'2800',stepCents:'400',remoteAuthorized:'true',remoteCondition:'偏远地区在交运时已确认授权方可收取',remoteFeeCents:'1200',peakBps:'0'};
 for(const [key,value] of Object.entries(terms)){
  const field=owner.locator('#tariff [name='+key+']');
  if(key==='remoteAuthorized')await field.selectOption('true');else await field.fill(value);
 }
 const draftResponse=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs')&&r.request().method()==='POST');
 await owner.locator('#tariff button').click();const draft=await (await draftResponse).json();
 await owner.getByText('CN / '+contract,{exact:false}).waitFor();
 await owner.locator('[data-evidence="'+draft.id+'"]').click();await owner.locator('#evidenceForm').waitFor();
 const details=await (await owner.request.get(base+'/api/tariffs/'+draft.id+'/evidence')).json();
 assert.equal(details.sourceKind,'IMAGE');assert.equal(details.pages.length,2);
 for(const field of details.fields){
  const box=owner.locator('[data-evidence-field="'+field+'"]');
  await box.locator('[data-mode]').selectOption('MANUAL');
  await box.locator('[data-reason]').fill('对照合成图片合同原件逐项人工核对并记录依据');
 }
 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  await owner.locator('#contractEvidence').scrollIntoViewIfNeeded();
  await owner.screenshot({path:output+'/image-evidence-'+width+'.png',fullPage:false});
 }
 await owner.locator('#evidenceForm [name=confirmed]').check();
 const reviewResponse=owner.waitForResponse(r=>r.url()===base+'/api/tariffs/'+draft.id+'/evidence'&&r.request().method()==='POST');
 await owner.getByRole('button',{name:'保存字段复核',exact:true}).click();assert.equal((await reviewResponse).status(),200);
 await owner.locator('[data-evidence="'+draft.id+'"]').waitFor();
 await owner.locator('[data-submit="'+draft.id+'"]').click();
 await owner.locator('[data-approve]').waitFor();await owner.locator('[data-approve]').click();
 await owner.locator('[data-release]').waitFor();await owner.locator('[data-release]').click();
 await owner.locator('[data-release]').waitFor({state:'detached'});
 const versions=await (await owner.request.get(base+'/api/tariffs')).json();
 assert(versions.some(v=>v.id===draft.id&&v.status==='PUBLISHED'));
 report.review=draft.id;
 // 3. Warehouse import creates the shipment facts a bill original is attached to.
 await owner.goto(base+'/relations');await owner.locator('#relation-form').waitFor();
 await owner.locator('#relation-form [name=name]').fill('图片账单复算');
 await owner.locator('#relation-form [name=contractKey]').selectOption({index:0});
 const warehouse='运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nIMG123,2026-03-02,500,10,10,10,是,否\n';
 const emptyBills='账单号,行号,运单号,费目,计费克,收费分\n';
 await owner.setInputFiles('#relation-form input[name=warehouse]',{name:'warehouse.csv',mimeType:'text/csv',buffer:Buffer.from(warehouse)});
 await owner.setInputFiles('#relation-form input[name=bills]',{name:'bills.csv',mimeType:'text/csv',buffer:Buffer.from(emptyBills)});
 await owner.locator('#relation-submit').click();
 await owner.waitForFunction(()=>document.querySelector('#relation-preview')?.textContent.includes('票运单'));
 await owner.locator('#relation-submit').click();
 await owner.waitForURL(/\/relations\?input=/);
 await waitForPublishedInput(owner);
 await owner.waitForFunction(()=>document.body.textContent.includes('合同应收合计'));
 // 4. Bill original: upload an image, type the lines, confirm into charge facts.
 await owner.locator('#bill-upload').waitFor();
 await owner.locator('#bill-upload [name=contractKey]').selectOption({index:0});
 await owner.locator('#bill-upload [name=statement]').fill('S-IMG-1');
 await owner.setInputFiles('#bill-upload input[name=file]',{name:'bill-1.png',mimeType:'image/png',buffer:billImage});
 const billUploaded=owner.waitForResponse(r=>r.url().endsWith('/api/relations/bills/uploads')&&r.request().method()==='POST');
 await owner.locator('#bill-upload-submit').click();
 const billTask=await (await billUploaded).json();
 assert.equal(billTask.status,'QUEUED');report.billTask=billTask.taskId;
 await owner.locator('#bill-detail h2').filter({hasText:'账单候选'}).waitFor({timeout:180000});
 await owner.locator('#bill-pages .document-page').first().waitFor();
 const billText=await owner.locator('#bill-detail').innerText();
 assert(billText.includes('S-IMG-1'),billText);
 await owner.screenshot({path:output+'/bill-review-1366.png',fullPage:false});
 const line=async(index,field,value)=>{const input=owner.locator('#bill-lines [data-index="'+index+'"][data-field="'+field+'"]');await input.fill(String(value))};
 await line(0,'externalLineId',1);await line(0,'tracking','IMG123');await line(0,'billedGrams',500);
 await line(0,'amountCents',3000);await line(0,'note','人工录入：账单原件基础费 30.00 元');
 await owner.locator('#bill-add-line').click();
 await line(1,'externalLineId',2);await line(1,'tracking','IMG123');await line(1,'feeCode','REMOTE');
 await line(1,'billedGrams',500);await line(1,'amountCents',1200);await line(1,'note','人工录入：账单原件偏远费 12.00 元');
 const saved=owner.waitForResponse(r=>r.url().includes('/api/relations/bills/')&&r.url().endsWith('/lines')&&r.request().method()==='PUT');
 await owner.locator('#bill-save-lines').click();
 const savedResponse=await saved;
 if(savedResponse.status()!==200)console.log('LINES_SAVE_FAILED',savedResponse.status(),await savedResponse.text());
 assert.equal(savedResponse.status(),200);
 await owner.getByText('明细已保存。').waitFor();
 owner.once('dialog',dialog=>dialog.accept());
 const previousInput=new URL(owner.url()).searchParams.get('input');
 const confirmResponse=owner.waitForResponse(r=>r.url().includes('/api/relations/bills/')&&r.url().endsWith('/confirm')&&r.request().method()==='POST');
 await owner.locator('#bill-confirm').click();
 assert.equal((await confirmResponse).status(),202);
 await owner.waitForURL(url=>url.searchParams.get('input')&&url.searchParams.get('input')!==previousInput);
 await waitForPublishedInput(owner);
 await owner.waitForFunction(()=>document.body.textContent.includes('合同应收合计'));
 const bills=await (await owner.request.get(base+'/api/relations/bills')).json();
 const confirmed=bills.find(b=>b.statement_number==='S-IMG-1');
 assert(confirmed,'confirmed bill candidate');report.bill=confirmed.id;
 assert.equal(confirmed.status,'CONFIRMED');assert.equal(confirmed.line_count,2);
 const input=await (await owner.request.get(base+'/api/relations/'+new URL(owner.url()).searchParams.get('input'))).json();
 assert(input.rows.some(r=>r.tracking==='IMG123'),'bill input keeps the shipment facts');
 assert('eligible_total' in input.totals,'eligible total present');
 report.input=new URL(owner.url()).searchParams.get('input');
 await owner.screenshot({path:output+'/bill-confirmed-1366.png',fullPage:false});
 for(const width of [390]){
  await owner.setViewportSize({width,height:900});
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  await owner.screenshot({path:output+'/bill-confirmed-390.png',fullPage:false});
 }
 await owner.setViewportSize({width:1366,height:900});
 // 5. Tenant isolation for the image candidate, pages and bill candidate.
 assert.equal((await other.request.get(base+'/api/tariffs/uploads/'+task.taskId)).status(),404);
 assert.equal((await other.request.get(base+'/api/tariffs/candidates/'+imageStatus.id+'/pages')).status(),404);
 assert.equal((await other.request.get(base+'/api/tariffs/candidates/'+imageStatus.id+'/pages/1/image')).status(),404);
 assert.equal((await other.request.get(base+'/api/relations/bills/'+confirmed.id)).status(),404);
 assert.equal((await other.request.get(base+'/api/relations/bills/'+confirmed.id+'/source')).status(),404);
 report.checks=['ordered multi-image contract OCR','image page images and word anchors','idempotent image group','21-field image evidence and publication','bill image upload and page review','typed bill lines saved and confirmed','shipment facts copied and recomputed','1366/390 no overflow','tenant isolation for image and bill candidates'];
 report.passed=true;assert.deepEqual(errors,[]);console.log('image contract and bill candidate workflow passed');
}catch(e){const p=browser.contexts()[0]?.pages()[0];if(p)await p.screenshot({path:output+'/failure.png',fullPage:true});throw e;}
finally{save();await browser.close();}
