const back=sessionStorage.getItem('back:'+location.pathname);
if(back && /^\/(results|claims)\?/.test(back))document.getElementById('back').href=back;
const returnForm=document.querySelector('#returnDraft');
if(returnForm)returnForm.onsubmit=async e=>{
 e.preventDefault();
 const r=await fetch(returnForm.action,{method:'POST',body:new FormData(returnForm)});
 if(r.ok)location.reload();else alert('退回失败，请刷新核对版本及权限')
};
