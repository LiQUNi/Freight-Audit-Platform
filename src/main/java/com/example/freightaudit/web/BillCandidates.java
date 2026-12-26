package com.example.freightaudit.web;

import com.example.freightaudit.boundary.CandidateConfirmation;
import com.example.freightaudit.ingestion.BillCandidateImportService;
import com.example.freightaudit.ingestion.BillStatementImportService;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** D07/D12 endpoints: bill originals (PDF, ordered images or CSV/XLSX) reviewed into a confirmation. */
@RestController
public class BillCandidates {
    private final BillCandidateImportService bills;
    private final BillStatementImportService statements;
    private final CandidateConfirmation confirmation;
    public BillCandidates(BillCandidateImportService bills,BillStatementImportService statements,CandidateConfirmation confirmation){
        this.bills=bills;this.statements=statements;this.confirmation=confirmation;
    }

    @PostMapping(value="/api/relations/bills/uploads",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String,Object> upload(@RequestParam String carrier,@RequestParam String contract,@RequestParam String statement,
            @RequestParam("file") List<MultipartFile> files) throws Exception {
        return bills.upload(carrier,contract,statement,files);
    }

    /** D12: a structured statement is parsed into reviewable lines; confirmation is unchanged. */
    @PostMapping(value="/api/relations/bills/statements",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String,Object> uploadStatement(@RequestParam String carrier,@RequestParam String contract,
            @RequestParam("file") MultipartFile file){
        return statements.upload(carrier,contract,file);
    }

    @GetMapping("/api/relations/bills")
    List<Map<String,Object>> list(){return bills.list();}

    @GetMapping("/api/relations/bills/tasks/{task}")
    Map<String,Object> task(@PathVariable UUID task){return bills.status(task);}

    @GetMapping("/api/relations/bills/{id}")
    Map<String,Object> detail(@PathVariable UUID id){return bills.detail(id);}

    @PutMapping("/api/relations/bills/{id}/lines")
    Map<String,Object> saveLines(@PathVariable UUID id,@RequestBody BillCandidateImportService.LinesRequest request){
        return bills.saveLines(id,request);
    }

    @PostMapping("/api/relations/bills/{id}/confirm")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    Map<String,Object> confirm(@PathVariable UUID id){return confirmation.confirmBill(id);}

    @GetMapping("/api/relations/bills/{id}/source")
    ResponseEntity<StreamingResponseBody> source(@PathVariable UUID id){
        var headers=new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.set("X-Content-Type-Options","nosniff");
        headers.setCacheControl(CacheControl.noStore());
        return new ResponseEntity<>((StreamingResponseBody)output->bills.source(id,output),headers,HttpStatus.OK);
    }
}
