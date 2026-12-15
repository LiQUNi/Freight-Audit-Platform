const target=document.querySelector('#fields');
try{
 const invoice=JSON.parse(document.querySelector('details pre').textContent).extracted_data;
 const form=target.closest('form');
 function field(parent,key,title,numeric=false){
   const label=document.createElement('label'), input=document.createElement('input');
   label.textContent=title;input.value=parent[key]??'';input.required=true;
   if(numeric){input.type='number';input.step='any';input.min='0'}
   input.oninput=()=>{parent[key]=numeric&&input.value!==''?Number(input.value):input.value;form.elements.corrected.value=JSON.stringify(invoice)};
   label.append(input);target.append(label);
 }
 field(invoice,'invoice_number','发票号');field(invoice,'carrier_name','承运商');field(invoice,'invoice_date','日期');
 for(const item of invoice.items){
  for(const [key,title] of Object.entries({tracking_id:'运单号',billed_weight:'重量（磅）',base_charge:'基础费',fuel_surcharge:'燃油费',tax:'税费',grand_total:'票面金额'}))
   field(item,key,title,key!=='tracking_id');
 }
}catch{target.closest('form').hidden=true}
