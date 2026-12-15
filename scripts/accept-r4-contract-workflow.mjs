import {chromium} from '../work/browser/node_modules/playwright/index.mjs';
import {readFileSync,writeFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import assert from 'node:assert/strict';
import {base,output} from './isolated.mjs';

const browser=await chromium.launch(),password=randomUUID(),errors=[],suffix=randomUUID().slice(0,8);
const report={base,synthetic:true,modelCalls:0,errors,suffix};
const save=()=>writeFileSync(output+'/browser.json',JSON.stringify(report,null,2));
save();
async function register(prefix){
 const username=prefix+'_'+suffix;
 const page=await browser.newPage({locale:'zh-CN',viewport:{width:1366,height:900}});
 page.setDefaultTimeout(20000);page.on('pageerror',e=>errors.push(username+': '+e.message));
 await page.goto(base+'/login');await page.getByText('立即注册').click();
 for(const [key,value] of Object.entries({username,password,confirmPassword:password}))await page.locator('[name='+key+']').fill(value);
 await page.getByRole('button',{name:'注册',exact:true}).click();await page.getByText('注册成功，请输入密码登录。').waitFor();
 await page.locator('[name=password]').fill(password);await page.getByRole('button',{name:'登录',exact:true}).click();
 await page.getByText('开始第一次运费核验').waitFor();
 return {page,username};
}
async function csrf(page){const s=await (await page.request.get(base+'/api/session')).json();return {[s.csrfHeader]:s.csrfToken};}
async function postForm(page,path,data,expected=200){
 const response=await page.request.post(base+path,{headers:await csrf(page),form:data});
 assert.equal(response.status(),expected,path+' '+(await response.text()));
 return response;
}
async function postJson(page,path,data,expected=200){
 const headers=await csrf(page);headers['Content-Type']='application/json';
 const response=await page.request.post(base+path,{headers,data});
 assert.equal(response.status(),expected,path+' '+(await response.text()));
 return response;
}
async function getJson(page,path){const response=await page.request.get(base+path);assert.equal(response.status(),200,path);return response.json();}
const defaults={carrier:'CN',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',dimensionUnit:'CM',weightUnit:'G',
 peakBase:'WEIGHT_SUBTOTAL',peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
async function fillContract(page,contract,extra={}){
 const terms={...defaults,contract,from:'2026-10-01',through:'2026-10-31',divisor:5000,firstGrams:500,stepGrams:100,
  firstCents:2800,stepCents:400,remoteAuthorized:'true',remoteCondition:'仅偏远地区且交运信息已确认授权时收取',
  remoteFeeCents:1200,peakBps:800,...extra};
 for(const [name,value] of Object.entries(terms)){
  const input=page.locator('#tariff [name='+name+']');
  const tag=await input.evaluate(element=>element.tagName);
  if(tag==='SELECT')await input.selectOption(String(value));else await input.fill(String(value));
 }
}
async function saveDraft(page,assertRevisions=false){
 const path=assertRevisions?'/revisions':'';
 const response=page.waitForResponse(r=>r.url().startsWith(base+'/api/tariffs')&&r.request().method()==='POST'
  &&(path?r.url().endsWith(path):r.url()===base+'/api/tariffs'));
 await page.locator('#tariff button').click();
 const result=await response;assert.equal(result.status(),200,await result.text());
 return (await result.json()).id;
}
async function action(page,attribute,id,expected=200,path=attribute){
 const response=page.waitForResponse(r=>r.url()===base+'/api/tariffs/'+id+'/'+path&&r.request().method()==='POST');
 await page.locator('[data-'+attribute+'="'+id+'"]').click();
 const result=await response;assert.equal(result.status(),expected,path+' '+id+' '+await result.text());
 return result;
}
async function reviewEvidence(page,id,{sourceFirstCents=false}={}){
 const details=await getJson(page,'/api/tariffs/'+id+'/evidence');
 assert.equal(details.fields.length,21,'complete contract field list');
 assert.equal(details.pages.length,2);
 await page.locator('[data-evidence="'+id+'"]').click();
 await page.locator('#evidenceForm').waitFor();
 if(sourceFirstCents){
  await page.locator('[data-choose="firstCents"]').click();
  await page.locator('#contractEvidence [data-reference]').filter({hasText:'FIRST RATE 28.00 CNY'}).click();
  await page.locator('#contractEvidence .page-canvas rect.active').waitFor({state:'attached'});
 }
 for(const field of details.fields){
  if(field==='firstCents'&&sourceFirstCents)continue;
  const box=page.locator('[data-evidence-field="'+field+'"]');
  await box.locator('[data-mode]').selectOption('MANUAL');
  await box.locator('[data-reason]').fill('对照合成原件逐项补录并确认单位金额日期，当前字段依据完整');
 }
 await page.locator('#evidenceForm [name=confirmed]').check();
 const response=page.waitForResponse(r=>r.url()===base+'/api/tariffs/'+id+'/evidence'&&r.request().method()==='POST');
 await page.getByRole('button',{name:'保存字段复核',exact:true}).click();
 const result=await response;assert.equal(result.status(),200,await result.text());
 await page.locator('[data-evidence="'+id+'"]').waitFor();
 return details;
}
try{
 const owner=(await register('owner')).page;
 await owner.goto(base+'/tariffs');
 const bytes=readFileSync('reports/r4/RESUME5-20261215/synthetic-evidence.pdf');
 await owner.locator('#contractPdf [type=file]').setInputFiles({name:'d01-contract.pdf',mimeType:'application/pdf',buffer:bytes});
 const uploadResponse=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await owner.locator('#contractPdf button').click();
 const upload=await uploadResponse;assert.equal(upload.status(),200,await upload.text());
 const uploaded=await upload.json();
 await owner.locator('#uploadProgress').filter({hasText:'已完成'}).waitFor({timeout:150000});
 const candidate=await (await owner.request.get(base+'/api/tariffs/uploads/'+uploaded.taskId)).json();
 assert.equal(candidate.processingStatus,'READY');
 await owner.locator('#candidatePages .document-page').nth(1).waitFor();
 report.candidate=candidate.id;

 const contract='D01-'+suffix;
 await fillContract(owner,contract);
 const draft=await saveDraft(owner);
 await owner.locator('[data-submit="'+draft+'"]').waitFor();
 await action(owner,'submit',draft);
 await owner.locator('[data-approve="'+draft+'"]').waitFor();
 assert.equal((await owner.locator('[data-release="'+draft+'"]').count()),0,'publication waits for review');
 await reviewEvidence(owner,draft,{sourceFirstCents:true});
 await owner.reload();
 await owner.locator('[data-evidence="'+draft+'"]').click();
 await owner.locator('#evidenceHistory summary').waitFor();
 const stored=await getJson(owner,'/api/tariffs/'+draft+'/evidence');
 assert.equal(stored.reviews.length,1);
 const firstRate=JSON.parse(stored.reviews[0].items).find(x=>x.field==='firstCents');
 assert.equal(firstRate.mode,'SOURCE');assert.equal(firstRate.quote,'FIRST RATE 28.00 CNY');assert.equal(firstRate.value,'2800');
 report.review=stored.reviews[0].id;
 await action(owner,'approve',draft);
 await owner.locator('[data-release="'+draft+'"]').waitFor();
 await action(owner,'release',draft,200,'publish');
 await owner.locator('[data-withdraw="'+draft+'"]').waitFor();
 report.published=draft;

 await owner.locator('[data-revise="'+draft+'"]').click();
 await owner.locator('#tariff[data-source="'+draft+'"]').waitFor();
 await owner.locator('#tariff [name=firstCents]').fill('2900');
 const revision=await saveDraft(owner,true);
 await owner.locator('[data-diff="'+revision+'"]').click();
 await owner.locator('#contractDiff').waitFor();
 const diffText=await owner.locator('#contractDiff').innerText();
 assert(diffText.includes('2800')&&diffText.includes('2900'),'revision diff shows corrected value');
 assert.equal(await owner.locator('[data-withdraw="'+draft+'"]').count(),1,'published revision stays immutable');
 report.revision=revision;
 await action(owner,'submit',revision);
 await reviewEvidence(owner,revision);
 await action(owner,'approve',revision);
 await owner.locator('[data-release="'+revision+'"]').waitFor();
 await owner.evaluate(()=>{document.querySelector('#message').hidden=true});
 await owner.locator('[data-release="'+revision+'"]').click();
 await owner.locator('#message').waitFor();
 assert((await owner.locator('#message').innerText()).includes('重叠'),'overlapping publication must be rejected');
 assert.equal(await owner.locator('[data-withdraw="'+draft+'"]').count(),1,'failed publication leaves old version valid');
 await action(owner,'withdraw',draft);
 await owner.locator('[data-release="'+revision+'"]').waitFor();
 await action(owner,'release',revision,200,'publish');
 await owner.locator('[data-withdraw="'+revision+'"]').waitFor();
 report.replacement=revision;

 await owner.locator('#contractPdf [type=file]').setInputFiles({name:'d01-contract.pdf',mimeType:'application/pdf',buffer:bytes});
 const laterUpload=owner.waitForResponse(r=>r.url().endsWith('/api/tariffs/uploads')&&r.request().method()==='POST');
 await owner.locator('#contractPdf button').click();
 assert.equal((await laterUpload).status(),200);
 await owner.locator('#uploadProgress').filter({hasText:'已完成'}).waitFor({timeout:150000});
 await owner.locator('#candidatePages .document-page').nth(1).waitFor();
 await fillContract(owner,contract,{from:'2026-11-01',through:'2026-11-30',divisor:6000,firstCents:3000});
 const later=await saveDraft(owner);
 await action(owner,'submit',later);
 await reviewEvidence(owner,later);
 await action(owner,'approve',later);
 await owner.locator('[data-release="'+later+'"]').waitFor();
 await action(owner,'release',later,200,'publish');
 await owner.locator('[data-withdraw="'+later+'"]').waitFor();
 report.nonOverlapping=later;
 const list=await getJson(owner,'/api/tariffs');
 const published=list.filter(x=>x.status==='PUBLISHED'&&JSON.parse(x.terms).contract===contract);
 assert.equal(published.length,2,'different date ranges with different divisors stay published');
 assert.deepEqual(published.map(x=>JSON.parse(x.terms).divisor).sort(),[5000,6000]);

 for(const width of [1366,390]){
  await owner.setViewportSize({width,height:900});
  await owner.reload();
  await owner.locator('[data-diff="'+revision+'"]').waitFor();
  assert(await owner.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'no horizontal overflow at '+width);
  await owner.screenshot({path:output+'/contract-'+width+'.png',fullPage:false});
 }
 report.personal=['upload PDF','complete 21-field schema','save draft','submit','21-field evidence review with source 28.00 CNY','approve','publish','revision diff','stale evidence re-review','overlap rejected','withdraw then replace','non-overlapping versions','1366/390'];

 const manager=await register('mgr'),logistics=await register('logi'),reviewer=await register('rev');
 const created=await (await postForm(manager.page,'/api/organizations/create',{name:'D01企业'+suffix})).json();
 const space=created.space;assert(space.startsWith('org:'),'enterprise created');
 await postForm(manager.page,'/api/organizations/switch',{space});
 const logiCode=(await (await postForm(manager.page,'/api/organizations/invite',{username:logistics.username,role:'LOGISTICS'})).json()).code;
 const reviewerCode=(await (await postForm(manager.page,'/api/organizations/invite',{username:reviewer.username,role:'REVIEWER'})).json()).code;
 const joined=await (await postForm(logistics.page,'/api/organizations/join',{code:logiCode})).json();
 await postForm(logistics.page,'/api/organizations/switch',{space:joined.space||space});
 const joinedReviewer=await (await postForm(reviewer.page,'/api/organizations/join',{code:reviewerCode})).json();
 await postForm(reviewer.page,'/api/organizations/switch',{space:joinedReviewer.space||space});

 const orgContract='ORG-'+suffix;
 const orgDraft={carrier:'CN',contract:orgContract,route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',
  from:'2026-10-01',through:'2026-10-31',divisor:5000,dimension_unit:'CM',weight_unit:'G',first_grams:500,step_grams:100,
  first_cents:2800,step_cents:400,remote_authorized:false,remote_condition:'',remote_fee_cents:0,peak_bps:0,
  peak_base:'WEIGHT_SUBTOTAL',peak_billing_mode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'};
 const orgId=(await (await postJson(logistics.page,'/api/tariffs',orgDraft)).json()).id;
 await postJson(logistics.page,'/api/tariffs/'+orgId+'/submit',{});
 await postJson(reviewer.page,'/api/tariffs/'+orgId+'/publish',{},403);
 await postJson(logistics.page,'/api/tariffs/'+orgId+'/publish',{},403);
 await postJson(reviewer.page,'/api/tariffs/'+orgId+'/approve',{});
 await postJson(manager.page,'/api/tariffs/'+orgId+'/publish',{});
 await postJson(manager.page,'/api/tariffs',orgDraft,403);
 const orgRow=(await getJson(manager.page,'/api/tariffs')).find(x=>x.id===orgId);
 assert.equal(orgRow.status,'PUBLISHED');assert.equal(orgRow.published_by,manager.username);
 assert.equal((await getJson(reviewer.page,'/api/tariffs')).some(x=>x.id===orgId),true);
 report.enterprise={space,contract:orgId,roleChecks:['logistics drafts/submits','reviewer cannot publish','logistics cannot publish','reviewer approves','manager publishes','manager cannot draft']};
 report.passed=true;assert.deepEqual(errors,[]);
 console.log('D01 contract review workflow passed');
}catch(error){
 const page=browser.contexts()[0]?.pages()[0];
 if(page)await page.screenshot({path:output+'/failure.png',fullPage:true});
 throw error;
}finally{save();await browser.close();}
