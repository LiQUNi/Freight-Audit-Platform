package com.example.freightaudit.web;

import com.example.freightaudit.dispute.RecoveryApplicationService;
import com.example.freightaudit.dispute.RecoveryApplicationService.Payment;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.commons.csv.CSVFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/recovery")
public class RecoveryController {
    private final RecoveryApplicationService service;
    public RecoveryController(RecoveryApplicationService service){this.service=service;}

    @GetMapping("/template")
    public ResponseEntity<String> template(){
        service.requireAccess();
        return ResponseEntity.ok().header("Content-Type","text/csv;charset=UTF-8")
            .header("Content-Disposition","attachment; filename=refund-template.csv")
            .body("\ufeff币种,流水号,金额元,凭证说明\nCNY,REPLACE-WITH-ACTUAL-ID,3.00,请替换为实际到账凭证\n");
    }
    @GetMapping
    public Map<String,Object> balances(){return service.balances();}

    @PostMapping("/{id}/payments/import") @PreAuthorize("hasAnyRole('OWNER','CASHIER','ADMIN')")
    public Map<String,Integer> importPayments(@PathVariable UUID id,@RequestParam MultipartFile file){
        service.requireAccess();
        if(file.isEmpty()||file.getSize()>128*1024)throw new IllegalArgumentException("退款表须为 128 KB 以内非空 UTF-8 CSV");
        var rows=new ArrayList<Payment>();
        try(var reader=new InputStreamReader(file.getInputStream(),StandardCharsets.UTF_8.newDecoder());
            var parser=CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setTrim(true).get().parse(reader)){
            var headers=parser.getHeaderNames();
            if(headers.size()!=4||!headers.getFirst().replace("\ufeff","").equals("币种")||
                !headers.subList(1,4).equals(List.of("流水号","金额元","凭证说明")))
                throw new IllegalArgumentException("表头必须为 币种,流水号,金额元,凭证说明");
            for(var record:parser){
                if(!record.isConsistent()||record.getRecordNumber()>200)throw new IllegalArgumentException("最多 200 条且每行必须包含四列");
                try{rows.add(new Payment(record.get(0),record.get(1),new BigDecimal(record.get(2)),record.get(3)));}
                catch(NumberFormatException e){throw new IllegalArgumentException("第 "+(record.getRecordNumber()+1)+" 行金额无效，整批未入账",e);}
            }
        }catch(IOException|UncheckedIOException e){throw new IllegalArgumentException("无法读取退款表，请检查 UTF-8 编码与文件格式",e);}
        return service.importPayments(id,rows);
    }
    @PostMapping("/{id}/return") @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public Map<String,Boolean> returnDraft(@PathVariable UUID id,@RequestParam long version,@RequestParam String reason){return service.returnDraft(id,version,reason);}

    @PostMapping("/{id}/decision") @PreAuthorize("hasAnyRole('OWNER','REVIEWER','ADMIN')")
    public Map<String,Boolean> decision(@PathVariable UUID id,@RequestParam String currency,@RequestParam String reference,
            @RequestParam BigDecimal amount,@RequestParam String note){return service.decision(id,new Payment(currency,reference,amount,note));}

    @PostMapping("/{id}/payment") @PreAuthorize("hasAnyRole('OWNER','CASHIER','ADMIN')")
    public Map<String,Boolean> payment(@PathVariable UUID id,@RequestParam String currency,@RequestParam String reference,
            @RequestParam BigDecimal amount,@RequestParam String note,@RequestParam(required=false) UUID reverse){
        return service.payment(id,new Payment(currency,reference,amount,note),reverse);
    }
}
