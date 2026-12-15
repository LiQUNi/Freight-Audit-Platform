import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';
const browser=await chromium.launch(),password=randomUUID(),errors=[];
const names=['owner','other'].map(x=>'pdf_'+x+'_'+randomUUID().slice(0,8));
const report={base,synthetic:true,modelCalls:0,names,errors};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function register(username){
 const p=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 p.setDefaultTimeout(15000);p.on('pageerror',e=>errors.push(e.message));
 await p.goto(base+'/login');await p.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await p.locator('[name='+key+']').fill(value);
 await p.getByRole('button',{name:'注册',exact:true}).click();await p.getByText('注册成功，请输入密码登录。').waitFor();
 await p.locator('[name=password]').fill(password);await p.getByRole('button',{name:'登录',exact:true}).click();
 await p.getByText('开始第一次运费核验').waitFor();return p;
}
async function csrf(page){const s=await (await page.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken};}
try{
 const owner=await register(names[0]),other=await register(names[1]);await owner.goto(base+'/tariffs');
 const bytes=readFileSync('reports/r4/RESUME5-20261215/synthetic-evidence.pdf');
 await owner.locator('#contractPdf [type=file]').setInputFiles({name:'mixed.pdf',mimeType:'application/pdf',buffer:bytes});
 const response=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await owner.locator('#contractPdf button').click();const upload=await response;assert.equal(upload.status(),200,await upload.text());
 const task=await upload.json();
 await owner.locator('#uploadProgress').filter({hasText:'已完成'}).waitFor({timeout:150000});
 const candidate=await (await owner.request.get(base+'/api/tariffs/uploads/'+task.taskId)).json();
 assert.equal(candidate.processingStatus,'READY');
 assert.deepEqual(candidate.fields,{});report.candidate=candidate.id;
 await owner.locator('#candidatePages .document-page').nth(1).waitFor();
 const pages=await (await owner.request.get(base+candidate.pagesUrl)).json();
 assert.equal(pages.length,2);assert.equal(pages[0].method,'TEXT');assert.equal(pages[1].method,'OCR');assert(pages[1].text_content.includes('1200'));
 await owner.locator('.document-page').first().locator('summary').click();
 await owner.locator('[data-anchor]').filter({hasText:'FIRST PAGE 2800'}).click();
 await owner.locator('.page-canvas rect.active').waitFor({state:'attached'});
 const activeBox=await owner.locator('.page-canvas rect.active').boundingBox(),panelBox=await owner.locator('#candidatePages').boundingBox();
 assert(activeBox.y>=panelBox.y&&activeBox.y+activeBox.height<=panelBox.y+panelBox.height,'selected text must be inside the preview');
 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  await owner.waitForFunction(()=>[...document.querySelectorAll('#candidatePages img')].every(img=>img.complete&&img.naturalWidth>0));
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  if(width===1366){const form=await owner.locator('#tariff').boundingBox(),preview=await owner.locator('#candidatePages').boundingBox();assert(form.x>preview.x+preview.width-2);}
  await owner.screenshot({path:output+'/review-'+width+'.png',fullPage:false});
 }
 for(const suffix of ['/pages','/pages/2/image','/source'])assert.equal((await other.request.get(base+'/api/tariffs/candidates/'+candidate.id+suffix)).status(),404);
 const anonymous=await browser.newContext();assert.equal((await anonymous.request.get(base+candidate.pagesUrl)).status(),401);await anonymous.close();
 const contract='PDF-'+randomUUID().slice(0,8);
 const terms={carrier:'CN',contract,from:'2026-10-01',through:'2026-10-31',divisor:'5000',firstGrams:'500',stepGrams:'100',firstCents:'2800',stepCents:'400',remoteAuthorized:'true',remoteCondition:'仅偏远地区且交运信息已确认授权时收取',remoteFeeCents:'1200',peakBps:'0'};
 for(const [key,value] of Object.entries(terms)){
  const field=owner.locator('#tariff [name='+key+']');
  if(key==='remoteAuthorized')await field.selectOption('true');else await field.fill(value);
 }
 const draftResponse=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs')&&r.request().method()==='POST');
 await owner.locator('#tariff button').click();const draft=await (await draftResponse).json();await owner.getByText('CN / '+contract,{exact:false}).waitFor();
 const headers=await csrf(owner),reviewUrl=base+'/api/tariffs/'+draft.id+'/evidence';
 assert.equal((await owner.request.post(base+'/api/tariffs/'+draft.id+'/publish',{headers})).status(),400);
 assert.equal((await other.request.get(reviewUrl)).status(),404);
 await owner.locator('[data-evidence="'+draft.id+'"]').click();await owner.locator('#evidenceForm').waitFor();
 await owner.locator('[data-choose="firstCents"]').click();
 await owner.locator('#contractEvidence [data-reference]').filter({hasText:'FIRST PAGE 2800'}).click();
 await owner.locator('#contractEvidence .page-canvas rect.active').waitFor({state:'attached'});
 const details=await (await owner.request.get(reviewUrl)).json();
 const items=details.fields.map(field=>({field,mode:'MANUAL',page:1,anchors:[],reason:'对照本轮合成原件及测试约定人工补录，待正式业务复核'}));
 const wrong=items.map(x=>x.field==='firstCents'?{...x,mode:'SOURCE',anchors:['p1-t1']}:x);
 assert.equal((await owner.request.post(reviewUrl,{headers,data:{terms_hash:details.termsHash,items:wrong,confirmed:true}})).status(),400,'a number without a currency unit cannot support a rate');
 assert.equal((await owner.request.post(reviewUrl,{data:{terms_hash:details.termsHash,items,confirmed:true}})).status(),403);
 assert.equal((await owner.request.post(reviewUrl,{headers,data:{terms_hash:'stale',items,confirmed:true}})).status(),409);
 await owner.locator('[data-evidence-field="firstCents"] [data-clear]').click();
 await owner.locator('#contractEvidence [data-reference]').filter({hasText:'FIRST RATE 28.00 CNY'}).click();
 for(const field of details.fields){
  if(field==='firstCents')continue;
  const box=owner.locator('[data-evidence-field="'+field+'"]');
  await box.locator('[data-mode]').selectOption('MANUAL');
  await box.locator('[data-reason]').fill('对照合成原件人工补录当前字段，已确认单位金额与日期');
 }
 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  await owner.locator('#contractEvidence').scrollIntoViewIfNeeded();
  await owner.screenshot({path:output+'/evidence-'+width+'.png',fullPage:false});
 }
 await owner.locator('#evidenceForm [name=confirmed]').check();
 const reviewResponse=owner.waitForResponse(r=>r.url()===reviewUrl&&r.request().method()==='POST');
 await owner.getByRole('button',{name:'保存字段复核',exact:true}).click();assert.equal((await reviewResponse).status(),200);
 await owner.locator('[data-evidence="'+draft.id+'"]').waitFor();
 await owner.reload();await owner.locator('[data-evidence="'+draft.id+'"]').click();
 await owner.locator('#evidenceHistory summary').waitFor();
 const stored=await (await owner.request.get(reviewUrl)).json();assert.equal(stored.reviews.length,1);
 const persisted=JSON.parse(stored.reviews[0].items);assert.equal(persisted.length,details.fields.length);
 const firstRate=persisted.find(x=>x.field==='firstCents');assert.equal(firstRate.mode,'SOURCE');assert.equal(firstRate.quote,'FIRST RATE 28.00 CNY');assert.equal(firstRate.value,'2800');assert(firstRate.anchors[0].width>0);
 report.review=stored.reviews[0].id;
 await owner.locator('[data-submit="'+draft.id+'"]').click();
 await owner.locator('[data-approve]').waitFor();
 await owner.locator('[data-approve]').click();await owner.locator('[data-release]').waitFor();
 await owner.locator('[data-release]').click();await owner.locator('[data-release]').waitFor({state:'detached'});
 report.manualDraftPublished=true;
 assert.equal((await owner.request.post(reviewUrl,{headers,data:{terms_hash:details.termsHash,items,confirmed:true}})).status(),400);
 assert.equal((await owner.request.post(base+'/api/tariffs/extract-file',{multipart:{file:{name:'no-csrf.pdf',mimeType:'application/pdf',buffer:bytes}}})).status(),403);
 await owner.locator('#contractPdf [type=file]').setInputFiles({name:'damaged.pdf',mimeType:'application/pdf',buffer:Buffer.from('%PDF-damaged')});
 const failedResponse=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await owner.locator('#contractPdf button').click();
 const failedTask=await (await failedResponse).json();
 await owner.locator('#uploadProgress').filter({hasText:'失败'}).waitFor({timeout:60000});
 const failed=await (await owner.request.get(base+'/api/tariffs/uploads/'+failedTask.taskId)).json();assert.equal(failed.processingStatus,'FAILED');
 await owner.locator('#tariff button:disabled').waitFor();assert((await owner.locator('#sourceStatus').innerText()).includes('不能创建费率草稿'));
 assert.equal(failed.id,null,'a failed parse exposes no candidate for a rate draft');
 assert.equal(await (await owner.request.get(base+failed.sourceUrl)).text(),'%PDF-damaged');
 report.checks=['two pages','local OCR','anchors','original kept','side by side','1366/390','cross-account/anonymous/CSRF denied','publication blocked before review','unsupported numeric quote rejected','stale revision rejected','all contract fields reviewed in UI including source 28.00 CNY to 2800 cents and manual reasons','review survives reload','review immutable after publication','manual draft/publish','failed original retained, candidate absent and draft entry disabled'];
 report.passed=true;assert.deepEqual(errors,[]);console.log('bounded PDF/OCR review passed');
}catch(e){const p=browser.contexts()[0]?.pages()[0];if(p)await p.screenshot({path:output+'/failure.png',fullPage:true});throw e;}
finally{save();await browser.close();}
