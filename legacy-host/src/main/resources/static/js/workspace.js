'use strict';
const $=s=>document.querySelector(s), root=$('#root'), route=location.pathname, params=new URLSearchParams(location.search);
const esc=x=>String(x??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const enc=encodeURIComponent, money=x=>x==null?'待核实':Number(x).toFixed(2);
const when=x=>new Date(x).toLocaleString('zh-CN',{hour12:false});
const labels={COMPLETED:'已完成',FAILED:'失败',RUNNING:'处理中',STARTING:'启动中',QUEUED:'排队中',READY:'已完成',CANCELLED:'已取消',INTERRUPTED:'已中断',OPEN:'待处理',ACKNOWLEDGED:'已确认',RESOLVED:'已恢复',DISPUTE_SENT:'已登记提交',PENDING_REVIEW:'待复核',RETURNED:'已退回',DRAFT:'草稿',APPROVED:'已批准',REGISTERED:'已登记',IN_PROGRESS:'处理中',CLOSED:'已结案',VALIDATED:'校验通过',QUARANTINED:'已隔离',EXTRACTING:'提取中',OWNER:'空间所有者',VIEWER:'只读',ADMIN:'管理员',REVIEWER:'审核员'};
const status=x=>'<span class="status '+(['失败','待复核','发现异常','已隔离','待核实'].includes(labels[x]||x)?'warn':'')+'">'+esc(labels[x]||x)+'</span>';
const link=(url,label,style='')=>'<a class="'+style+'" href="'+esc(url)+'">'+esc(label)+'</a>';
const input=(name,label,type='text',value='')=>'<label>'+label+'<input name="'+name+'" type="'+type+'" value="'+esc(value)+'" required></label>';
const select=(name,choices,val='')=>'<select name="'+name+'">'+choices.map(([k,v])=>'<option value="'+esc(k)+'" '+(k===val?'selected':'')+'>'+esc(v)+'</option>').join('')+'</select>';
const box=(title,body)=>'<section><h2>'+title+'</h2>'+body+'</section>';
const table=(headers,rows,minWidth='')=>'<div class="table-wrap"><table'+(minWidth?' style="min-width:'+minWidth+'"':'')+'><thead><tr>'+headers.split('|').map(x=>'<th>'+x+'</th>').join('')+'</tr></thead><tbody>'+
(rows.length?rows.map(row=>'<tr>'+row.map(x=>'<td>'+x+'</td>').join('')+'</tr>').join(''):'<tr><td class="empty" colspan="12">暂无记录</td></tr>')+'</tbody></table></div>';
function paged(headers,rows){
 const p=Math.min(Math.max(1,Number(params.get('page'))||1),Math.ceil(rows.length/20)||1);
 const page=n=>{const q=new URLSearchParams(params);q.set('page',n);return '?'+q};
 return table(headers,rows.slice((p-1)*20,p*20))+'<div class="actions pager">共 '+rows.length+' 条　 第 '+p+' 页 '+(p>1?link(page(p-1),'上一页','btn quiet'):'')+(p*20<rows.length?link(page(p+1),'下一页','btn quiet'):'')+'</div>';
}
const csrf=$('input[name=_csrf]').value;
function post(url,fields,label,quiet=true){
 return '<form action="'+esc(url)+'" method="post" class="actions"><input type="hidden" name="_csrf" value="'+esc(csrf)+'">'+fields+'<button class="'+(quiet?'quiet':'')+'">'+label+'</button></form>';
}
const hidden=(name,val)=>'<input type="hidden" name="'+name+'" value="'+esc(val)+'">';
async function api(url,options={}){
 const res=await fetch(url,options);
 if(res.redirected&&res.url.includes('/login')){location.href='/login';throw Error('请重新登录')}
 const body=await res.json().catch(()=>({}));
 if(!res.ok){const error=Error(body.detail||'无法读取记录，请检查权限或刷新后重试');error.status=res.status;throw error;}
 return body;
}
async function send(url,fields){
 const body=new URLSearchParams();
 for(const [key,value] of Object.entries(fields||{}))if(value!=null)body.set(key,value);
 return api(url,{method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/x-www-form-urlencoded'},body});
}
function warn(e){$('#message').hidden=false;$('#message').textContent=e.message;window.scrollTo(0,0)}
const nav=[['工作概览',['/','工作台']],['基础数据',['/carriers','承运商'],['/tariffs','合同发布'],['/rates','合同费率'],['/warehouse','仓库运单']],['账单中心',['/upload','导入与提取'],['/bills','账单明细']],['核验中心',['/tasks','对账任务'],['/results','核验结果'],['/relations','新关系复算']],['争议中心',['/cases','案件与核销'],['/claims','争议复核'],['/history','处理历史'],['/recovery','回执与核销']],['运维',['/alerts','告警中心'],['/traces','业务追踪']],['报表',['/analysis','数据分析']]];
const icons=['M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z','M2 6h12v11H2zM14 10h4l4 4v3h-8M5 17v3h3v-3m8 0v3h3v-3','M5 3h14v18H5zM8 8h8M8 12h8M8 16h5','M2 9l10-6 10 6v12H2zM7 21V11h10v10M7 16h10','M12 16V3m-5 5 5-5 5 5M4 14v7h16v-7','M5 3h14v18H5zM8 8h8M8 12h8M8 16h5','M3 6h4m4 0h10M3 12h4m4 0h10M3 18h4m4 0h10','M5 3h14v18H5zM8 12l3 3 6-7','M3 3h18v14H9l-6 4zM12 6v5m0 2v1','M12 3a9 9 0 1 0 .01 0M12 7v6l4 2','M3 21V3m0 18h18M8 17V9m5 8V4m5 13v-6','M3 12h18M12 3v18'];
function shell(w){
 nav.push(['协作',['/organizations','企业与成员']]);
 if(w.admin)nav.push(['平台',['/admin','系统管理']]);
 let i=0;
 $('nav').innerHTML=nav.map(([group,...items])=>'<small>'+group+'</small>'+items.map(([path,name])=>{
 if(path===route){$('h1').textContent=route==='/'?'运费核验工作台':name;document.title=name+' · 运费核验';$('#crumb').textContent=group+'　/　'+name}
 return '<a href="'+path+'" class="'+(route===path?'active':'')+'"><svg viewBox="0 0 24 24"><path d="'+(icons[i++]||icons[0])+'"/></svg>'+name+'</a>'
 }).join('')).join('');
 $('nav .active')?.scrollIntoView({block:'nearest',inline:'nearest'});
 $('#account').textContent=w.spaceName+' · '+w.username;
}
function upload(w){
 $('#extractPanel').hidden=!w.write;
 $('#upsPanel').hidden=!w.manage;
 root.innerHTML=(w.manage?box('中美小包 · 导入新版本','<p>支持 UTF-8 CSV 和单工作表 XLSX。运单号请用文本格式。金额按分填写，尺寸用厘米，重量用克。基础费填写 BASE，偏远费填写 REMOTE。跨期补收用 SUPPLEMENT:原行号，冲销用 CREDIT:原行号并填负数，同一批需含原收费行。</p><div class="actions">'+['rates','warehouse','bills'].map((x,i)=>link('/templates/'+x,['费率模板','运单模板','账单模板'][i],'btn quiet')).join('')+'</div><form id="bundle"><div class="filters">'+input('name','版本名称')+input('carrier','承运商编号')+input('contract','合同编号')+input('divisor','体积除数','number',5000)+'</div><datalist id="carriers">'+w.carriers.map(c=>'<option value="'+esc(c.code)+'">'+esc(c.name)+'</option>').join('')+'</datalist>'+'<label>费率表（留空则使用已发布合同）<input name="rates" type="file"></label>'+input('warehouse','运单表','file')+input('bills','账单表','file')+'<p id="preview" role="status"></p><button>预览并校验</button></form>')+
 box('其他导入方式','<div class="actions">'+samples()+'</div><details><summary>上传完整数据集 JSON</summary><form action="/datasets/import" method="post" enctype="multipart/form-data">'+hidden('_csrf',csrf)+input('file','数据集','file')+'<button>上传数据集</button></form></details>'):'')+
 box('提取历史',table('原件|校验状态|时间',(w.extractions||[]).map(x=>[link('/extractions/'+x.id,x.filename),status(x.status),when(x.created_at)])));
 if(!w.manage)return;
 const f=$('#bundle');let hash='';
 f.elements.carrier.setAttribute('list','carriers');
 f.oninput=()=>{hash='';$('#preview').textContent='';$('#bundle button').textContent='预览并校验'};
 f.onsubmit=async e=>{
 e.preventDefault();const data=new FormData(f);data.set('confirmation',hash);
 try{const r=await api('/parcel/import',{method:'POST',headers:{'X-CSRF-TOKEN':csrf},body:data});
 if(r.id){location.href='/tasks?dataset='+r.id;return}
 hash=r.hash;$('#preview').textContent=r.preview;$('#bundle button').textContent='确认导入';
 }catch(e){warn(e)}
 };
}
function samples(){return ['PARCEL','UPS'].map((k,i)=>post('/datasets/sample',hidden('kind',k),i?'导入 UPS 合成样例':'导入中美小包合成样例')).join('')}
function jobs(w,runs){
 return table('数据版本|启动时间|任务状态|已处理|操作',runs.map(r=>[esc(r.name),when(r.created_at),status(r.status),r.completed_count+' 票',
 r.status==='COMPLETED'?link('/results?run='+r.id,'查看结果'):r.status==='FAILED'?esc(r.error)+(w.manage?post('/runs/'+r.id+'/restart','','恢复此批次'):''):'正在处理…']));
}
function tasks(w){
 const running=w.runs.some(x=>['STARTING','RUNNING'].includes(x.status));
 root.innerHTML=(w.write?box('创建对账任务',w.datasets.length?post('/runs','<label>选择数据版本'+select('datasetId',w.datasets.map(d=>[d.id,d.name+' · '+when(d.created_at)]),params.get('dataset'))+'</label>','运行对账',false):'请先导入数据'):'')+
 (w.manage?'<div class="actions">'+samples()+link('/upload','导入自己的数据','btn')+'</div>':'')+
 box('任务记录',jobs(w,w.runs.slice(0,30)))+(w.manage?box('定时任务 · 数据版本','<p>全局调度启用后，仅处理已选版本。</p>'+table('版本|当前选择|操作',w.datasets.map(d=>[esc(d.name),d.scheduled?'已选择':'未选择',post('/schedule',hidden('datasetId',d.id)+hidden('enabled',!d.scheduled),d.scheduled?'移除':'加入日批')]))):'');
 if(running)setTimeout(()=>location.reload(),1700)
}

const conclusionLabels={MATCHED:'一致',OVERBILLED:'多收',UNDERBILLED:'少收',SUSPECTED_DUPLICATE:'疑似重复',UNMATCHED:'待确认'};
function assessmentLine(a){
 const flags=[conclusionLabels[a.conclusion]||a.conclusion];
 if(a.difference!=null)flags.push('差额 '+money(a.difference)+' 元');
 if(a.quality==='NEEDS_EVIDENCE')flags.push('待补证');
 if(a.calculation_state==='UNRATEABLE')flags.push('不可计价');
 const codes=(a.findings||[]).map(f=>esc(f.code)).join(' · ');
 return '<span class="status '+(a.conclusion==='MATCHED'?'':'warn')+'">'+esc(flags.join(' / '))+'</span>'+(codes?'<br><small>'+codes+'</small>':'');
}
function relationBilling(row){
 const parts=[];
 for(const c of row.charges||[]){
  const a=(c.assessments||[])[0];
  const lines=(c.assessments||[]).map(assessmentLine).join('<br>');
  parts.push(esc(c.fee_code)+'（'+esc(c.line_kind==='ORIGINAL'?'原始':'调整')+'）'+money(c.original_amount)+' 元'+
   (a&&a.net_billed!=null?' · 净计费 '+money(a.net_billed)+' 元':'')+(lines?'<br>'+lines:''));
 }
 for(const a of row.missingBase||[])parts.push('缺基础费<br>'+assessmentLine(a));
 return parts.join('<br><br>')||'无收费行';
}
function adjustmentPanel(list){
 if(!list||!list.length)return '';
 const rows=list.map(a=>{
  const proposed=a.proposed_statement
   ?esc(a.proposed_statement)+' / '+esc(a.proposed_line)+'（'+money(a.proposed_amount)+' 元）'
   :esc(String(a.reference_statement||a.source_statement))+' / '+esc(String(a.reference_line||''))+'（原票未到）';
  let action;
  if(a.state==='PENDING'){
   action='<form class="actions adjust-form" data-id="'+esc(a.id)+'" data-target="'+esc(a.proposed_revision_id||'')+'">'+
    '<input name="reason" maxlength="500" placeholder="处理说明" aria-label="处理说明">'+
    (a.proposed_revision_id?'<button name="decision" value="confirm">确认关联</button>':'')+
    '<button class="quiet" name="decision" value="reject">排除</button></form>';
  }else action=esc(a.state==='CONFIRMED'?'已关联生效':'已排除');
  return [esc(a.source_statement)+' / '+esc(a.source_line),esc((a.kind==='SUPPLEMENT'?'补收':'冲销')+' '+money(a.source_amount)+' 元'),
   esc(a.original_tracking||''),proposed,action];
 });
 return box('补收 / 冲销待关联',table('来源账单/行号|类型与金额|运单原文|建议原行|处理',rows,'1000px'));
}
function duplicatePanel(list){
 if(!list||!list.length)return '';
 const rows=list.map(d=>{
  const c=d.charge||{},canon=d.canonical||{},review=d.review,assessment=d.assessment;
  let action;
  if(review)action=esc(review.state==='CONFIRMED'?'已确认重复':'已排除重复');
  else action='<form class="actions duplicate-form" data-revision="'+esc(c.charge_revision_id)+'" data-canonical="'+esc(canon.charge_line_id)+'">'+
   '<input name="reason" maxlength="500" required placeholder="复核理由" aria-label="复核理由">'+
   '<button name="decision" value="CONFIRMED">确认重复</button>'+
   '<button class="quiet" name="decision" value="REJECTED">排除重复</button></form>';
  return [esc(c.statement_number)+' / '+esc(c.external_line_id),esc(c.fee_code),money(c.original_amount)+' 元',
   esc(canon.statement_number)+' / '+esc(canon.external_line_id)+'（'+money(canon.original_amount)+' 元）',
   assessment?assessmentLine(assessment):'待复算',action];
 });
 return box('疑似重复收费',table('账单/行号|费目|本行金额|已存在原行|结论|处理',rows,'1100px'));
}
function casePanel(list,canWrite){
 if(!list||!list.length)return '';
 const rows=list.map(x=>{
  const available=Number(x.available||0);
  const action=canWrite&&available>0?'<form class="actions case-form" data-assessment="'+esc(x.id)+'">'+
   '<input name="amount" type="number" step="0.01" min="0.01" max="'+esc(available.toFixed(2))+'" value="'+esc(available.toFixed(2))+'" aria-label="建案金额">'+
   '<input name="title" maxlength="200" value="'+esc(String((x.tracking_normalized||x.original_tracking)||'')+' '+x.fee_code+' 差额')+'" aria-label="案件名称">'+
   '<button>建案</button></form>':(available>0?'可建案 '+money(available)+' 元':'已被案件占用');
  return [esc(x.tracking_normalized||x.original_tracking),esc(x.fee_code),esc(x.statement_number)+' / '+esc(x.external_line_id),
   money(x.original_amount)+' 元',money(x.difference)+' 元',money(x.available)+' 元',action];
 });
 return box('可建案的已确认差额',table('运单|费目|账单/行|原始金额|确认差额|剩余可建案|操作',rows,'1150px'));
}
let relationPollTimer=null,relationPollGeneration=0,relationPollAbort=null;
window.addEventListener('pagehide',()=>{clearTimeout(relationPollTimer);relationPollAbort?.abort();relationPollGeneration++;});
function relationSubmission(result){
 const ids=result.runs||(result.run?[result.run]:[]);
 if(ids.length){params.set('runs',ids.join(','));history.replaceState(null,'',location.pathname+'?'+params);}
 warn(Error('已提交复算任务，请查看排队与执行进度；提交成功不表示复算完成。'));
}
function pollRelations(id,canWrite,run,generation){
 const controller=relationPollAbort;
 const ids=[...new Set([run.id,...String(params.get('runs')||'').split(',')])].filter(x=>/^[0-9a-f-]{36}$/i.test(x));
 if(!ids.length)return;
 let rounds=0;
 const later=()=>{relationPollTimer=setTimeout(tick,Math.min(5000,1000+rounds*250));};
 const tick=async()=>{
  if(generation!==relationPollGeneration||document.visibilityState==='hidden'){if(generation===relationPollGeneration)later();return;}
  try{
   const rows=await Promise.all(ids.map(value=>api('/api/relations/runs/'+enc(value),{signal:controller.signal})));
   if(generation!==relationPollGeneration)return;
   const host=$('#relation-tasks');
   if(host)host.innerHTML=rows.map(r=>'<p>'+link('/relations?input='+enc(r.input),'复算 '+String(r.id).slice(0,8))+' · '+status(r.status)+' · '+Number(r.offset||0)+' / '+Number(r.total||0)+' 票'+(r.error?' · '+esc(r.error):'')+'</p>').join('');
   const current=rows.find(r=>r.id===run.id);
   if(current&&(current.status!==run.status||Number(current.offset)!==Number(run.offset)||current.cancelRequested!==run.cancelRequested)){
    await relationDetail(id,canWrite);return;
   }
   if(rows.some(r=>['QUEUED','RUNNING'].includes(r.status))&&++rounds<360)later();
   else if(rounds>=360)warn(Error('任务仍在后台处理，请刷新页面继续查看进度。'));
  }catch(error){
   if(generation!==relationPollGeneration)return;
   warn(error.status?error:Error('任务状态读取失败，请检查网络后重试'));
   const host=$('#relation-tasks');
   if(host&&![401,403,404].includes(error.status)){
    const retry=document.createElement('button');retry.type='button';retry.textContent='重试读取任务状态';
    retry.onclick=()=>{retry.remove();rounds=0;later();};host.append(retry);
   }
  }
 };
 later();
}
async function relationDetail(id,canWrite){
 clearTimeout(relationPollTimer);relationPollAbort?.abort();relationPollAbort=new AbortController();const generation=++relationPollGeneration;
 const offset=Math.max(0,Number(params.get('offset'))||0),limit=20;
 const data=await api('/api/relations/'+enc(id)+'?offset='+offset+'&limit='+limit);
 const eligible=await api('/api/cases/eligible?input='+enc(id)+'&offset='+offset+'&limit='+limit);
 if(generation!==relationPollGeneration)return;
 const t=data.totals||{};
 const run=data.run||{};
 const runProgress=run.id?('检查点 '+Number(run.offset||0)+' / '+Number(run.total||0)+' 票'):'尚无批次';
 const runPanel='<p class="run-state">批次 '+status(run.status||'QUEUED')+' · '+esc(runProgress)+
  (run.cancelRequested?' · <span class="status warn">已请求取消，等待当前分块提交</span>':'')+
  (run.error?' · '+esc(run.error):'')+
  (data.published?' · 结果已原子发布':' · <span class="status warn">本版本尚未发布，页面不显示半批结果</span>')+'</p>'+
  (canWrite&&run.id&&['QUEUED','FAILED','INTERRUPTED'].includes(run.status)?'<div class="actions"><button type="button" id="relation-resume">继续复算</button></div>':'')+
  (canWrite&&run.id&&['QUEUED','RUNNING','FAILED','INTERRUPTED'].includes(run.status)?'<div class="actions"><button type="button" class="quiet" id="relation-cancel">取消批次</button></div>':'');
 const metrics=[['运单',t.shipments||0],['合同应收合计',money(t.expected_total)+' 元'],['账单原始合计',money(t.billed_total)+' 元'],
  ['调整后净计费',money(t.net_billed_total)+' 元'],['多收合计',money(t.over_total)+' 元'],
  ['可申诉',(t.eligible_count||0)+' 条 / '+money(t.eligible_total)+' 元'],
  ['待补证 / 不可计价',(t.needs_evidence||0)+' / '+(t.unrateable||0)]];
 const kpi='<div class="metrics">'+metrics.map(([label,v])=>'<article>'+esc(label)+'<strong>'+esc(v)+'</strong></article>').join('')+'</div>';
 const versionText=(data.contracts||[]).length?(data.contracts||[]).map(c=>'合同版本 '+esc(String(c.id).slice(0,8))+' · '+esc(String(c.start_date)+' ~ '+String(c.end_date))).join('；'):'<span class="status warn">没有可用的已发布合同版本</span>';
 const versions='<p>'+versionText+'</p>';
 const recalc=canWrite?'<form class="actions recalc-form"><button>重新复算</button></form>':'';
 const rows=(data.rows||[]).map(row=>[
  esc(row.tracking)+(row.originalTracking&&row.originalTracking!==row.tracking?'<br><small>原文 '+esc(row.originalTracking)+'</small>':''),
  esc(String(row.shipDate))+(row.status==='LABEL_CANCELLED_BEFORE_HANDOVER'?'<br><small>交运前取消</small>':''),
  row.contract?esc(String(row.contract.from)+' ~ '+String(row.contract.through)):'<span class="status warn">无合同版本</span>',
  row.chargeableGrams!=null?esc(Number(row.chargeableGrams).toFixed(0))+' 克':'—',
  (row.expected||[]).map(e=>esc(e.fee_code)+' '+money(e.amount)+' 元').join('<br>')||'—',
  relationBilling(row),
  row.formula?esc(row.formula):'—'
 ]);
 const pager='<div class="actions pager">共 '+Number(data.total||0)+' 票　第 '+(Math.floor(offset/limit)+1)+' 页 '+
  (offset>0?link('?input='+enc(id)+'&offset='+Math.max(0,offset-limit),'上一页','btn quiet'):'')+
  (offset+limit<Number(data.total||0)?link('?input='+enc(id)+'&offset='+(offset+limit),'下一页','btn quiet'):'')+'</div>';
 const unmatched=(data.unmatched||[]).length?box('未匹配运单的收费行',table('账单号|行号|费目|金额|结论',
  (data.unmatched||[]).map(c=>[esc(c.statement_number),esc(c.external_line_id),esc(c.fee_code),money(c.original_amount)+' 元',(c.assessments||[]).map(assessmentLine).join('<br>')]))):'';
 $('#relation-detail').innerHTML=box('本次复算 · '+esc(data.input.name||''),runPanel+'<div id="relation-tasks" role="status"></div>'+kpi+versions+recalc+
  table('运单号|交运日|合同版本|计费重|合同应收|账单原始与结论|计算说明',rows,'1100px')+pager)+
  adjustmentPanel(data.adjustments)+duplicatePanel(data.duplicates)+unmatched+casePanel(eligible,canWrite);
 pollRelations(id,canWrite,run,generation);
 if(!canWrite)return;
 const resumeButton=$('#relation-resume');
 if(resumeButton)resumeButton.onclick=async()=>{
  resumeButton.disabled=true;
  try{const r=await send('/api/relations/runs/'+enc(run.id)+'/resume',{});relationSubmission(r);await relationDetail(id,canWrite);}
  catch(err){warn(err);resumeButton.disabled=false}
 };
 const cancelBatch=$('#relation-cancel');
 if(cancelBatch)cancelBatch.onclick=async()=>{
  cancelBatch.disabled=true;
  try{await send('/api/relations/runs/'+enc(run.id)+'/cancel',{});await relationDetail(id,canWrite);}
  catch(err){warn(err);cancelBatch.disabled=false}
 };
 document.querySelectorAll('#relation-detail .case-form').forEach(form=>{
  form.onsubmit=async e=>{
   e.preventDefault();const data=new FormData(form),button=form.querySelector('button');button.disabled=true;
   try{
    const r=await send('/api/cases',{assessment:form.dataset.assessment,amount:data.get('amount'),
     title:data.get('title')||'',reason:'复算差额经人工确认，按规则建案'});
    location.href='/cases?case='+enc(r.id);return;
   }catch(err){warn(err)}finally{button.disabled=false}
  };
 });
 $('#relation-detail .recalc-form').onsubmit=async e=>{
  e.preventDefault();const button=e.currentTarget.querySelector('button');button.disabled=true;
  try{const r=await send('/api/relations/'+enc(id)+'/recalculate',{});relationSubmission(r);await relationDetail(id,canWrite);}
  catch(err){warn(err);button.disabled=false;}
 };
 document.querySelectorAll('#relation-detail .adjust-form').forEach(form=>{
  form.onsubmit=async e=>{
   e.preventDefault();
   const decision=e.submitter?e.submitter.value:'confirm',data=new FormData(form);
   try{
    const fields={reason:data.get('reason')||''};
    if(decision==='confirm')fields.target=form.dataset.target||null;
    const r=await send('/api/relations/adjustments/'+enc(form.dataset.id)+'/'+(decision==='reject'?'reject':'confirm'),fields);
    relationSubmission(r);await relationDetail(id,canWrite);
   }catch(err){warn(err)}
  };
 });
 document.querySelectorAll('#relation-detail .duplicate-form').forEach(form=>{
  form.onsubmit=async e=>{
   e.preventDefault();
   const decision=e.submitter?e.submitter.value:'CONFIRMED',data=new FormData(form);
   try{
    const r=await send('/api/relations/duplicates/'+enc(form.dataset.revision)+'/review',
     {decision:decision,canonical:form.dataset.canonical,reason:data.get('reason')||''});
    relationSubmission(r);await relationDetail(id,canWrite);
   }catch(err){warn(err)}
  };
 });
}
async function relations(w){
 const contracts=await api('/api/relations/contracts');
 const list=await api('/api/relations');
 const id=params.get('input');
 const form=w.manage?box('按已发布合同复算（新关系）',
  (contracts.length?'<p>导入仓库运单和承运商账单。系统按交运日期选择已发布合同版本，逐票生成应收义务、账单比较与证据问题；补收/冲销填写原行号（跨月用“原账单号/原行号”），确认后重新计算净计费与可争议金额。</p>'+
   '<div class="actions">'+link('/templates/warehouse','运单模板','btn quiet')+link('/templates/bills','账单模板','btn quiet')+'</div>'+
   '<form id="relation-form"><div class="filters">'+input('name','版本名称')+
   '<label>已发布合同<select name="contractKey" required>'+contracts.map(c=>'<option value="'+esc(c.carrier+'|'+c.contract)+'">'+esc(c.carrier+' / '+c.contract)+'（'+c.versions+' 个已发布版本，'+esc(String(c.from_date))+' ~ '+esc(String(c.through_date))+'）</option>').join('')+'</select></label>'+
   input('warehouse','运单表（CSV/XLSX）','file')+input('bills','账单表（CSV/XLSX）','file')+'</div>'+
   '<p id="relation-preview" role="status"></p><div class="actions"><button id="relation-submit">预览并校验</button></div></form>'
   :'<p class="notice">还没有已发布合同。请先到 '+link('/tariffs','合同发布')+' 完成送审、复核和发布，再按合同复算。</p>')):'';
 const history=box('复算记录',table('版本|承运商 / 合同|运单|收费|批次状态|进度|操作',list.map(x=>[
  esc(x.name),esc(x.carrier)+' / '+esc(x.contract_number),esc(String(x.shipments))+' 票',esc(String(x.charges))+' 条',
  status(x.run_status||x.status)+(x.run_error?'<br><small>'+esc(x.run_error)+'</small>':''),
  x.run_status?esc(String(x.chunk_offset||0)+' / '+String(x.total_units||0)):'—',
  link('/relations?input='+x.id,'查看复算')],'980px')));
 root.innerHTML=form+history+'<div id="bill-panel"></div><div id="relation-detail"></div>';
 if($('#relation-form')){
  const element=$('#relation-form');let hash='';
  element.oninput=()=>{hash='';$('#relation-preview').textContent='';$('#relation-submit').textContent='预览并校验'};
  element.onsubmit=async e=>{
   e.preventDefault();
   const data=new FormData(element);
   const key=String(data.get('contractKey')||''),at=key.lastIndexOf('|');
   if(at<0)return warn(Error('请选择已发布合同'));
   data.set('carrier',key.slice(0,at));data.set('contract',key.slice(at+1));data.set('confirmation',hash);
   const button=$('#relation-submit');button.disabled=true;
   try{
    const r=await api(hash?'/api/relations/import':'/api/relations/preview',{method:'POST',headers:{'X-CSRF-TOKEN':csrf},body:data});
    if(r.id){location.href='/relations?input='+enc(r.id)+(r.run?'&runs='+enc(r.run):'');return}
    hash=r.hash;
    $('#relation-preview').innerHTML='<strong>预览：</strong>'+r.shipments+' 票运单，'+r.charges+' 条收费（'+r.statements+' 张账单，'+r.adjustments+' 条待关联调整），'+r.unknownTracking+' 条未知运单，'+r.uncoveredShipments+' 票日期无合同版本。'+
     ((r.contracts||[]).length?'<br>合同版本：'+r.contracts.map(c=>esc(String(c.from)+' ~ '+String(c.through))+'（'+esc(c.peakBillingMode==='BUNDLED_IN_BASE'?'旺季并入 BASE':'旺季单列')+'）').join('；'):'')+
     ((r.issues||[]).length?'<br>提示：'+r.issues.map(esc).join('；'):'');
    button.textContent='确认导入并复算';
   }catch(err){warn(err)}
   button.disabled=false;
  };
 }
 if(id)await relationDetail(id,w.manage);
 await billsPanel(contracts,w);
}
async function billsPanel(contracts,w){
 const host=$('#bill-panel');if(!host)return;
 if(!w.manage||!contracts.length){host.innerHTML='';return}
 host.innerHTML=box('账单原件：图片或 PDF','<p>上传承运商账单原件（PDF，或按顺序多选的 PNG/JPEG 图片）。解析完成后对照页图逐行录入账单明细并选择依据文字；确认后写入新收费关系，按已发布合同复算。</p>'+
  '<form id="bill-upload"><div class="filters"><label>已发布合同<select name="contractKey" required>'+contracts.map(c=>'<option value="'+esc(c.carrier+'|'+c.contract)+'">'+esc(c.carrier)+' / '+esc(c.contract)+'</option>').join('')+'</select></label>'+input('statement','账单号')+
  '<label>账单原件<input type="file" name="file" accept="application/pdf,.pdf,.png,.jpg,.jpeg,image/png,image/jpeg" multiple required></label></div>'+
  '<p id="bill-upload-status" role="status"></p><div class="actions"><button id="bill-upload-submit">上传并解析</button></div></form>')+
  box('账单表：CSV / XLSX','<p style="overflow-wrap:anywhere">上传承运商提供的结构化账单表（模板列：bill,tracking,base_line,base_cents,supp_line,supp_cents,supp_ref,credit_line,credit_cents,credit_ref,currency,weight_g）。系统按模板确定性映射基础费、补收与冲销行，进入同一人工核对与确认流程；大批量导入仍使用上方关系导入。</p>'+
  '<form id="bill-statement-upload"><div class="filters"><label>已发布合同<select name="contractKey" required>'+contracts.map(c=>'<option value="'+esc(c.carrier+'|'+c.contract)+'">'+esc(c.carrier)+' / '+esc(c.contract)+'</option>').join('')+'</select></label>'+
  '<label>账单表（CSV/XLSX）<input type="file" name="file" accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" required></label></div>'+
  '<p id="bill-statement-status" role="status"></p><div class="actions"><button id="bill-statement-submit">上传并映射</button></div></form>')+
  '<div id="bill-list"></div><div id="bill-detail"></div>';
 const form=$('#bill-upload');
 form.onsubmit=async e=>{
  e.preventDefault();
  const data=new FormData(form),hint=$('#bill-upload-status');
  const key=String(data.get('contractKey')||''),at=key.lastIndexOf('|');
  if(at<0)return warn(Error('请选择已发布合同'));
  data.set('carrier',key.slice(0,at));data.set('contract',key.slice(at+1));
  hint.textContent='正在上传并进入解析队列…';
  try{const r=await api('/api/relations/bills/uploads',{method:'POST',headers:{'X-CSRF-TOKEN':csrf},body:data});
   await watchBill(r.taskId,hint);await renderBillList();
  }catch(err){warn(err);hint.textContent=''}
 };
 const statement=$('#bill-statement-upload');
 if(statement)statement.onsubmit=async e=>{
  e.preventDefault();
  const data=new FormData(statement),hint=$('#bill-statement-status');
  const key=String(data.get('contractKey')||''),at=key.lastIndexOf('|');
  if(at<0)return warn(Error('请选择已发布合同'));
  data.set('carrier',key.slice(0,at));data.set('contract',key.slice(at+1));
  hint.textContent='正在上传并映射账单表…';
  try{const r=await api('/api/relations/bills/statements',{method:'POST',headers:{'X-CSRF-TOKEN':csrf},body:data});
   hint.textContent=(r.duplicate?'该文件已接收：':'已映射 ')+r.statement+' · '+r.lines+' 行';
   if(r.billId)await renderBill(r.billId);await renderBillList();
  }catch(err){warn(err);hint.textContent=''}
 };
 await renderBillList();
}
async function renderBillList(){
 const target=$('#bill-list');if(!target)return;
 let list=[];try{list=await api('/api/relations/bills')}catch(e){return}
 target.innerHTML=list.length?table('账单号|承运商 / 合同|来源|页数|行数|状态|上传时间|操作',list.map(b=>[
  esc(b.statement_number),esc(b.carrier)+' / '+esc(b.contract_number),b.source_kind==='IMAGE'?'图片':b.source_kind==='SHEET'?'CSV/XLSX':'PDF',
  b.source_kind==='SHEET'?'—':esc(String(b.page_count)),esc(String(b.line_count)),status(b.status),when(b.filled_at),
  b.status==='CONFIRMED'&&b.input_revision_id?link('/relations?input='+b.input_revision_id,'查看复算'):'<button type="button" data-bill-open="'+esc(b.id)+'">核对并确认</button>'
 ])):'<p>尚未上传账单原件或账单表；可在上方对应表单上传 PDF/图片或 CSV/XLSX。</p>';
 target.querySelectorAll('[data-bill-open]').forEach(btn=>btn.onclick=()=>renderBill(btn.dataset.billOpen).catch(warn));
}
async function watchBill(taskId,hint){
 for(let attempt=0;attempt<150;attempt++){
  const r=await api('/api/relations/bills/tasks/'+enc(taskId));
  hint.textContent='解析任务 '+String(taskId).slice(0,8)+' · '+(labels[r.status]||r.status)+(r.diagnostic?' · '+r.diagnostic:'');
  if(r.status==='READY'&&r.billId){await renderBill(r.billId);return}
  if(r.status==='FAILED'||r.status==='CANCELLED'){hint.textContent+=' · 原件已保留，可重新上传';return}
  await new Promise(resolve=>setTimeout(resolve,2000));
 }
 hint.textContent='解析仍在进行，稍后刷新本页查看结果。';
}
async function renderBill(id){
 const host=$('#bill-detail');if(!host)return;
 const data=await api('/api/relations/bills/'+enc(id));
 const confirmed=data.status==='CONFIRMED';
 const lines=(data.lines||[]).map(l=>({lineNumber:l.line_number,externalLineId:l.external_line_id,tracking:l.tracking_raw,
  feeCode:l.fee_code,lineKind:l.line_kind,referenceLine:l.reference_line,billedGrams:l.billed_grams,amountCents:l.amount_cents,
  sourcePage:l.source_page,anchorIds:JSON.parse(l.anchors||'[]').map(a=>a.id),note:l.note}));
 if(!lines.length)lines.push({lineNumber:1,externalLineId:'',tracking:'',feeCode:'BASE',lineKind:'ORIGINAL',referenceLine:'',billedGrams:null,amountCents:null,sourcePage:null,anchorIds:[],note:''});
 let active=0;
 host.innerHTML=box('账单候选 · '+esc(data.statement_number),
  '<p>'+esc(data.carrier)+' / '+esc(data.contract_number)+' · '+(data.source_kind==='IMAGE'?'图片原件':data.source_kind==='SHEET'?'CSV/XLSX 账单表':'PDF 原件')+' · '+status(data.status)+
  (confirmed&&data.input_revision_id?' · '+link('/relations?input='+data.input_revision_id,'查看复算结果'):'')+'</p>'+
  (confirmed?'<p class="notice">该候选已确认并写入收费关系，明细不可改写。</p>':'')+
  '<div class="actions"><button type="button" id="bill-add-line">添加一行</button><button type="button" id="bill-save-lines">保存明细</button><button type="button" id="bill-confirm">确认并复算</button>'+link('/api/relations/bills/'+enc(id)+'/source','查看账单原件','btn quiet')+'</div>'+
  '<p id="bill-line-status" role="status"></p><div id="bill-lines"></div><div id="bill-pages"></div>');
 const drawLines=()=>{
  const target=$('#bill-lines');
  target.innerHTML='<div class="table-wrap"><table style="min-width:1100px"><thead><tr><th>行</th><th>账单行号</th><th>运单号</th><th>类型</th><th>费目</th><th>原行号</th><th>计费克</th><th>金额（分）</th><th>依据</th><th>说明</th><th></th></tr></thead><tbody>'+
   lines.map((line,index)=>'<tr data-line-row="'+index+'" class="'+(index===active?'active':'')+'"><td>'+esc(String(line.lineNumber))+'</td>'+
    '<td><input data-index="'+index+'" data-field="externalLineId" value="'+esc(line.externalLineId)+'" size="5"></td>'+
    '<td><input data-index="'+index+'" data-field="tracking" value="'+esc(line.tracking)+'" size="13"></td>'+
    '<td><select data-index="'+index+'" data-field="lineKind">'+[['ORIGINAL','原始收费'],['SUPPLEMENT','补收'],['CREDIT','冲销']].map(([k,v])=>'<option value="'+k+'" '+(line.lineKind===k?'selected':'')+'>'+v+'</option>').join('')+'</select></td>'+
    '<td><input data-index="'+index+'" data-field="feeCode" value="'+esc(line.lineKind==='ORIGINAL'?line.feeCode:'')+'" size="7" '+(line.lineKind==='ORIGINAL'?'':'disabled')+'></td>'+
    '<td><input data-index="'+index+'" data-field="referenceLine" value="'+esc(line.referenceLine)+'" size="5" '+(line.lineKind==='ORIGINAL'?'disabled':'')+'></td>'+
    '<td><input type="number" min="0" data-index="'+index+'" data-field="billedGrams" value="'+(line.billedGrams==null?'':esc(String(line.billedGrams)))+'"></td>'+
    '<td><input type="number" data-index="'+index+'" data-field="amountCents" value="'+(line.amountCents==null?'':esc(String(line.amountCents)))+'"></td>'+
    '<td><small>'+esc(line.sourcePage?('第 '+line.sourcePage+' 页 · '+line.anchorIds.length+' 处'):'人工录入')+'</small></td>'+
    '<td><input data-index="'+index+'" data-field="note" value="'+esc(line.note)+'" size="10"></td>'+
    '<td><button type="button" data-line-pick="'+index+'">选中</button><button type="button" data-line-remove="'+index+'">删除</button></td></tr>').join('')+
   '</tbody></table></div>';
  target.querySelectorAll('input,select').forEach(el=>{
   el.onchange=()=>{
    const index=Number(el.dataset.index),field=el.dataset.field;
    lines[index][field]=el.type==='number'?(el.value===''?null:Number(el.value)):el.value;
    if(field==='lineKind')drawLines();
   };
  });
  target.querySelectorAll('[data-line-pick]').forEach(btn=>btn.onclick=()=>{
   active=Number(btn.dataset.linePick);drawLines();
   $('#bill-line-status').textContent='已选中第 '+lines[active].lineNumber+' 行，点击下方识别文字加入该行依据。';
  });
  target.querySelectorAll('[data-line-remove]').forEach(btn=>btn.onclick=()=>{
   if(lines.length<2){warn(Error('至少保留一行'));return}
   lines.splice(Number(btn.dataset.lineRemove),1);active=0;drawLines();
  });
 };
 const drawPages=()=>{
  const target=$('#bill-pages');
  if(!(data.pages||[]).length){target.innerHTML='';return}
  target.innerHTML='<h3>账单原件页图与识别文字</h3><p>先选中明细行，再点击文字把位置加入该行依据。</p>'+data.pages.map(p=>{
   const anchors=JSON.parse(p.anchors||'[]');
   return '<section class="document-page"><h4>第 '+p.page_number+' 页 · '+(p.method==='OCR'?'本地OCR，需人工核对':'PDF文本')+'</h4><div class="page-canvas"><img loading="lazy" alt="账单第 '+p.page_number+' 页" src="/api/tariffs/candidates/'+enc(data.candidate_id)+'/pages/'+p.page_number+'/image"><svg viewBox="0 0 '+Number(p.width)+' '+Number(p.height)+'" aria-hidden="true">'+anchors.map(a=>'<rect id="bill-anchor-'+esc(a.id)+'" x="'+Number(a.x)+'" y="'+Number(a.y)+'" width="'+Number(a.width)+'" height="'+Number(a.height)+'"/>').join('')+'</svg></div><details><summary>查看识别文字与定位</summary><div class="page-anchors">'+anchors.map(a=>'<button type="button" data-bill-anchor="'+esc(a.id)+'" data-bill-page="'+p.page_number+'">'+esc(a.text)+'</button>').join(' ')+'</div></details></section>';
  }).join('');
  target.querySelectorAll('[data-bill-anchor]').forEach(btn=>btn.onclick=()=>{
   const page=Number(btn.dataset.billPage),line=lines[active];
   if(!line)return;
   if(line.sourcePage!==page){line.sourcePage=page;line.anchorIds=[];}
   if(!line.anchorIds.includes(btn.dataset.billAnchor))line.anchorIds.push(btn.dataset.billAnchor);
   const rect=target.querySelector('#bill-anchor-'+CSS.escape(btn.dataset.billAnchor));
   if(rect){rect.classList.add('active');rect.scrollIntoView({block:'center',behavior:'instant'});}
   drawLines();
  });
 };
 if(confirmed){
  $('#bill-add-line').disabled=true;$('#bill-save-lines').disabled=true;$('#bill-confirm').disabled=true;
 }else{
  $('#bill-add-line').onclick=()=>{
   lines.push({lineNumber:lines.length+1,externalLineId:'',tracking:'',feeCode:'BASE',lineKind:'ORIGINAL',referenceLine:'',billedGrams:null,amountCents:null,sourcePage:null,anchorIds:[],note:''});
   active=lines.length-1;drawLines();
  };
  $('#bill-save-lines').onclick=async()=>{
   try{
    await api('/api/relations/bills/'+enc(id)+'/lines',{method:'PUT',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/json'},body:JSON.stringify({lines:lines.map(line=>({
     line_number:line.lineNumber,external_line_id:line.externalLineId,tracking:line.tracking,fee_code:line.feeCode,
     line_kind:line.lineKind,reference_line:line.referenceLine,billed_grams:line.billedGrams,amount_cents:line.amountCents,
     source_page:line.sourcePage,anchor_ids:line.anchorIds,note:line.note}))})});
    $('#bill-line-status').textContent='明细已保存。';await renderBillList();
   }catch(err){warn(err)}
  };
  $('#bill-confirm').onclick=async()=>{
   if(!confirm('确认后账单明细写入收费关系并按已发布合同复算，是否继续？'))return;
   try{const r=await api('/api/relations/bills/'+enc(id)+'/confirm',{method:'POST',headers:{'X-CSRF-TOKEN':csrf}});location.href='/relations?input='+enc(r.id)+(r.run?'&runs='+enc(r.run):'')}
   catch(err){warn(err)}
  };
 }
 drawLines();drawPages();
}
function caseStatus(c){return status(c.statusLabel||c.status)}
function caseAction(id,op,version,fields,label,quiet){
 return '<form class="filters case-action" data-id="'+esc(id)+'" data-op="'+esc(op)+'"'+(version!=null?' data-version="'+esc(version)+'"':'')+'>'+
  (version!=null?hidden('version',version):'')+fields+'<button class="'+(quiet?'quiet':'')+'">'+label+'</button></form>';
}
async function alertsPage(w){
 const state=params.get('state')||'';
 const data=await api('/api/alerts'+(state?'?state='+enc(state):''));
 const summary=data.summary||{};
 const filters=[['','全部'],['OPEN','待处理'],['ACKNOWLEDGED','已确认'],['RESOLVED','已恢复']]
  .map(([value,name])=>link('/alerts'+(value?'?state='+value:''),name,(state===value?'btn':'btn quiet'))).join(' ');
 const rows=data.alerts.map(a=>[
  when(a.last_seen_at),esc(a.severity),esc(a.business_type),esc(a.business_id),
  esc(a.code)+' · '+esc(a.message),status(a.state)+' ×'+esc(String(a.occurrences)),
  a.state!=='RESOLVED'
   ?(a.state==='OPEN'&&(w.write||w.manage)?'<button type="button" data-ack="'+esc(a.id)+'">确认</button> ':'')+
    (w.manage?'<button type="button" data-resolve="'+esc(a.id)+'">恢复</button>':'')
   :esc(a.resolved_by||''),
  link('/traces?business='+encodeURIComponent(a.business_id),'追踪')]);
 root.innerHTML=box('告警中心','<p>告警来自真实的导入、复算、文档提取与核销失败。确认表示已知悉，恢复表示已处理；同一业务对象重试成功后，待处理告警会自动恢复。</p>'+
  '<p>待处理 '+esc(String(summary.open||0))+' · 已确认 '+esc(String(summary.acknowledged||0))+' · 已恢复 '+esc(String(summary.resolved||0))+'</p>'+
  '<p class="actions">'+filters+'</p>'+table('最近出现|级别|类型|业务编号|告警|状态|操作|追踪',rows,'1180px'));
 root.querySelectorAll('[data-ack]').forEach(button=>button.onclick=async()=>{
  button.disabled=true;
  try{await send('/api/alerts/'+enc(button.dataset.ack)+'/ack',{});location.reload()}
  catch(err){warn(err);button.disabled=false}
 });
 root.querySelectorAll('[data-resolve]').forEach(button=>button.onclick=async()=>{
  button.disabled=true;
  try{await send('/api/alerts/'+enc(button.dataset.resolve)+'/resolve',{note:'页面确认已恢复'});location.reload()}
  catch(err){warn(err);button.disabled=false}
 });
}
async function tracesPage(w){
 const business=params.get('business')||'';
 const data=business?await api('/api/traces?business='+encodeURIComponent(business)):null;
 const events=data?data.events:[],alerts=data?data.alerts:[];
 const eventRows=events.map(e=>[when(e.created_at),esc(e.action),esc(e.resource_id),
  '<code>'+esc(JSON.stringify(e.detail||{}))+'</code>',link('/traces?business='+encodeURIComponent(e.resource_id),'以此编号追踪')]);
 const alertRows=alerts.map(a=>[esc(a.code)+' · '+esc(a.message),status(a.state),when(a.last_seen_at),
  link('/alerts',where(a.state))]);
 root.innerHTML=box('业务追踪','<p>输入运单输入、复算批次、文档任务、案件或运单编号，查看该业务对象的事件与告警。追踪记录来自审计事件，不依赖外部追踪服务的服务列表。</p>'+
  '<form id="trace-form">'+input('business','业务编号',business)+'<button>查询</button></form>'+
  (data?'<p>'+esc(data.business)+' · '+events.length+' 个事件 · '+alerts.length+' 条告警</p>'+
   table('时间|操作|资源编号|事件内容|操作',eventRows,'1100px')+
   table('告警|状态|最近出现|操作',alertRows,'900px'):''));
 const form=$('#trace-form');
 if(form)form.onsubmit=e=>{e.preventDefault();const value=new FormData(form).get('business');location.href='/traces'+(value?'?business='+encodeURIComponent(value):'')};
}
function where(state){return state==='OPEN'?'待处理':state==='ACKNOWLEDGED'?'已确认':'已恢复'}
const caseFilterKeys=['status','source','tracking','q','from','to'];
const caseStatusChoices=[['PENDING_REVIEW','待复核'],['DISPUTE_SENT','已登记提交'],['DRAFT','草稿'],['RETURNED','已退回'],['APPROVED','已批准'],['REGISTERED','已登记'],['IN_PROGRESS','处理中'],['CLOSED','已结案'],['CANCELLED','已取消']];
function caseHref(offset){
 const query=new URLSearchParams();
 caseFilterKeys.forEach(k=>{const value=(params.get(k)||'').trim();if(value)query.set(k,value)});
 if(offset)query.set('offset',String(offset));
 const text=query.toString();
 return '/cases'+(text?'?'+text:'');
}
async function casesPage(w){
 const offset=Math.max(0,parseInt(params.get('offset')||'0',10)||0);
 const query=new URLSearchParams();
 caseFilterKeys.forEach(k=>{const value=(params.get(k)||'').trim();if(value)query.set(k==='from'?'updatedFrom':k==='to'?'updatedTo':k,value)});
 query.set('offset',String(offset));query.set('limit','25');
 const data=await api('/api/cases/search?'+query.toString()),list=data.items||[],total=data.total||0;
 const id=params.get('case');
 const rows=list.map(c=>[
  esc(c.title||'—')+'<br><small>'+esc(String(c.tracking||''))+'</small>',
  esc(c.case_source==='RELATION'?'新关系':'旧案件'),esc(String(c.currency||'')),
  money(c.claim)+' 元',c.accepted==null?'待回执':money(c.accepted)+' / '+money(c.rejected),
  money(c.paid)+' 元',money(c.remaining)+' 元',caseStatus(c),link('/cases?case='+enc(c.id),'查看处理')]);
 const intro=box('案件与核销','<p>案件只能从'+link('/relations','新关系复算')+'中已确认的可申诉差额建立。登记表示系统内提交，不等于承运商已送达；认可/驳回、每笔到账和冲正分别记录，净到账达到认可金额且无未决事项后才可结案。</p>'+
  '<p>企业空间须由经办建案送审、另一人复核，财务登记到账；个人空间可由所有者独立完成。</p>');
 const filterForm='<form class="filters" id="case-filters">'+
  '<label>状态'+select('status',[['','全部'],...caseStatusChoices],params.get('status')||'')+'</label>'+
  '<label>来源'+select('source',[['','全部'],['LEGACY','旧案件'],['RELATION','新关系']],params.get('source')||'')+'</label>'+
  '<label>运单号<input name="tracking" maxlength="120" value="'+esc(params.get('tracking')||'')+'"></label>'+
  '<label>案件名称<input name="q" maxlength="120" value="'+esc(params.get('q')||'')+'"></label>'+
  '<label>更新时间从<input type="date" name="from" value="'+esc(params.get('from')||'')+'"></label>'+
  '<label>更新时间到<input type="date" name="to" value="'+esc(params.get('to')||'')+'"></label>'+
  '<button>筛选</button>'+link('/cases','重置')+'</form>';
 const pager='<div class="actions"><span>共 '+esc(total)+' 件'+(list.length?'，本页 '+(offset+1)+'–'+(offset+list.length)+' 件':'')+'</span>'+
  (offset>0?link(caseHref(Math.max(0,offset-25)),'上一页','btn'):'')+
  (offset+list.length<total?link(caseHref(offset+25),'下一页','btn'):'')+'</div>';
 root.innerHTML=intro+box('案件列表',filterForm+(list.length?table('案件|来源|币种|申诉|认可 / 驳回|净到账|待核销|状态|操作',rows,'1150px'):'<p class="notice">没有符合条件的案件。</p>')+pager)+'<div id="case-detail"></div>';
 const form=$('#case-filters');
 form.onsubmit=e=>{
  e.preventDefault();const query=new URLSearchParams();
  new FormData(form).forEach((value,key)=>{const text=String(value).trim();if(text)query.set(key,text)});
  const text=query.toString();location.href='/cases'+(text?'?'+text:'');
 };
 if(id)await caseDetail(id);
 else if(list.length)root.querySelector('#case-detail').innerHTML=link('/cases?case='+enc(list[0].id)+caseFilterKeys.map(k=>{const v=(params.get(k)||'').trim();return v?'&'+k+'='+enc(v):''}).join(''),'打开本页最近案件','btn');
}
async function caseDetail(id){
 const d=await api('/api/cases/'+enc(id)),a=d.actions||{};
 const metrics=[['申诉金额',money(d.claim)+' '+esc(d.currency)],['认可 / 驳回',d.accepted==null?'待回执':money(d.accepted)+' / '+money(d.rejected)],
  ['净到账',money(d.paid)],['待核销',money(d.remaining)],['状态',caseStatus(d)],['版本',esc(d.version)]];
 const kpi='<div class="metrics">'+metrics.map(([label,v])=>'<article>'+esc(label)+'<strong>'+v+'</strong></article>').join('')+'</div>';
 const meta=[['案件名称',d.title],['来源',d.case_source==='RELATION'?'新关系差额':'旧案件'],
  ['运单',d.tracking],['创建人',d.created_by],['送审人 / 时间',(d.submitted_by||'—')+' / '+(d.submitted_at?when(d.submitted_at):'—')],
  ['批准人 / 时间',(d.approved_by||'—')+' / '+(d.approved_at?when(d.approved_at):'—')],
  ['登记凭据',d.registered_reference],['结案时间 / 原因',(d.closed_at?when(d.closed_at):'—')+' / '+(d.close_reason||'—')],
  ['重开时间 / 原因',(d.reopened_at?when(d.reopened_at):'—')+' / '+(d.reopen_reason||'—')]];
 const metaTable=table('项目|内容',meta.map(([k,v])=>[esc(k),esc(v??'—')]));
 const allocations=table('运单|费目|账单/行|义务|分配金额|状态',(d.allocations||[]).map(x=>[
  esc(x.tracking_normalized||'—'),esc(x.fee_code||'—'),esc(String(x.statement_number||'')+' / '+String(x.external_line_id||'')),
  esc(x.obligation_key==='DUPLICATE'?'重复收费':String(x.obligation_key||'')),money(x.amount)+' 元',esc(x.state==='RELEASED'?'已释放':x.state==='REGISTERED'?'登记占用':'草稿预留')]),'1050px');
 const entries=(d.entries||[]).length?table('流水|金额|登记人|凭证说明|操作',(d.entries||[]).map(e=>[
  esc(e.reference),money(e.amount)+' 元',esc(e.actor),esc(e.note),
  e.reversed?'已冲正':e.amount>0&&a.reverse?'<details><summary>冲正</summary>'+
   caseAction(id,'reversals',null,hidden('entry',e.id)+
    '<label>冲正金额<input name="amount" type="number" step="0.01" min="0.01" max="'+esc(Number(e.amount).toFixed(2))+'" value="'+esc(Number(e.amount).toFixed(2))+'" required></label>'+
    '<label>冲正流水号<input name="reference" maxlength="100" required></label>'+
    '<label>冲正原因<input name="note" maxlength="400" required></label>','确认冲正'):'—'])):'<p>尚无到账流水。</p>';
 let actions='';
 if(a.edit)actions+=caseAction(id,'update',d.version,
  '<label>申诉金额<input name="amount" type="number" step="0.01" min="0.01" value="'+esc(Number(d.claim).toFixed(2))+'" required></label>'+
  '<label>案件名称<input name="title" maxlength="200" value="'+esc(d.title||'')+'" required></label>'+
  '<label>更正说明<input name="reason" maxlength="400"></label>','保存草稿',true);
 if(a.submit)actions+=caseAction(id,'submit',d.version,'','送审');
 if(a.return)actions+=caseAction(id,'return',d.version,'<label>退回原因<input name="reason" maxlength="400" required></label>','退回修改',true);
 if(a.approve)actions+=caseAction(id,'approve',d.version,'','批准');
 if(a.reopenApproval)actions+=caseAction(id,'reopen',d.version,'<label>撤回批准原因<input name="reason" maxlength="400" required></label>','撤回批准',true);
 if(a.register)actions+=caseAction(id,'register',d.version,'<label>登记凭据<input name="reference" maxlength="160" required></label>','登记提交',true);
 if(a.cancel)actions+=caseAction(id,'cancel',d.version,'<label>取消原因<input name="reason" maxlength="400" required></label>','取消案件',true);
 if(a.decision)actions+=caseAction(id,'decision',null,
  '<label>回执编号<input name="reference" maxlength="100" required></label>'+
  '<label>认可金额（'+esc(d.currency)+'）<input name="accepted" type="number" step="0.01" min="0" max="'+esc(Number(d.claim).toFixed(2))+'" value="'+esc(Number(d.claim).toFixed(2))+'" required></label>'+
  '<label>回执说明<input name="note" maxlength="400" required></label>','登记最终回执');
 if(a.payment)actions+=caseAction(id,'payments',null,
  '<label>到账流水号<input name="reference" maxlength="100" required></label>'+
  '<label>到账金额（'+esc(d.currency)+'）<input name="amount" type="number" step="0.01" min="0.01" max="'+esc(Number(d.remaining).toFixed(2))+'" required></label>'+
  '<label>凭证说明<input name="note" maxlength="400" required></label>','登记到账');
 if(a.close)actions+=caseAction(id,'close',d.version,'<label>结案说明（全部驳回时必填）<input name="reason" maxlength="400"></label>','确认结案',true);
 root.querySelector('#case-detail').innerHTML=box('案件处理 · '+esc(d.title||''),kpi+metaTable)+
  box('金额分配',allocations+'<p>已确认差额只能被案件占用一次；结案不释放已登记额度，取消才释放未登记预留。</p>')+
  box('到账与冲正',entries)+
  (actions?'<section><h2>可执行操作</h2><div class="case-actions">'+actions+'</div></section>':'<p class="notice">当前身份没有可执行操作，或案件已结束。</p>');
 root.querySelectorAll('#case-detail .case-action').forEach(form=>{
  form.onsubmit=async e=>{
   e.preventDefault();const data=new FormData(form),button=form.querySelector('button');button.disabled=true;
   const fields={};data.forEach((v,k)=>fields[k]=v);
   try{
    const r=await api('/api/cases/'+enc(form.dataset.id)+'/'+form.dataset.op,
     {method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams(fields)});
    if(r.duplicate){$('#message').hidden=false;$('#message').textContent='已登记过相同凭证，金额未重复计算';return}
    location.href='/cases?case='+enc(id);return;
   }catch(err){warn(err)}finally{button.disabled=false}
  };
 });
}
function records(w){
 const data=w.data;
 if(!data)return '<p>请先导入数据。</p>';
 const ups=data.kind==='UPS',contract=data.contract;
 if(route==='/rates')return ups?paged('承运商|服务|区域|计费区间（磅）|基础费（美元）|生效日期',data.seeds.carrier_rate_card.map(x=>[x.carrier_code,x.service_level,x.zone,x.weight_tier_min_lbs+'–'+x.weight_tier_max_lbs,x.contract_base_rate_usd,x.effective_date].map(esc))):
 '<p>'+esc(contract.contractId)+' · '+esc(contract.carrierId)+' · 体积除数 '+esc(contract.volumetricDivisorCm3PerKg)+' · 人民币</p>'+paged('版本|生效日期|结束日期|首重|续重|偏远费',contract.rates.map(x=>[x.rateId,x.from,x.through,(x.firstGrams||500)+' 克 / '+money((x.firstCents??x.first500gCents)/100),(x.stepGrams||500)+' 克 / '+money((x.stepCents??x.eachExtra500gCents)/100),money(x.remoteFeeCents/100)].map(esc)));
 if(route==='/warehouse')return paged('运单号|日期|实重|长 × 宽 × 高|状态',(ups?data.tables.raw_wms_package_scans:data.shipments).map(x=>(ups?[x.tracking_id,x.scan_timestamp,x.actual_scale_weight+' 磅',[x.package_length_in,x.package_width_in,x.package_height_in].join(' × ')+' 英寸','已扫描']:[x.trackingId,x.shipDate,x.scaleGrams+' 克',[x.lengthCm,x.widthCm,x.heightCm].join(' × ')+' 厘米',x.status==='HANDED_OVER'?'已交运':'已取消']).map(esc)));
 return paged('账单号|运单号|来源或费目|计费重量|金额',ups?[...data.tables.raw_edi_ups_invoices,...data.tables.raw_portal_extracted_invoices].map(x=>[x.carrier_invoice_id||x.invoice_number,x.tracking_id,x.carrier_invoice_id?'电子账单':'门户提取',x.billed_weight+' 磅',money(x.total_billed_amount??x.grand_total)+' 美元'].map(esc)):
 data.statements.flatMap(st=>st.lines.map(x=>[x.statementId,x.trackingId,x.chargeCode==='BASE'?'基础费':x.chargeCode==='REMOTE'?'偏远费':x.chargeCode,x.reportedGrams+' 克',money(x.amountCents/100)+' 元'].map(esc))));
}
function filters(states){
 const pick=(key,title,choices)=>'<label>'+title+select(key,[['','全部'],...choices],params.get(key))+'</label>';
 const field=(key,title,type='text')=>'<label>'+title+'<input type="'+type+'" name="'+key+'" value="'+esc(params.get(key))+'"></label>';
 const dates=new Date(),iso=d=>d.toISOString().slice(0,10);
 return '<form class="filters">'+hidden('run',params.get('run')||current)+(params.get('scope')==='proof'?hidden('scope','proof'):'')+field('q','运单号')+field('invoice','发票或账单号')+
 pick('status','核验结果',[['CLEAN','正常'],['ANOMALY_DETECTED','发现异常'],['UNMATCHED_SHIPMENT','未知运单'],['AWAITING_INVOICE','等待账单'],['UNRATEABLE_NO_TARIFF_MATCH','费率缺失']])+
 pick('channel','渠道',[['UPS_EDI','电子账单'],['PORTAL_PDF_AI','门户提取'],['CARRIER_STATEMENT','承运商账单']])+
 pick('urgency','申诉时效',['有效期内','即将到期','已过期','已登记','待核实'].map(x=>[x,x]))+pick('state','复核状态',states.map(x=>[x,x]))+
 field('from','开始日期','date')+field('to','结束日期','date')+'<button>筛选</button>'+link('?run='+current,'重置')+'</form><div class="actions">'+[7,30,0].map(n=>{const d=new Date(dates);d.setUTCDate(n?d.getUTCDate()-n+1:1);return link('?run='+current+'&from='+iso(d)+'&to='+iso(dates),n?'近 '+n+' 天':'本月')}).join('')+'</div>';
}
function bars(rows,key,values){
 const count=new Map();
 for(const x of rows)for(const v of values(x))if(v)count.set(v,(count.get(v)||0)+1);
 const max=Math.max(...count.values(),1);
 return [...count].sort(([a],[b])=>a.localeCompare(b)).map(([v,n])=>'<a class="bar" href="/results?run='+current+'&'+key+'='+enc(v)+(key==='from'?'&to='+enc(v):'')+'"><span>'+esc(v)+'</span><i><b style="width:'+100*n/max+'%"></b></i><strong>'+n+'</strong></a>').join('')||'<p>暂无数据</p>';
}
let current;
let contractDraft=null,contractSource=null;
function countedBars(counts,key){
 const max=Math.max(...counts.map(x=>Number(x.count)),1);
 return counts.map(x=>'<a class="bar" href="/results?run='+current+'&'+key+'='+enc(x.value)+(key==='from'?'&to='+enc(x.value):'')+'"><span>'+esc(x.value)+'</span><i><b style="width:'+100*Number(x.count)/max+'%"></b></i><strong>'+esc(x.count)+'</strong></a>').join('')||'<p>暂无数据</p>';
}
function resultPager(headers,rows,total,page){
 const url=n=>{const q=new URLSearchParams(params);q.set('run',current);q.set('page',n);return '?'+q};
 return table(headers,rows)+'<div class="actions pager">共 '+total+' 条　 第 '+page+' 页 '+(page>1?link(url(page-1),'上一页','btn quiet'):'')+(page*20<total?link(url(page+1),'下一页','btn quiet'):'')+'</div>';
}
async function results(w){
 const runs=w.runs.filter(x=>x.status==='COMPLETED');
 current=params.get('run')||runs[0]?.id;
 if(!current){
 root.innerHTML='<section class="hero"><h2>开始第一次运费核验</h2><p>导入合成样例或自己的费率、运单和账单，再运行对账。</p><div class="actions">'+(w.manage?samples()+link('/upload','导入我的数据','btn'):'')+link('/tasks','查看任务','btn')+'</div></section>'+box('最近任务',jobs(w,w.runs.slice(0,4)));return}
 $('#actions').innerHTML=select('run',runs.map(r=>[r.id,r.name+' · '+when(r.created_at)]),current);
 $('#actions select').onchange=e=>location.href='?run='+e.target.value;
 const query=new URLSearchParams(params);query.delete('page');query.delete('run');
 const claims=route==='/claims',charts=route==='/'||route==='/analysis';
 const summary=await api('/api/queue/'+current+'/summary?'+query+'&charts='+charts);
 if(claims)query.set('scope','pending');
 const usd=summary.currencies.some(x=>x.currency==='USD');
 const path='/results?run='+current;
 const amounts=summary.currencies.map(x=>money(x.pending_amount)+' '+(x.currency==='USD'?'美元':x.currency==='CNY'?'元':x.currency)).join(' / ')||'暂无数据';
 const kpi='<div class="metrics">'+[[path,'核验运单',summary.total+' 票'],['/claims?run='+current,'可复核运单',summary.pending+' 票'],['/claims?run='+current,'待复核争议金额',amounts]].map(([url,label,v])=>'<article>'+link(url,label)+'<strong>'+esc(v)+'</strong></article>').join('')+'</div>';
 const plots=charts?'<div class="two-col">'+box('异常原因分布',countedBars(summary.reasons,'reason'))+box('每日异常运单量',countedBars(summary.dates,'from'))+'</div>':'';
 if(route==='/'){root.innerHTML=kpi+'<section class="actions">'+link(path,'查看核验结果','btn')+link('/tasks','创建对账任务','btn quiet')+(w.manage?link('/upload','导入新账单','btn quiet'):'')+'</section>'+plots+box('最近任务',jobs(w,w.runs.slice(0,5)));return}
 if(route==='/analysis'){root.innerHTML=kpi+plots+box('按承运商查看运单',countedBars(summary.carriers,'carrier'))+box('全批渠道诊断与标准分','<pre>'+esc(summary.statistics)+'</pre>');return}
 const total=Number(claims?summary.pending:summary.total),page=Math.min(Math.max(1,Math.floor(Number(params.get('page')))||1),Math.ceil(total/20)||1);
 const response=await api('/api/queue/'+current+'/page?'+query+'&limit=20&offset='+((page-1)*20));
 const shown=response.rows,bulk=shown.filter(x=>x.bulk);
 const exports='<div class="actions">'+link('/export/'+current+'?'+query,'导出筛选结果','btn quiet')+(usd?link('/export/'+current+'?'+query+'&eligible=true','导出 UPS 待提交清单','btn quiet'):'')+(w.approve&&!w.space.startsWith('org:')&&bulk.length?'<button id="bulk">预览批量审批（本页 '+bulk.length+'）</button>':'')+'</div>';
 const tabs='<div class="actions">'+link('/claims?run='+current,'全部待审')+link(path+'&state='+enc('复核中'),'复核中')+link(path+'&scope=proof','待补凭证')+link(path+'&state='+enc('已登记提交'),'已登记')+'</div>';
 root.innerHTML=box('筛选条件',tabs+filters(summary.states))+kpi+box(claims?'待复核明细':'核验明细',exports+'<div id="preview"></div>'+resultPager('运单号|账单号|合同应收|账单收费|可争议|处理状态|时效|异常原因',shown.map(x=>[link('/shipments/'+current+'/'+enc(x.trackingId),x.trackingId),esc(x.invoice),money(x.expected),money(x.billed),money(x.recoverable),status(x.state),esc(x.urgency),esc(x.reasons)]),total,page));
 root.querySelectorAll('a[href^="/shipments/"]').forEach(a=>a.addEventListener('click',()=>{
 const dest=new URL(location.href);dest.searchParams.set('run',current);
 sessionStorage.setItem('back:'+a.pathname,dest.pathname+dest.search)
 }));
 if($('#bulk'))$('#bulk').onclick=()=>{
 $('#preview').innerHTML='<p class="notice">以下记录每票至少 15 美元。请核实凭证与申诉期限，确认仅在系统内登记。</p><form id="confirm">'+bulk.map((x,i)=>'<label><input style="display:inline;min-width:auto" type="checkbox" checked value="'+i+'"> '+esc(x.trackingId)+' · '+money(x.recoverable)+' 美元 · '+esc(x.urgency)+' · '+esc(x.reasons)+'</label>').join('')+'<button>确认批量登记</button></form>';
 $('#confirm').onsubmit=async e=>{
 e.preventDefault();const selected=[...e.target.querySelectorAll(':checked')].map(i=>bulk[i.value]);
 if(!selected.length)return warn(Error('请至少选择一票'));
 const button=e.target.querySelector('button');button.disabled=true;
 try{const response=await api('/bulk/'+current+'?'+query,{method:'POST',headers:{'Content-Type':'application/json','X-CSRF-TOKEN':csrf},body:JSON.stringify(Object.fromEntries(selected.map(x=>[x.trackingId,x.revision])))});
 await results(w);warn(Error(Object.entries(response).map(([k,v])=>k+' '+v).join('，')))}catch(err){button.disabled=false;warn(err)}
 };
 };
}
async function init(){
 const source=['/rates','/warehouse','/bills'].includes(route);
 const w=await api('/api/workspace');shell(w);
 if(source){
 const id=params.get('dataset')||w.datasets[0]?.id;
 if(id){w.data=(await api('/api/workspace?dataset='+enc(id))).data;
 $('#actions').innerHTML=select('dataset',w.datasets.map(d=>[d.id,d.name+' · '+when(d.created_at)]),id);
 $('#actions select').onchange=e=>location.href='?dataset='+e.target.value}
 root.innerHTML=box('数据版本明细',(w.manage?link('/upload','导入新版本','btn quiet'):'')+records(w));return}
 if(route==='/relations')return relations(w);
 if(route==='/alerts')return alertsPage(w);
 if(route==='/traces')return tracesPage(w);
 if(route==='/cases')return casesPage(w);
 if(route==='/recovery')return recovery(w);
 if(route==='/tariffs')return tariffs(w);
 if(route==='/organizations')return organizations(w);
 if(route==='/upload')return upload(w);
 if(route==='/tasks')return tasks(w);
 if(route==='/carriers'){root.innerHTML=(w.manage?box('新增或更新承运商',post('/carriers',input('code','承运商编号')+input('name','名称'),'保存',false)):'')+box('承运商名录',table('编号|名称',w.carriers.map(c=>[esc(c.code),esc(c.name)])));return}
 if(route==='/history'){root.innerHTML=box('争议处理记录',paged('运单号|状态|更新时间|函件',w.cases.map(c=>[link('/shipments/'+c.run_id+'/'+enc(c.tracking_id),c.tracking_id),status(c.status),when(c.updated_at),c.drafted?link('/cases/'+c.id+'/download','下载函件'):'待编辑'])));return}
 if(route==='/admin'){
 root.innerHTML=box('平台用户',table('用户名|角色|状态|操作',w.users.map(u=>[esc(u.username),labels[u.role],u.enabled?'正常':'停用',u.role==='ADMIN'?'—':post('/admin/user',hidden('username',u.username)+hidden('enabled',!u.enabled)+hidden('role',u.role),u.enabled?'停用':'启用')+(['VIEWER','REVIEWER'].includes(u.role)?post('/admin/user',hidden('username',u.username)+hidden('enabled',u.enabled)+hidden('role',u.role==='VIEWER'?'REVIEWER':'VIEWER'),u.role==='VIEWER'?'授权审核':'改为只读'):'')])))+
 box('服务状态','模型调用'+(w.model?'已配置':'未配置')+'　'+link('http://127.0.0.1:16686','链路追踪')+'　'+link('http://127.0.0.1:9090','运行指标'))+
 box('团队审计记录',paged('时间|操作人|事件|对象',w.events.map(e=>[when(e.created_at),esc(e.actor),esc(e.action),esc(e.resource_id)])));return}
 await results(w)
}
init().catch(e=>{root.textContent='';warn(e)});
async function organizations(w){
 const data=await api('/api/organizations');
 const roles={MANAGER:'企业管理员',LOGISTICS:'物流经办',REVIEWER:'财务审核',CASHIER:'核销人员',VIEWER:'只读成员'};
 const choices=Object.entries(roles).slice(1);
 const spaces=[{space:'',name:'默认空间',role:''},...data.spaces];
 const current=data.current.startsWith('org:')?data.current:'';
 root.innerHTML=box('当前空间 · '+esc(w.spaceName),table('工作空间|我的角色|操作',spaces.map(x=>[esc(x.name),roles[x.role]||'原账号角色',x.space===current?'使用中':post('/api/organizations/switch',hidden('space',x.space),'切换')]))+
 '<p>切换后只显示所选空间的数据。企业管理员邀请物流、审核和核销人员分工处理，个人空间可单人完成。</p>')+
 (data.members.length?box('邀请已注册用户',post('/api/organizations/invite',input('username','成员账号')+select('role',choices),'生成邀请码',false)+'<p id="invite" role="status"></p>')+
 box('成员管理',table('账号|角色|操作',data.members.map(m=>[esc(m.username),roles[m.role],m.role==='MANAGER'?'—':post('/api/organizations/remove',hidden('username',m.username),'移除')]))):'')+
 box('加入企业',post('/api/organizations/join',input('code','一次性邀请码'),'加入并切换',false))+
 box('创建企业',post('/api/organizations/create',input('name','企业名称'),'创建并切换',false));
 for(const form of root.querySelectorAll('form'))form.onsubmit=async e=>{
  e.preventDefault();
  if(form.action.endsWith('/remove')&&!confirm('移除后该成员将失去本企业的访问权限，确认移除？'))return;
  const button=form.querySelector('button');button.disabled=true;
  try{
   const r=await api(form.action,{method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams(new FormData(form))});
   if(r.code){$('#invite').textContent='请私下转交给受邀人，24 小时内有效。邀请码 '+r.code;return}
   if(r.space)await api('/api/organizations/switch',{method:'POST',body:new URLSearchParams({_csrf:csrf,space:r.space})});
   location.replace('/organizations')
  }catch(err){warn(err)}finally{button.disabled=false}
 }
}
const contractLabels={carrier:'承运商编号',contract:'合同业务号',route:'适用路线',service:'适用服务',currency:'币种',from:'生效开始日',through:'生效结束日',divisor:'体积除数（cm³/kg）',dimensionUnit:'尺寸单位',weightUnit:'重量单位',firstGrams:'首重（克）',stepGrams:'续重（克）',firstCents:'首重价格（分）',stepCents:'续重价格（分）',remoteAuthorized:'合同是否授权偏远费',remoteCondition:'偏远费收取条件（8至500字）',remoteFeeCents:'偏远费金额（分）',peakBps:'旺季费率（基点）',peakBase:'旺季计费基数',peakBillingMode:'旺季费账单呈现',rounding:'舍入方式'};
const contractNumbers=new Set(['divisor','firstGrams','stepGrams','firstCents','stepCents','remoteFeeCents','peakBps']);
const contractChoices={route:[['CN-US','中国至美国']],service:[['STANDARD_PARCEL','标准小包']],currency:[['CNY','人民币']],
 dimensionUnit:[['CM','厘米']],weightUnit:[['G','克']],remoteAuthorized:[['false','不授权'],['true','授权']],
 peakBase:[['WEIGHT_SUBTOTAL','仅重量基础费'],['WEIGHT_PLUS_AUTHORIZED_REMOTE','基础费+已授权偏远费']],
 peakBillingMode:[['BUNDLED_IN_BASE','并入基础费'],['SEPARATE_LINE','单独列示']],
 rounding:[['STEP_CEIL_HALF_UP','续重向上取整，旺季四舍五入到分']]};
