package com.example.freightaudit.web;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.dispute.DisputeService;
import com.example.freightaudit.security.TenantAccess;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.StringWriter;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.apache.commons.csv.*;

@Service
public class WorkspaceApplicationService {
    private final WorkspaceRepository workspace;
    private final QueueRepository queue;
    private final TenantAccess access;
    private final ModelGateway gateway;
    private final PrivacyMasker masker;
    private final DisputeService disputes;
    private final com.example.freightaudit.document.DocumentCapabilities capabilities;
    public WorkspaceApplicationService(WorkspaceRepository workspace,QueueRepository queue,TenantAccess access,
            ModelGateway gateway,PrivacyMasker masker,DisputeService disputes,
            com.example.freightaudit.document.DocumentCapabilities capabilities){
        this.workspace=workspace;this.queue=queue;this.access=access;this.gateway=gateway;this.masker=masker;this.disputes=disputes;
        this.capabilities=capabilities;
    }
    public record Home(boolean modelAvailable,boolean nerAvailable,List<Map<String,Object>> datasets){}
    public record Export(String filename,String content){}

    public Home home(String path,UUID run){
        var datasets=workspace.home(access.current(),run,"/tasks".equals(path));
        return capabilities.enabled()
            ?new Home(capabilities.model(),capabilities.privacy(),datasets)
            :new Home(gateway.available(),masker.ready(),datasets);
    }
    public Map<String,Object> info(UUID dataset){
        var out=workspace.snapshot(access.current(),dataset);
        out.put("model",capabilities.enabled()
            ?capabilities.model()&&capabilities.privacy()
            :gateway.available()&&masker.ready());
        return out;
    }
    @PreAuthorize("hasRole('ADMIN')")
    public void user(String username,boolean enabled,String role){workspace.user(access.current(),username,enabled,role);}
    @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    public void schedule(UUID dataset,boolean enabled){workspace.schedule(access.current(),dataset,enabled);}
    @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    public void carrier(String code,String name){
        if(code==null||!code.matches("[A-Za-z0-9_-]{1,80}")||name==null||name.isBlank()||name.length()>120)throw new IllegalArgumentException("请检查承运商编号和名称");
        workspace.carrier(access.current(),code,name);
    }
    private List<JsonNode> select(UUID run,Map<String,String> filters){return queue.rows(access.current(),run,filters,null,null);}
    public Map<String,Object> queuePage(UUID run,Map<String,String> filters,int offset,int limit){return queue.page(access.current(),run,filters,offset,limit);}
    public Map<String,Object> queueSummary(UUID run,Map<String,String> filters,boolean charts){return queue.summary(access.current(),run,filters,charts);}
    public Map<String,Object> queue(UUID run,Map<String,String> filters){return queue.legacy(access.current(),run,filters);}

    public Export export( UUID run, Map<String,String> filters)throws Exception{
        boolean portal="true".equals(filters.get("eligible"));
        StringWriter out=new StringWriter();
        try(var csv=new CSVPrinter(out,CSVFormat.DEFAULT)){
            if(portal)csv.printRecord("Carrier_Invoice_Number","Disputed_Tracking_ID","carrier_name","billed_total","expected_total_cost","Claim_Refund_Amount","Dispute_Reason_Code");
            else csv.printRecord("运单号","币种","核验状态","合同应收","账单收费","可争议金额","异常原因");
            for(var r:select(run,filters)){
                if(portal){
                    if(!b(r,"eligible")||!"USD".equals(s(r,"currency")))continue;
                    csv.printRecord(AuditApplicationService.safe(s(r,"invoice")),AuditApplicationService.safe(s(r,"trackingId")),AuditApplicationService.safe(s(r,"carrier")),s(r,"billed"),s(r,"expected"),s(r,"recoverable"),
                        String.join(" | ",rows(r.path("findings")).stream().map(f->s(f,"code")).toList()));
                }else csv.printRecord(AuditApplicationService.safe(s(r,"trackingId")),s(r,"currency"),s(r,"state"),s(r,"expected"),s(r,"billed"),s(r,"recoverable"),s(r,"reasons"));
            }
        }
        return new Export((portal?"ups-claims":"audit")+".csv",portal?out.toString():"\ufeff"+out);
    }
      @PreAuthorize("hasAnyRole('ADMIN','OWNER','REVIEWER')")
    public Map<String,String> bulk( UUID run, Map<String,String> selected, Map<String,String> filters){
        var tenant=access.current();
        var answers=new LinkedHashMap<String,String>();
        var candidates=new HashMap<String,JsonNode>();
        for(var row:select(run,filters))if(b(row,"bulk"))candidates.put(s(row,"trackingId"),row);
        selected.forEach((id,revision)->{
            var row=candidates.get(id);
            if(row==null||!revision.equals(s(row,"revision"))){answers.put(id,"已变更或不符合条件，请刷新");return;}
            try {disputes.approve(run,id,Long.parseLong(revision),tenant.actor());answers.put(id,"已登记");}
            catch(RuntimeException e){answers.put(id,"登记失败，请刷新核对");}
        });
        return answers;
    }
}
