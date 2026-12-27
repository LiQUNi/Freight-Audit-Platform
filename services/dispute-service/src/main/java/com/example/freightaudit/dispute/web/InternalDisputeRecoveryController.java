package com.example.freightaudit.dispute.web;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.domain.RecoveryRepository;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.EnvelopeVerifier;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** LEGACY 兼容核销内部接口：余额、退回标记、回执、到账/冲正与批量导入。 */
@RestController
public class InternalDisputeRecoveryController {
    private final InternalDisputeGuard guard;
    private final RecoveryRepository recovery;
    public InternalDisputeRecoveryController(InternalDisputeGuard guard,RecoveryRepository recovery){
        this.guard=guard;this.recovery=recovery;
    }

    public record Payment(String currency,String reference,BigDecimal amount,String note) {}
    public record PaymentRequest(String currency,String reference,BigDecimal amount,String note,String reverse) {}
    public record ImportRequest(List<Payment> rows) {}
    public record ReturnRequest(long version,String reason) {}

    @GetMapping("/internal/dispute/recovery")
    public Object balances(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"DISPUTE_RECOVERY_READ","/internal/dispute/recovery","RECOVERY_READ");
        return guard.scoped(tenant,()->recovery.balances(tenant));
    }

    @PostMapping("/internal/dispute/recovery/{id}/return")
    public Object returnDraft(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_RECOVERY_RETURN",body,"RECOVERY_RETURN");
        var request=parse(body,ReturnRequest.class);
        return guard.scoped(tenant,()->recovery.returnDraft(tenant,uuid(id),request.version(),request.reason()));
    }

    @PostMapping("/internal/dispute/recovery/{id}/decision")
    public Object decision(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_RECOVERY_DECISION",body,"CASE_DECISION");
        var request=parse(body,PaymentRequest.class);
        validate(request.currency(),request.reference(),request.amount(),request.note(),0);
        return guard.scoped(tenant,()->recovery.decision(tenant,uuid(id),request.currency(),request.reference(),
            request.amount(),request.note()));
    }

    @PostMapping("/internal/dispute/recovery/{id}/payment")
    public Object payment(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_RECOVERY_PAYMENT",body,"CASE_PAYMENT");
        var request=parse(body,PaymentRequest.class);
        validate(request.currency(),request.reference(),request.amount(),request.note(),0);
        UUID reverse=request.reverse()==null||request.reverse().isBlank()?null:uuid(request.reverse());
        return guard.scoped(tenant,()->recovery.payment(tenant,uuid(id),request.currency(),request.reference(),
            request.amount(),request.note(),reverse));
    }

    @PostMapping("/internal/dispute/recovery/{id}/import")
    public Object importPayments(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_RECOVERY_IMPORT",body,"REFUND_IMPORT");
        var request=parse(body,ImportRequest.class);
        var rows=request.rows()==null?List.<Payment>of():request.rows();
        if(rows.isEmpty()||rows.size()>200)throw new IllegalArgumentException("退款表须有1至200条数据行");
        var immutable=List.copyOf(rows);
        for(int index=0;index<immutable.size();index++){
            var row=immutable.get(index);
            try{validate(row.currency(),row.reference(),row.amount(),row.note(),index+2);}
            catch(IllegalArgumentException failure){
                throw new IllegalArgumentException("第 "+(index+2)+" 行未通过核验，整批未入账。"+failure.getMessage(),failure);
            }
        }
        var mapped=new ArrayList<RecoveryRepository.Payment>();
        for(var row:immutable)mapped.add(new RecoveryRepository.Payment(row.currency(),row.reference(),
            row.amount(),row.note()));
        return guard.scoped(tenant,()->recovery.importPayments(tenant,uuid(id),mapped));
    }

    /** 与宿主原校验一致：币种三位大写、流水号去空白且≤100、说明非空≤400、金额非负两位小数。 */
    private static void validate(String currency,String reference,BigDecimal amount,String note,int line){
        String prefix=line>0?"第 "+line+" 行：":"";
        if(currency==null||!currency.matches("[A-Z]{3}")||reference==null||note==null||amount==null
            ||reference.isBlank()||!reference.equals(reference.strip())||reference.length()>100
            ||note.isBlank()||note.length()>400||amount.signum()<0||amount.scale()>2||amount.precision()>18)
            throw new IllegalArgumentException(prefix+"请核实币种、流水编号、凭证说明和金额（最多两位小数）");
    }

    private static <T> T parse(String body,Class<T> type){
        if(body==null||body.isBlank())throw DisputeApiException.validation("缺少请求内容");
        try{return Json.MAPPER.convertValue(Json.parse(body),type);}
        catch(IllegalArgumentException failure){throw DisputeApiException.validation("请求格式无效");}
    }
    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw DisputeApiException.validation("标识无效");}
    }
}
