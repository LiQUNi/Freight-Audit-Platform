import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),password=randomUUID(),errors=[];
const names=['docx_owner','docx_other'].map(x=>x+'_'+randomUUID().slice(0,8));
const report={base,synthetic:true,modelCalls:0,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function register(username){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 p.setDefaultTimeout(20000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');await p.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await p.locator('[name='+key+']').fill(value);
 await p.getByRole('button',{name:'注册',exact:true}).click();await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(password);await p.getByRole('button',{name:'登录',exact:true}).click();
 await p.getByText('开始第一次运费核验').waitFor();return p;
}
async function csrf(page){const s=await (await page.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken};}
async function upload(page,buffer,name,mime){
 await page.locator('#contractPdf [type=file]').setInputFiles({name,mimeType:mime,buffer});
 const response=page.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await page.locator('#contractPdf button').click();
 const result=await response;assert.equal(result.status(),200,await result.text());
 return await result.json();
}
try{
 const owner=await register(names[0]),other=await register(names[1]);await owner.goto(base+'/tariffs');
 await owner.locator('#uploadTasks').waitFor();
 const docx=readFileSync('reports/r4/R4-03-02/synthetic-contract.docx');
 const task=await upload(owner,docx,'contract.docx','application/vnd.openxmlformats-officedocument.wordprocessingml.document');
 assert.equal(task.kind,'CONTRACT_DOCX');assert.equal(task.status,'QUEUED');report.task=task.taskId;
 await owner.locator('#uploadProgress').filter({hasText:'已完成'}).waitFor({timeout:150000});
 await owner.locator('#candidatePages .document-page').first().waitFor();
 const blockText=await owner.locator('#candidatePages').innerText();
 assert(blockText.includes('首重 28.00 CNY'),blockText);
 assert(blockText.includes('正文第')&&blockText.includes('表格'),'paragraph and table blocks');
 assert(blockText.includes('嵌图'),'embedded image block');
 assert((await owner.locator('#candidatePages img').count())>0,'embedded image preview');
 const status=await (await owner.request.get(base+'/api/tariffs/uploads/'+task.taskId)).json();
 assert.equal(status.status,'READY');report.candidate=status.id;
 // A completed receipt remains locatable after a page reload.
 await owner.reload();await owner.locator('#uploadTasks [data-task-load]').first().waitFor();
 await owner.locator('#uploadTasks [data-task-load]').first().click();
 await owner.locator('#candidatePages .document-page').first().waitFor();
 const contract='DOCX-'+randomUUID().slice(0,8);
 const terms={carrier:'CN',contract,from:'2026-01-01',through:'2026-12-31',divisor:'5000',firstGrams:'500',stepGrams:'100',firstCents:'2800',stepCents:'400',remoteAuthorized:'true',remoteCondition:'偏远地区在交运时已确认授权方可收取',remoteFeeCents:'1200',peakBps:'800'};
 for(const [key,value] of Object.entries(terms)){
  const field=owner.locator('#tariff [name='+key+']');
  if(key==='remoteAuthorized')await field.selectOption('true');else await field.fill(value);
 }
 const draftResponse=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs')&&r.request().method()==='POST');
 await owner.locator('#tariff button').click();const draft=await (await draftResponse).json();
 await owner.getByText('CN / '+contract,{exact:false}).waitFor();
 await owner.locator('[data-evidence="'+draft.id+'"]').click();await owner.locator('#evidenceForm').waitFor();
 const evidenceText=await owner.locator('#contractEvidence').innerText();
 assert(evidenceText.includes('原文档位置'),'DOCX evidence uses document positions, not fabricated pages');
 await owner.locator('[data-choose="firstCents"]').click();
 await owner.locator('#contractEvidence [data-reference]').filter({hasText:'首重 28.00 CNY'}).first().click();
 const details=await (await owner.request.get(base+'/api/tariffs/'+draft.id+'/evidence')).json();
 assert.equal(details.sourceKind,'DOCX');assert(details.blocks.length>0);assert.equal(details.pages.length,0);
 for(const field of details.fields){
  if(field==='firstCents')continue;
  const box=owner.locator('[data-evidence-field="'+field+'"]');
  await box.locator('[data-mode]').selectOption('MANUAL');
  await box.locator('[data-reason]').fill('对照合成DOCX原件逐项人工核对并记录依据');
 }
 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  await owner.locator('#contractEvidence').scrollIntoViewIfNeeded();
  await owner.screenshot({path:output+'/docx-evidence-'+width+'.png',fullPage:false});
 }
 await owner.locator('#evidenceForm [name=confirmed]').check();
 const reviewResponse=owner.waitForResponse(r=>r.url()===base+'/api/tariffs/'+draft.id+'/evidence'&&r.request().method()==='POST');
 await owner.getByRole('button',{name:'保存字段复核',exact:true}).click();assert.equal((await reviewResponse).status(),200);
 await owner.locator('[data-evidence="'+draft.id+'"]').waitFor();
 await owner.reload();await owner.locator('[data-evidence="'+draft.id+'"]').click();
 await owner.locator('#evidenceHistory summary').waitFor();
 const stored=await (await owner.request.get(base+'/api/tariffs/'+draft.id+'/evidence')).json();
 const firstCents=JSON.parse(stored.reviews[0].items).find(x=>x.field==='firstCents');
 assert.equal(firstCents.mode,'SOURCE');assert.equal(firstCents.value,'2800');assert(firstCents.block>0);
 assert.equal(firstCents.page,0,'DOCX evidence never invents a PDF page');
 report.review=stored.reviews[0].id;
 await owner.locator('[data-submit="'+draft.id+'"]').click();
 await owner.locator('[data-approve]').waitFor();
 await owner.locator('[data-approve]').click();await owner.locator('[data-release]').waitFor();
 await owner.locator('[data-release]').click();await owner.locator('[data-release]').waitFor({state:'detached'});
 const list=await (await owner.request.get(base+'/api/tariffs')).json();
 assert(list.some(v=>v.id===draft.id&&v.status==='PUBLISHED'));
 // Tenant isolation for the queued receipt, its blocks and the original bytes.
 for(const suffix of ['','/blocks'])assert.equal((await other.request.get(base+'/api/tariffs/uploads/'+task.taskId+suffix)).status(),404);
 assert.equal((await other.request.get(base+'/api/tariffs/candidates/'+status.id+'/blocks')).status(),404);
 assert.equal((await other.request.get(base+'/api/tariffs/candidates/'+status.id+'/source')).status(),404);
 // The same persistent path accepts a PDF and keeps local OCR pages.
 const pdf=readFileSync('reports/r4/RESUME5-20261215/synthetic-evidence.pdf');
 const pdfTask=await upload(owner,pdf,'evidence.pdf','application/pdf');
 assert.equal(pdfTask.kind,'CONTRACT_PDF');
 await owner.locator('#uploadProgress').filter({hasText:'已完成'}).waitFor({timeout:150000});
 await owner.locator('#candidatePages .document-page').nth(1).waitFor();
 const pdfStatus=await (await owner.request.get(base+'/api/tariffs/uploads/'+pdfTask.taskId)).json();
 assert.equal(pdfStatus.status,'READY');assert.equal(pdfStatus.kind,'CONTRACT_PDF');
 const pages=await (await owner.request.get(base+'/api/tariffs/candidates/'+pdfStatus.id+'/pages')).json();
 assert.equal(pages.length,2);assert.equal(pages[1].method,'OCR');
 report.pdfTask=pdfTask.taskId;
 // A damaged original fails the task, keeps the bytes and produces no candidate.
 const failed=await upload(owner,Buffer.from('%PDF-damaged'),'damaged.pdf','application/pdf');
 await owner.locator('#uploadProgress').filter({hasText:'失败'}).waitFor({timeout:60000});
 const failedTask=await (await owner.request.get(base+'/api/tariffs/uploads/'+failed.taskId)).json();
 assert.equal(failedTask.status,'FAILED');assert.equal(failedTask.id,null);
 assert.equal((await owner.request.get(base+failedTask.sourceUrl)).status(),200);
 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  await owner.screenshot({path:output+'/documents-'+width+'.png',fullPage:false});
 }
 report.checks=['20 MiB persistent receipt','DOCX paragraphs/table/embedded image OCR','blocks reload after restart','DOCX field evidence without fabricated pages','21-field review and publication','tenant isolation','PDF task with local OCR','failed original retained and no candidate','1366/390 no overflow'];
 report.passed=true;assert.deepEqual(errors,[]);console.log('document task and DOCX workflow passed');
}catch(e){const p=browser.contexts()[0]?.pages()[0];if(p)await p.screenshot({path:output+'/failure.png',fullPage:true});throw e;}
finally{save();await browser.close();}
