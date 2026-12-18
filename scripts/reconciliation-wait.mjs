// Real ordinary-account reads; submission never substitutes for published results.
export async function waitForPublishedInput(page,input,timeout=300000,submittedRuns){
 const id=input||new URL(page.url()).searchParams.get('input');
 if(!id)throw Error('缺少复算输入编号');
 const runs=[...new Set(submittedRuns||(new URL(page.url()).searchParams.get('runs')||'').split(',').filter(Boolean))];
 if(runs.some(run=>!/^[0-9a-f-]{36}$/i.test(run)))throw Error('复算任务编号无效');
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline){
  // page.evaluate awaits async functions; page.waitForFunction does not, so poll explicitly here.
  const result=await page.evaluate(async ({value,runs})=>{
   const response=await fetch('/api/relations/'+encodeURIComponent(value)+'?offset=0&limit=1');
   if(!response.ok)return {error:'复算状态读取失败 HTTP '+response.status};
   const data=await response.json();
   if(['FAILED','CANCELLED','INTERRUPTED'].includes(data.run?.status))return {error:data.run.error||('复算未完成：'+data.run.status)};
   for(const run of runs){
    const status=await fetch('/api/relations/runs/'+encodeURIComponent(run));
    if(!status.ok)return {error:'受影响复算状态读取失败 HTTP '+status.status};
    const state=await status.json();
    if(['FAILED','CANCELLED','INTERRUPTED'].includes(state.status))return {error:state.error||('受影响复算未完成：'+state.status)};
    if(state.status!=='COMPLETED')return {ok:false};
   }
   return {ok:Boolean(data.published&&data.run?.status==='COMPLETED')};
  },{value:id,runs});
  if(result.error)throw Error(result.error);
  if(result.ok){
   await page.waitForFunction(()=>document.querySelector('#relation-detail')?.textContent.includes('批次 已完成'),null,{timeout:Math.max(1000,deadline-Date.now())});
   return;
  }
  await new Promise(resolve=>setTimeout(resolve,250));
 }
 throw Error('等待发布结果超时 input='+id);
}