const contractStatus={DRAFT:'草稿',IN_REVIEW:'待审核',RETURNED:'已退回',PUBLISHED:'已发布',WITHDRAWN:'已撤回',REVISED:'历史修订'};
const contractStatusLabel=s=>status(contractStatus[s]||s);
function contractValueText(field,value){
 if(field==='remoteAuthorized')return value===true||value==='true'?'授权':'不授权';
 const choices=contractChoices[field];
 if(choices)return (choices.find(([k])=>k===value)||[value,value])[1];
 return String(value??'');
}
function contractForm(terms,source){
 const t=Object.assign({carrier:'CN',contract:'',route:'CN-US',service:'STANDARD_PARCEL',currency:'CNY',from:'',through:'',
  divisor:5000,dimensionUnit:'CM',weightUnit:'G',firstGrams:500,stepGrams:100,firstCents:2800,stepCents:400,
  remoteAuthorized:false,remoteCondition:'',remoteFeeCents:0,peakBps:0,peakBase:'WEIGHT_SUBTOTAL',
  peakBillingMode:'BUNDLED_IN_BASE',rounding:'STEP_CEIL_HALF_UP'},terms||{});
 const field=name=>{
  const choices=contractChoices[name];
  if(choices)return '<label>'+contractLabels[name]+select(name,choices,String(t[name]))+'</label>';
  if(name==='remoteCondition')return '<label>'+contractLabels[name]+'<input name="remoteCondition" type="text" value="'+esc(t.remoteCondition??'')+'"></label>';
  const type=contractNumbers.has(name)?'number':(['from','through'].includes(name)?'date':'text');
  return input(name,contractLabels[name],type,t[name]??'');
 };
 return '<form id="tariff" class="filters" '+(source?'data-source="'+esc(source)+'"':'')+'>'+Object.keys(contractLabels).map(field).join('')+
  '<p>金额单位为人民币分。缺失字段不会默认为0；未授权的偏远费不能由账单反推。更正会生成可追溯的新修订，旧修订与旧复核保留。</p><button>'+(source?'保存更正修订':'保存草稿')+'</button></form>';
}
function showContractDiff(v){
 const before=JSON.parse(v.previous_terms||'{}'),after=JSON.parse(v.terms);
 const rows=Object.keys(contractLabels).filter(f=>String(before[f]??'')!==String(after[f]??''))
  .map(f=>[esc(contractLabels[f]),esc(contractValueText(f,before[f])),esc(contractValueText(f,after[f]))]);
 const target=$('#contractDiff');if(!target)return;
 target.innerHTML='<section><h2>第 '+Math.max(1,(v.revision_no||1)-1)+' 版 → 第 '+(v.revision_no||1)+' 版 差异</h2>'+table('字段|上一修订|当前修订',rows)+'</section>';
 target.scrollIntoView({block:'start'});
}
async function tariffs(w){
 const offset=Math.max(0,parseInt(params.get('offset')||'0',10)||0);
 const query=new URLSearchParams();
 ['carrier','contract','status','effectiveOn'].forEach(k=>{const value=(params.get(k)||'').trim();if(value)query.set(k,value)});
 query.set('offset',String(offset));query.set('limit','25');
 const data=await api('/api/tariffs/search?'+query.toString());
 const versions=data.items||[],total=data.total||0;
 const contractFilterKeys=['carrier','contract','status','effectiveOn'];
 const tariffHref=next=>{const q=new URLSearchParams();contractFilterKeys.forEach(k=>{const value=(params.get(k)||'').trim();if(value)q.set(k,value)});if(next)q.set('offset',String(next));const text=q.toString();return '/tariffs'+(text?'?'+text:'')};
 const contractFilters='<form class="filters" id="contract-filters">'+
  '<label>承运商<input name="carrier" maxlength="80" value="'+esc(params.get('carrier')||'')+'"></label>'+
  '<label>合同业务号<input name="contract" maxlength="80" value="'+esc(params.get('contract')||'')+'"></label>'+
  '<label>状态'+select('status',[['','全部'],...Object.entries(contractStatus).map(([k,v])=>[k,v])],params.get('status')||'')+'</label>'+
  '<label>有效期包含日期<input type="date" name="effectiveOn" value="'+esc(params.get('effectiveOn')||'')+'"></label>'+
  '<button>筛选</button>'+link('/tariffs','重置')+'</form>';
 const contractPager='<div class="actions"><span>共 '+esc(total)+' 个版本'+(versions.length?'，本页 '+(offset+1)+'–'+(offset+versions.length)+' 个':'')+'</span>'+
  (offset>0?link(tariffHref(Math.max(0,offset-25)),'上一页','btn'):'')+
  (offset+versions.length<total?link(tariffHref(offset+25),'下一页','btn'):'')+'</div>';
 const canDraft=w.manage;
 root.innerHTML=box('中美小包合同 · 人民币','<p>起止日均含当天，按交运日期匹配版本；续重向上取整，旺季费按合同约定基数计算并四舍五入到分。发布后不可覆盖，撤回保留历史。</p>'+
 contractFilters+(versions.length?table('合同|路线 / 服务|生效日期|体积除数|首重 / 续重|偏远费|旺季费|修订|状态|操作',versions.map(v=>{
 const x=JSON.parse(v.terms),ops=[];
 if(w.manage&&['DRAFT','RETURNED','PUBLISHED','WITHDRAWN'].includes(v.status))ops.push('<button data-revise="'+esc(v.id)+'">更正（新修订）</button>');
 if(w.manage&&['DRAFT','RETURNED'].includes(v.status))ops.push('<button data-submit="'+esc(v.id)+'">送审</button>');
 if(w.reviewContract&&v.status==='IN_REVIEW'&&!v.reviewed_at)ops.push('<button data-approve="'+esc(v.id)+'">复核通过</button>');
 if(w.reviewContract&&v.status==='IN_REVIEW')ops.push('<button data-return="'+esc(v.id)+'">退回</button>');
 if(w.publish&&v.status==='IN_REVIEW'&&v.reviewed_at)ops.push('<button data-release="'+esc(v.id)+'">发布</button>');
 if(w.publish&&v.status==='PUBLISHED')ops.push('<button data-withdraw="'+esc(v.id)+'">撤回</button>');
 if(v.evidence_required)ops.push('<button data-evidence="'+esc(v.id)+'">'+(v.published_at?'查看字段依据':v.evidence_reviewed?'查看复核记录':'复核字段证据')+'</button>');
 if((w.manage||w.reviewContract)&&['DRAFT','RETURNED','IN_REVIEW','PUBLISHED','WITHDRAWN'].includes(v.status))ops.push('<button data-rates="'+esc(v.id)+'">费率附件</button>');
 if(v.previous_terms)ops.push('<button data-diff="'+esc(v.id)+'">查看差异</button>');
 const remote=(x.remoteAuthorized===undefined?x.remoteFeeCents>0:x.remoteAuthorized);
 return [esc(x.carrier)+' / '+esc(x.contract)+(v.source_filename?' · '+link('/api/tariffs/candidates/'+enc(v.candidate_id)+'/source','查看合同原件'):''),esc(x.route||'CN-US')+' / '+esc(x.service||'STANDARD_PARCEL'),
  esc(x.from)+' 至 '+esc(x.through)+(v.supersedes_id?'<br><small>替代第 '+Math.max(1,(v.revision_no||1)-1)+' 版</small>':''),
  x.divisor,x.firstGrams+' 克 / '+money(x.firstCents/100)+'<br>'+x.stepGrams+' 克 / '+money(x.stepCents/100),
  remote?money((x.remoteFeeCents||0)/100):'不授权',
  x.peakBps?(x.peakBps/100+'% · '+(x.peakBase==='WEIGHT_PLUS_AUTHORIZED_REMOTE'?'含偏远':'仅基础')+' · '+(x.peakBillingMode==='SEPARATE_LINE'?'单列':'并入')):'0%',
  '第 '+(v.revision_no||1)+' 版',contractStatusLabel(v.status)+(v.reviewed_at?'<br><small>已复核</small>':'')+(v.return_reason?'<br><small>退回：'+esc(v.return_reason)+'</small>':''),'<div style="display:flex;flex-wrap:wrap;gap:4px;min-width:270px">'+(ops.join('')||'—')+'</div>']
 }),'1200px'):'<p class="notice">没有符合条件的合同版本。</p>')+contractPager)+(canDraft?box(contractSource?'更正合同草稿（新修订）':'新增合同草稿',contractForm(contractDraft,contractSource)):'')+'<div id="rateAttachments"></div><div id="contractDiff"></div>';
 const contractFilterForm=$('#contract-filters');
 contractFilterForm.onsubmit=e=>{
  e.preventDefault();const q=new URLSearchParams();
  new FormData(contractFilterForm).forEach((value,key)=>{const text=String(value).trim();if(text)q.set(key,text)});
  const text=q.toString();location.href='/tariffs'+(text?'?'+text:'');
 };
 if($('#tariff')){
 const panel=document.createElement('section');
  panel.innerHTML='<h2>上传合同原件</h2><p>支持文本或扫描 PDF（最多 30 页）、DOCX（正文、表格、嵌图）以及 1 至 10 张按顺序的 PNG/JPEG 图片（单张 ≤10 MiB、整组 ≤50 MiB），PDF/DOCX 单文件不超过 20 MiB。上传后进入持久任务队列，由本地受限进程逐项解析；可关闭页面稍后回到本页查看。处理完成的原件用于填写费率并逐项复核。</p><form id="contractPdf"><input type="file" name="file" accept="application/pdf,.pdf,.docx,application/vnd.openxmlformats-officedocument.wordprocessingml.document,.png,.jpg,.jpeg,image/png,image/jpeg" multiple required><button>上传并处理</button></form><p id="sourceStatus" role="status"></p><p id="uploadProgress" role="status" hidden></p><div id="uploadTasks"></div>'+(w.model?'<h3>或粘贴合同条款</h3><textarea id="termsText" maxlength="6000" rows="5" placeholder="粘贴合同中的中美线路计费条款"></textarea><button id="suggest">提取并填写草稿</button>':'<p>模型未配置，请上传原件后手工填写草稿。</p>')+'<div id="quotes"></div>';
 $('#tariff').parentNode.before(panel);
  const uploadStatus={QUEUED:'排队中',RUNNING:'处理中',READY:'已完成',FAILED:'失败',CANCELLED:'已取消'};
  let polling=null;
  const renderBlocks=async(r,blocks)=>{
    const view=document.createElement('div');view.id='candidatePages';
    view.innerHTML='<h3>原件段落、表格与嵌图</h3><p>DOCX没有固定页码：证据按段落、单元格和嵌图记录。点击文字定位，对照原件填写右侧费率并逐项复核。</p>'+blocks.map(b=>{
      const anchors=JSON.parse(b.anchors||'[]');
      if(b.kind==='IMAGE')
        return '<section class="document-page"><h4>'+esc(b.label)+'</h4><div class="page-canvas"><img loading="lazy" alt="'+esc(b.label)+'" src="/api/tariffs/candidates/'+enc(r.id)+'/blocks/'+b.block_number+'/image"><svg viewBox="0 0 '+Number(b.width)+' '+Number(b.height)+'" aria-hidden="true">'+anchors.map(a=>'<rect id="anchor-'+esc(a.id)+'" x="'+Number(a.x)+'" y="'+Number(a.y)+'" width="'+Number(a.width)+'" height="'+Number(a.height)+'"/>').join('')+'</svg></div><details><summary>查看识别文字与定位</summary><div class="page-anchors">'+anchors.map(a=>'<button type="button" data-anchor="'+esc(a.id)+'">'+esc(a.text)+'</button>').join(' ')+'</div></details></section>';
      return '<section class="document-page"><h4>'+esc(b.label)+'</h4><div class="page-anchors">'+anchors.map(a=>'<button type="button" data-anchor="'+esc(a.id)+'">'+esc(a.text)+'</button>').join(' ')+'</div></section>';
    }).join('');
    const form=$('#tariff'),parent=form.parentNode;parent.classList.add('contract-review');parent.prepend(view);
    view.querySelectorAll('[data-anchor]').forEach(button=>button.onclick=()=>{
      view.querySelectorAll('rect.active').forEach(rect=>rect.classList.remove('active'));
      const target=view.querySelector('#anchor-'+CSS.escape(button.dataset.anchor));
      if(target){target.classList.add('active');target.scrollIntoView({block:'center',behavior:'instant'});}
    });
  };
  const fillCandidate=async r=>{
    const form=$('#tariff');
    if(r.id)form.dataset.candidate=r.id;
    const rows=[];
    for(const field of form.elements)if(field.name){
      const entry=(r.fields||{})[field.name];if(entry)field.value=entry.value;
      rows.push([esc(field.labels[0].textContent),esc(entry?.value||''),esc(entry?.quote||'请手工确认')]);
    }
    $('#quotes').innerHTML=r.fields&&Object.keys(r.fields).length?table('字段|候选值|原文',rows):'';
    form.querySelector('button').disabled=r.processingStatus==='FAILED';
    $('#sourceStatus').innerHTML=(r.sourceUrl?'已关联合同原件 · '+link(r.sourceUrl,'查看原件'):'已提取粘贴的条款')+(r.warning?' · '+esc(r.warning):'');
    $('#candidatePages')?.remove();
    if(r.pagesUrl){
      const pages=await api(r.pagesUrl);
      if(pages.length){
        const view=document.createElement('div');view.id='candidatePages';
        view.innerHTML='<h3>原件页图与本地识别文字</h3><p>点击文字定位，对照页图填写右侧费率，保存前逐项核对。</p>'+pages.map(p=>{
          const anchors=JSON.parse(p.anchors),number=p.page_number;
          return '<section class="document-page"><h4>第 '+number+' 页 · '+(p.method==='OCR'?'本地OCR，需人工核对':'PDF文本')+'</h4><div class="page-canvas"><img loading="lazy" alt="合同第 '+number+' 页" src="/api/tariffs/candidates/'+enc(r.id)+'/pages/'+number+'/image"><svg viewBox="0 0 '+Number(p.width)+' '+Number(p.height)+'" aria-hidden="true">'+anchors.map(a=>'<rect id="anchor-'+esc(a.id)+'" x="'+Number(a.x)+'" y="'+Number(a.y)+'" width="'+Number(a.width)+'" height="'+Number(a.height)+'"/>').join('')+'</svg></div><details><summary>查看文字与定位</summary><div class="page-anchors">'+anchors.map(a=>'<button type="button" data-anchor="'+esc(a.id)+'">'+esc(a.text)+'</button>').join(' ')+'</div></details></section>';
        }).join('');
        const parent=form.parentNode;parent.classList.add('contract-review');parent.prepend(view);
        view.querySelectorAll('[data-anchor]').forEach(button=>button.onclick=()=>{
          view.querySelectorAll('rect.active').forEach(rect=>rect.classList.remove('active'));
          const target=view.querySelector('#anchor-'+CSS.escape(button.dataset.anchor));
          target.classList.add('active');target.scrollIntoView({block:'center',behavior:'instant'});
        });
      }
    }else if(r.blocksUrl){
      const blocks=await api(r.blocksUrl);
      if(blocks.length)await renderBlocks(r,blocks);
    }
  };
  const showFailure=r=>{
    const form=$('#tariff');if(!form)return;
    form.dataset.candidate='';form.querySelector('button').disabled=true;
    $('#sourceStatus').innerHTML='原件已保留 · '+(r.sourceUrl?link(r.sourceUrl,'查看原件'):'')+' · 解析失败的原件不能创建费率草稿'+(r.warning?'（'+esc(r.warning)+'）':'');
  };
  const drawProgress=r=>{
    const el=$('#uploadProgress');if(!el)return;el.hidden=false;
    el.innerHTML='任务 '+esc(String(r.taskId||'').slice(0,8))+' · '+esc(uploadStatus[r.status]||r.status)+(r.progressDone?' · 已处理 '+r.progressDone+' 项':'')+' · '+esc(r.warning||'')+
      (r.status==='QUEUED'||r.status==='RUNNING'?' <button type="button" id="cancelUpload">取消处理</button>':'');
    const cancel=$('#cancelUpload');
    if(cancel)cancel.onclick=async()=>{cancel.disabled=true;try{drawProgress(await api('/api/tariffs/uploads/'+enc(r.taskId)+'/cancel',{method:'POST',headers:{'X-CSRF-TOKEN':csrf}}));await renderTasks();}catch(e){warn(e)}};
  };
  const renderTasks=async()=>{
    const target=$('#uploadTasks');if(!target)return;
    let list=[];
    try{list=await api('/api/tariffs/uploads')}catch(e){return}
    target.innerHTML=list.length?table('原件|类型|状态|进度|上传时间|操作',list.map(t=>[
      esc(t.filename),t.kind==='CONTRACT_DOCX'?'DOCX':t.kind==='CONTRACT_IMAGE'?'图片':'PDF',status(t.status),
      t.status==='RUNNING'?esc(String(t.progress_done))+(t.progress_total?' / '+esc(String(t.progress_total)):'')+' 项':t.status==='READY'?esc(String(t.progress_total))+' 项':'—',
      when(t.created_at),
      t.status==='READY'?'<button type="button" data-task-load="'+esc(t.id)+'">载入候选</button>':(t.status==='QUEUED'||t.status==='RUNNING')?'<button type="button" data-task-watch="'+esc(t.id)+'">查看进度</button>':'—'
    ])):'<p>尚未上传原件。</p>';
    for(const btn of target.querySelectorAll('[data-task-watch]'))btn.onclick=()=>watch(btn.dataset.taskWatch);
    for(const btn of target.querySelectorAll('[data-task-load]'))btn.onclick=async()=>{try{const r=await api('/api/tariffs/uploads/'+enc(btn.dataset.taskLoad));drawProgress(r);await fillCandidate(r)}catch(e){warn(e)}};
  };
  const watch=async id=>{
    const tick=async()=>{
      try{
        const r=await api('/api/tariffs/uploads/'+enc(id));drawProgress(r);
        if(r.status==='READY'){if(polling){clearInterval(polling);polling=null}await fillCandidate(r);await renderTasks()}
        else if(r.status==='FAILED'){if(polling){clearInterval(polling);polling=null}showFailure(r);await renderTasks()}
        else if(r.status==='CANCELLED'){if(polling){clearInterval(polling);polling=null}await renderTasks()}
      }catch(e){if(polling){clearInterval(polling);polling=null}warn(e)}
    };
    if(polling)clearInterval(polling);
    polling=setInterval(tick,2000);
    await tick();
  };
  $('#contractPdf').onsubmit=async e=>{
    e.preventDefault();const button=e.target.querySelector('button');button.disabled=true;
    try{
      const data=new FormData(e.target);data.set('_csrf',csrf);
      const r=await api('/api/tariffs/uploads',{method:'POST',body:data});
      drawProgress(r);await renderTasks();
      if(r.status==='READY')await fillCandidate(r);
      else if(r.status==='FAILED')showFailure(r);
      else if(r.status!=='CANCELLED')await watch(r.taskId);
    }catch(err){warn(err)}finally{button.disabled=false}
  };
  await renderTasks();
 if(w.model)$('#suggest').onclick=async()=>{
 $('#suggest').disabled=true;
 try{
 const r=await api('/api/tariffs/extract',{method:'POST',body:new URLSearchParams({_csrf:csrf,text:$('#termsText').value})});
  await fillCandidate(r);
 }catch(e){warn(e)}finally{$('#suggest').disabled=false}
 };
 }
 const send=async(path,data)=>{
 try{await api('/api/tariffs'+path,{method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/json'},body:JSON.stringify(data)});contractDraft=null;contractSource=null;await tariffs(w);$('#message').hidden=true}catch(e){warn(e)}
 };
 if($('#tariff'))$('#tariff').onsubmit=e=>{
 e.preventDefault();const form=e.target,raw=Object.fromEntries(new FormData(form)),data={};
 for(const [field,value] of Object.entries(raw)){
  if(field==='_csrf')continue;
  const key=field.replace(/[A-Z]/g,letter=>'_'+letter.toLowerCase());
  if(contractNumbers.has(field))data[key]=Number(value);
  else if(field==='remoteAuthorized')data[key]=value==='true';
  else data[key]=value;
 }
 if(form.dataset.candidate)data.candidate_id=form.dataset.candidate;
 return send(form.dataset.source?'/'+form.dataset.source+'/revisions':'',data);
 };
 for(const btn of root.querySelectorAll('[data-submit]'))btn.onclick=()=>send('/'+btn.dataset.submit+'/submit',{});
 for(const btn of root.querySelectorAll('[data-approve]'))btn.onclick=()=>send('/'+btn.dataset.approve+'/approve',{});
 for(const btn of root.querySelectorAll('[data-release]'))btn.onclick=()=>send('/'+btn.dataset.release+'/publish',{});
 for(const btn of root.querySelectorAll('[data-withdraw]'))btn.onclick=()=>send('/'+btn.dataset.withdraw+'/withdraw',{});
 for(const btn of root.querySelectorAll('[data-return]'))btn.onclick=()=>{const reason=prompt('请填写退回理由（4至500字），经办修改后重新送审');if(reason)send('/'+btn.dataset.return+'/return',{reason})};
 for(const btn of root.querySelectorAll('[data-revise]'))btn.onclick=()=>{const v=versions.find(x=>x.id===btn.dataset.revise);contractDraft=JSON.parse(v.terms);contractSource=v.id;tariffs(w).then(()=>$('#tariff')?.scrollIntoView({block:'start'}))};
 for(const btn of root.querySelectorAll('[data-diff]'))btn.onclick=()=>showContractDiff(versions.find(x=>x.id===btn.dataset.diff));
 for(const btn of root.querySelectorAll('[data-evidence]'))btn.onclick=()=>contractEvidence(btn.dataset.evidence,w).catch(warn);
 for(const btn of root.querySelectorAll('[data-rates]'))btn.onclick=()=>rateAttachments(btn.dataset.rates,w,versions).catch(warn);
}
async function contractEvidence(id,w){
 const data=await api('/api/tariffs/'+enc(id)+'/evidence'),terms=JSON.parse(data.terms);
 const docx=data.sourceKind==='DOCX',units=docx?(data.blocks||[]):(data.pages||[]),unitKey=docx?'block_number':'page_number';
 const unitLabel=u=>docx?u.label:('第 '+u.page_number+' 页');
 $('#contractEvidence')?.remove();
 const panel=document.createElement('section');panel.id='contractEvidence';
 const labels=contractLabels;
 const prior=data.reviews.length?JSON.parse(data.reviews.at(-1).items):[];
 const selections=new Map(data.fields.map(field=>{
  const stored=prior.find(x=>x.field===field);
  return [field,stored?{...stored,anchors:(stored.anchors||[]).map(a=>typeof a==='string'?a:a.id),unit:docx?stored.block:stored.page}
   :{field,mode:'SOURCE',anchors:[],reason:'',unit:docx?(units[0]?.block_number||1):(units[0]?.page_number||1)}];
 }));
 const unitHtml=u=>{
  const anchors=JSON.parse(u.anchors||'[]'),number=docx?u.block_number:u.page_number;
  if(!docx||u.kind==='IMAGE')
   return '<section class="document-page"><h3>'+esc(unitLabel(u))+'</h3><div class="page-canvas"><img alt="字段复核原件 '+esc(unitLabel(u))+'" src="/api/tariffs/candidates/'+enc(data.candidate_id)+(docx?'/blocks/'+number:'/pages/'+number)+'/image"><svg viewBox="0 0 '+Number(u.width)+' '+Number(u.height)+'" aria-hidden="true">'+anchors.map(a=>'<rect data-box="'+esc(a.id)+'" data-unit="'+number+'" x="'+Number(a.x)+'" y="'+Number(a.y)+'" width="'+Number(a.width)+'" height="'+Number(a.height)+'"/>').join('')+'</svg></div><div class="page-anchors">'+anchors.map(a=>'<button type="button" data-unit-button="'+number+'" data-reference="'+esc(a.id)+'">'+esc(a.text)+'</button>').join(' ')+'</div></section>';
  return '<section class="document-page"><h3>'+esc(unitLabel(u))+'</h3><div class="page-anchors">'+anchors.map(a=>'<button type="button" data-unit-button="'+number+'" data-reference="'+esc(a.id)+'">'+esc(a.text)+'</button>').join(' ')+'</div></section>';
 };
 const readonly=!['DRAFT','RETURNED','IN_REVIEW'].includes(data.status)||!!data.reviewed_at,canReview=w.reviewContract&&!readonly;
 panel.innerHTML='<h2>逐项核对字段证据</h2><p>先选择右侧字段，再点击左侧文字添加引用。原文支持须有明确单位且数值一致；原文缺失、OCR错误或人工更正请改选人工补录，填写依据。所有字段仍需人工对照原件确认。</p>'+
 '<div class="evidence-layout"><div class="evidence-pages">'+units.map(unitHtml).join('')+'</div>'+
 '<form id="evidenceForm"><p id="activeEvidence" role="status"></p>'+data.fields.map(field=>'<fieldset data-evidence-field="'+field+'"><legend>'+esc(labels[field])+'：'+esc(contractValueText(field,terms[field]))+'</legend><button type="button" data-choose="'+field+'">为此字段选择文字</button><label>依据类型<select data-mode><option value="SOURCE">原文支持</option><option value="MANUAL">人工补录或更正</option></select></label><label>'+(docx?'原文档位置':'原件页码')+'<select data-unit-select>'+units.map(u=>'<option value="'+(docx?u.block_number:u.page_number)+'">'+esc(unitLabel(u))+'</option>').join('')+'</select></label><p data-excerpt></p><button type="button" data-clear>清除所选引用</button><label>人工补录依据<textarea data-reason rows="2" maxlength="500" placeholder="原文缺失、OCR更正或补录的具体依据（8至500字）"></textarea></label></fieldset>').join('')+
 '<label><input type="checkbox" name="confirmed" required>我已对照原件逐项核对，人工补录依据真实完整</label><button type="submit">保存字段复核</button></form></div><div id="evidenceHistory"></div>';
 root.append(panel);const form=panel.querySelector('form');let active=data.fields[0];
 const draw=()=>{
  panel.querySelector('#activeEvidence').textContent='当前定位字段：'+labels[active];
  for(const field of data.fields){
   const box=form.querySelector('[data-evidence-field="'+field+'"]'),entry=selections.get(field);
   box.classList.toggle('selected-field',field===active);
   box.querySelector('[data-mode]').value=entry.mode;box.querySelector('[data-unit-select]').value=entry.unit;
   box.querySelector('[data-reason]').value=entry.reason;
   const unit=units.find(x=>Number(x[unitKey])===Number(entry.unit)),anchors=unit?JSON.parse(unit.anchors||'[]'):[];
   box.querySelector('[data-excerpt]').textContent=entry.anchors.map(a=>anchors.find(x=>x.id===a)?.text||'').join(' ')||'尚未选择文字';
  }
  const selected=selections.get(active);panel.querySelectorAll('[data-box]').forEach(r=>r.classList.toggle('active',Number(r.dataset.unit)===Number(selected.unit)&&selected.anchors.includes(r.dataset.box)));
 };
 for(const field of data.fields){
  const box=form.querySelector('[data-evidence-field="'+field+'"]'),entry=selections.get(field);
  box.querySelector('[data-choose]').onclick=()=>{active=field;draw()};
  box.querySelector('[data-mode]').onchange=e=>{entry.mode=e.target.value;draw()};
  box.querySelector('[data-unit-select]').onchange=e=>{entry.unit=Number(e.target.value);entry.anchors=[];draw()};
  box.querySelector('[data-reason]').oninput=e=>{entry.reason=e.target.value};
  box.querySelector('[data-clear]').onclick=()=>{entry.anchors=[];draw()};
 }
 panel.querySelectorAll('[data-reference]').forEach(btn=>btn.onclick=()=>{
  const entry=selections.get(active),unit=Number(btn.dataset.unitButton);if(Number(entry.unit)!==unit){entry.unit=unit;entry.anchors=[];}
  if(!entry.anchors.includes(btn.dataset.reference))entry.anchors.push(btn.dataset.reference);draw();
  panel.querySelector('[data-box="'+CSS.escape(btn.dataset.reference)+'"]')?.scrollIntoView({block:'center',behavior:'instant'});
 });
 form.onsubmit=async e=>{
  e.preventDefault();const button=form.querySelector('[type=submit]');button.disabled=true;
  try{
   const items=[...selections.values()].map(x=>({field:x.field,mode:x.mode,page:docx?0:x.unit,block:docx?x.unit:null,anchors:x.anchors,reason:x.reason}));
   await api('/api/tariffs/'+enc(id)+'/evidence',{method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/json'},body:JSON.stringify({terms_hash:data.termsHash,items,confirmed:form.elements.confirmed.checked})});
   await tariffs(w);$('#message').hidden=true;
  }catch(error){warn(error)}finally{button.disabled=false}
 };
 panel.querySelector('#evidenceHistory').innerHTML='<h3>已保存复核记录</h3>'+(data.reviews.length?data.reviews.map(r=>'<details><summary>'+esc(r.reviewer)+' · '+esc(r.created_at)+'</summary>'+table('字段|确认值|依据类型|位置|原文|补录依据',JSON.parse(r.items).map(x=>[esc(labels[x.field]),esc(x.value),x.mode==='SOURCE'?'原文支持':'人工补录',x.block??x.page,esc(x.quote),esc(x.reason)]))+'</details>').join(''):'<p>尚无复核记录。</p>');
 draw();if(!canReview)form.querySelectorAll('input,select,textarea,button').forEach(e=>e.disabled=true);
 panel.scrollIntoView({block:'start'});
}
const rateFieldLabels={divisor:'体积除数',firstGrams:'首重克数',firstCents:'首重价格（分）',stepGrams:'续重克数',stepCents:'续重价格（分）',remoteFeeCents:'偏远费（分）',peakBps:'旺季费率（基点）'};
function rateValueText(field,value){
 const n=Number(value);
 if(value==null||value===''||!Number.isFinite(n))return '—';
 if(['firstCents','stepCents','remoteFeeCents'].includes(field))return money(n/100)+' 元';
 if(['firstGrams','stepGrams'].includes(field))return n+' 克';
 if(field==='peakBps')return (n/100)+'%';
 return String(n);
}
async function rateAttachments(version,w,versions){
 const v=versions.find(x=>x.id===version);if(!v)return;
 const terms=JSON.parse(v.terms);
 const editable=w.manage&&['DRAFT','RETURNED','IN_REVIEW'].includes(v.status);
 $('#rateAttachments')?.remove();
 const panel=document.createElement('section');panel.id='rateAttachments';
 panel.innerHTML='<h2>费率附件 · 第 '+(v.revision_no||1)+' 版</h2>'+
  '<p>把承运商费率 Excel 附在本合同版本上：逐表预览，点选单元格映射7项费率。附件费率与合同参数不一致或缺少确认时，复核和发布都会被阻止。仅接受 .xlsx（≤20 MiB）；含宏、外链、嵌入对象或公式单元格的工作簿会被拒绝。</p>'+
  (editable?'<form id="rateUpload" class="actions"><input type="file" name="file" accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" required><button>上传并解析</button></form>':'')+
  '<p id="rateStatus" role="status"></p><div id="rateList"></div><div id="rateGrid"></div><div id="rateMapBar"></div><div id="rateMappings"></div>';
 root.append(panel);
 const statusEl=panel.querySelector('#rateStatus'),listEl=panel.querySelector('#rateList'),gridEl=panel.querySelector('#rateGrid'),mapEl=panel.querySelector('#rateMappings'),barEl=panel.querySelector('#rateMapBar');
 let attachment=null,sheet=1,offset=0,selected=null;
 const setStatus=text=>{statusEl.textContent=text};
 // The mapping toolbar stays outside the re-rendered grid so a chosen field is
 // never lost while the shelf rows are being refreshed.
 if(editable)barEl.innerHTML='<div class="filters"><label>映射为'+select('rateField',Object.entries(rateFieldLabels))+'</label><button type="button" id="rateMap">确认所选单元格</button></div>';
 const mapButton=barEl.querySelector('#rateMap');
 if(mapButton)mapButton.onclick=async()=>{
  if(!selected){setStatus('请先点击一个单元格');return}
  const field=barEl.querySelector('[name=rateField]').value;
  mapButton.disabled=true;
  try{
   const r=await api('/api/tariffs/attachments/'+enc(attachment.id)+'/mapping',{method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/json'},
    body:JSON.stringify({field,sheet,row:selected.row,col:selected.col})});
   setStatus('已确认 '+rateFieldLabels[field]+' = '+rateValueText(field,r.value)+'（原单元格：'+r.raw+'）'+(r.conflict?'；与合同参数不一致，请核对':''));
   await load();
  }catch(e){warn(e)}finally{mapButton.disabled=false}
 };
 const drawMappings=()=>{
  if(!attachment){mapEl.innerHTML='';return}
  const maps=attachment.mappings||[];
  const remoteAuthorized=terms.remoteAuthorized===undefined?Number(terms.remoteFeeCents)>0:terms.remoteAuthorized===true;
  const required=Object.keys(rateFieldLabels).filter(f=>f!=='remoteFeeCents'||remoteAuthorized);
  const missing=required.filter(f=>!maps.some(m=>m.field===f));
  const consistent=m=>Number(m.value_text)===Number(terms[m.field]??0);
  mapEl.innerHTML='<h3>已确认费率 · '+esc(attachment.filename)+'</h3>'+
   (maps.length?table('字段|附件值|原单元格|合同参数|状态|操作',maps.map(m=>[
    esc(rateFieldLabels[m.field]||m.field),esc(rateValueText(m.field,m.value_text)),
    '第 '+esc(m.sheet_index)+' 表 第 '+esc(m.row_no)+' 行第 '+esc(m.col_no)+' 列',
    esc(rateValueText(m.field,terms[m.field]??0)),consistent(m)?'一致':'<span class="status warn">冲突</span>',
    editable?'<button type="button" data-rate-clear="'+esc(m.field)+'">清除</button>':'—'])):'<p>尚未确认任何费率单元格。</p>')+
   (missing.length?'<p class="notice">尚未确认：'+missing.map(f=>esc(rateFieldLabels[f])).join('、')+'；全部确认且与合同一致后才能复核和发布。</p>':'')+
   (attachment.usable?'':'<p class="notice">'+esc(attachment.warning||'附件未解析成功')+'</p>');
  for(const btn of mapEl.querySelectorAll('[data-rate-clear]'))btn.onclick=async()=>{
   btn.disabled=true;
   try{
    const res=await fetch('/api/tariffs/attachments/'+enc(attachment.id)+'/mapping/'+enc(btn.dataset.rateClear),{method:'DELETE',headers:{'X-CSRF-TOKEN':csrf}});
    if(!res.ok)throw Error((await res.json().catch(()=>({}))).detail||'无法清除该映射');
    await load();
   }catch(e){warn(e)}finally{btn.disabled=false}
  };
 };
 const loadRows=async()=>{
  if(!attachment){gridEl.innerHTML='';return}
  const data=await api('/api/tariffs/attachments/'+enc(attachment.id)+'/rows?sheet='+sheet+'&offset='+offset+'&limit=50');
  const rows=data.rows||[];
  const width=Math.max(4,...rows.map(r=>{const cells=JSON.parse(r.cells||'[]');return cells.length?Math.max(...cells.map(c=>Number(c[0]))):0}));
  gridEl.innerHTML='<h3>工作表预览</h3><p>'+((data.sheets||[]).map(s=>'<button type="button" data-rate-sheet="'+esc(s.index)+'" class="'+(Number(s.index)===Number(sheet)?'':'quiet')+'">'+esc(s.name)+'（'+esc(s.rows)+' 行）</button>').join(' '))+'</p>'+
   '<p>第 '+esc(sheet)+' 表共 '+esc(data.total)+' 行'+(editable?'；点击单元格，再选择费率字段确认。':'')+'</p>'+
   table('行|'+Array.from({length:width},(_,i)=>'列'+(i+1)).join('|'),rows.map(r=>{
    const cells=JSON.parse(r.cells||'[]'),byColumn=new Map(cells.map(c=>[Number(c[0]),String(c[1])]));
    return [String(r.row_no),...Array.from({length:width},(_,i)=>{
     const column=i+1,text=byColumn.get(column);
     return text==null?'':editable?'<button type="button" class="rate-cell" data-rate-row="'+esc(r.row_no)+'" data-rate-col="'+column+'">'+esc(text)+'</button>':esc(text);
    })];
   }))+
   '<div class="actions pager">'+(offset>0?'<button type="button" id="ratePrev">上一页</button>':'')+(offset+50<Number(data.total)?'<button type="button" id="rateNext">下一页</button>':'')+'</div>';
  for(const btn of gridEl.querySelectorAll('[data-rate-sheet]'))btn.onclick=()=>{sheet=Number(btn.dataset.rateSheet);offset=0;selected=null;loadRows()};
  if($('#ratePrev'))$('#ratePrev').onclick=()=>{offset=Math.max(0,offset-50);selected=null;loadRows()};
  if($('#rateNext'))$('#rateNext').onclick=()=>{offset+=50;selected=null;loadRows()};
  for(const cell of gridEl.querySelectorAll('[data-rate-row]'))cell.onclick=()=>{
   gridEl.querySelectorAll('.rate-cell.active').forEach(x=>x.classList.remove('active'));
   cell.classList.add('active');
   selected={row:Number(cell.dataset.rateRow),col:Number(cell.dataset.rateCol)};
   setStatus('已选择 第 '+selected.row+' 行第 '+selected.col+' 列：'+cell.textContent+'；请选择费率字段后确认。');
  };
 };
 const load=async()=>{
  const list=await api('/api/tariffs/'+enc(version)+'/attachments');
  const keep=attachment?list.find(a=>a.id===attachment.id):null;
  attachment=keep||list[0]||null;
  listEl.innerHTML=list.length?table('文件|大小|工作表|有效行|状态|操作',list.map(a=>[
   esc(a.filename),Math.max(1,Math.round(Number(a.byte_size||0)/1024))+' KiB',
   (a.sheets||[]).map(s=>esc(s.name)+'（'+esc(s.rows)+' 行）').join('、')||'—',
   esc(a.row_count),a.usable?'已解析':esc(a.warning||a.diagnostic||'未完成'),
   '<button type="button" data-rate-open="'+esc(a.id)+'">查看行列</button>'])):'<p>尚未上传费率附件。</p>';
  for(const btn of listEl.querySelectorAll('[data-rate-open]'))btn.onclick=()=>{
   attachment=list.find(a=>a.id===btn.dataset.rateOpen)||null;sheet=1;offset=0;selected=null;drawMappings();loadRows().catch(warn);
  };
  drawMappings();
  await loadRows();
 };
 const form=panel.querySelector('#rateUpload');
 if(form)form.onsubmit=async e=>{
  e.preventDefault();const button=form.querySelector('button');button.disabled=true;setStatus('正在解析费率附件…');
  try{
   const data=new FormData(form);data.set('_csrf',csrf);
   const r=await api('/api/tariffs/'+enc(version)+'/attachments',{method:'POST',body:data});
   setStatus(r.usable?'已解析 '+r.row_count+' 行，请选择单元格映射费率。':'附件未通过检查：'+esc(r.warning||''));
   attachment=r;await load();
  }catch(err){warn(err);setStatus('')}finally{button.disabled=false}
 };
 panel.scrollIntoView({block:'start'});
 await load();
}
async function recovery(w){
 const data=await api('/api/recovery');
 const labels='币种|申诉|待回执|已认可|已驳回|净到账|待核销';
 const summary=table(labels,data.totals.map(r=>[esc(r.currency),...[r.requested,r.pending,r.accepted,r.rejected,r.paid,r.remaining].map(money)]));
 const form=(r,operation,title,entry)=>'<form class="filters" data-case="'+esc(r.id)+'" data-op="'+operation+'">'+hidden('currency',r.currency)+
 (entry?hidden('reverse',entry.id)+hidden('amount',entry.amount):'<label>'+title+'金额（'+esc(r.currency)+'）<input name="amount" type="number" step="0.01" min="'+(operation==='payment'?'0.01':'0')+'" max="'+(operation==='payment'?r.remaining:r.requested)+'" required></label>')+
 input('reference',entry?'冲正流水号':operation==='payment'?'到账流水号':'回执编号')+input('note',entry?'冲正原因':'凭证说明')+'<button>'+title+'</button></form>';
 root.innerHTML=box('按币种汇总',summary+'<p>依据外部凭证人工登记。最终回执未认可部分计作驳回，每笔到账流水只能关联一个案件。合成数据仅用于演练。</p>')+
 box('已登记案件',data.cases.map(r=>{
 const entries=data.entries.filter(e=>e.case_id===r.id);
 const state=r.accepted==null?'待回执':r.accepted===0?'已驳回':r.remaining>0?'待核销':'已结清';
 return '<details class="settlement"><summary>'+esc(r.tracking_id)+' · '+state+' · 申诉 '+money(r.requested)+' '+esc(r.currency)+' · 待核销 '+(r.remaining==null?'待确认':money(r.remaining))+'</summary>'+
 link('/shipments/'+r.run_id+'/'+enc(r.tracking_id),'查看申诉依据')+
 (r.accepted==null?(w.approve?form(r,'decision','登记最终认可'):'等待财务确认'):'<p>回执 '+esc(r.reference)+' · '+esc(r.reason)+' · 认可 '+money(r.accepted)+' · 驳回 '+money(r.rejected)+' · 净到账 '+money(r.paid)+'</p>')+
 (r.remaining>0&&w.cashier?form(r,'payment','登记到账')+
 '<details><summary>导入本案退款明细</summary><p>UTF-8 CSV 表头为 币种,流水号,金额元,凭证说明。最多 200 条，整批校验通过后入账。重复流水不会增加余额。</p>'+link('/api/recovery/template','下载退款模板')+'<form data-case="'+esc(r.id)+'" data-op="payments/import">'+input('file','退款明细 CSV','file')+'<button>校验并导入</button></form></details>':'')+
 (entries.length?table('流水|金额|登记人|凭证|操作',entries.map(e=>[esc(e.reference),money(e.amount),esc(e.actor),esc(e.note),e.reversed?'已冲正':e.amount<0?'冲正记录':w.cashier?'<details><summary>冲正</summary>'+form(r,'payment','确认冲正',e)+'</details>':'—'])):'')+'</details>'
 }).join('')||'<p>还没有登记提交的案件，请先完成争议复核。</p>');
 root.querySelectorAll('form[data-case]').forEach(f=>f.onsubmit=async e=>{
 e.preventDefault();const button=f.querySelector('button');button.disabled=true;
 try{
 const response=await api('/api/recovery/'+f.dataset.case+'/'+f.dataset.op,{method:'POST',headers:{'X-CSRF-TOKEN':csrf},body:new FormData(f)});
 const details=f.closest('.settlement'),index=[...root.querySelectorAll('.settlement')].indexOf(details);
 await recovery(w);const updated=root.querySelectorAll('.settlement')[index];if(updated)updated.open=true;
 $('#message').hidden=false;$('#message').textContent=response.accepted!=null?'导入成功，新增 '+response.accepted+' 条，重复 '+response.duplicates+' 条':response.duplicate?'已登记过此凭证，余额未重复计算':'已登记，请核对余额'
 }catch(err){warn(err)}finally{button.disabled=false}
 });
}
