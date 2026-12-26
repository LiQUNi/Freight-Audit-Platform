package com.example.freightaudit.document.web;

import com.example.freightaudit.document.domain.BillExtractionService;
import com.example.freightaudit.document.domain.ContractExtractionService;
import com.example.freightaudit.document.security.DocumentApiException;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 同步文本/合同与旧账单提取的内部 API（契约 document-intake-and-evidence §7）。
 * 请求摘要约定：合同文本 `sha256("CONTRACT_TEXT\n"+text)`、账单文本 `sha256("BILL_TEXT\n"+text)`、
 * 文件为原件字节 SHA-256；读/下载沿用 `sha256("METHOD 路径含查询串")`。
 */
@RestController
@RequestMapping("/internal/documents")
public class InternalExtractionController {
    private final ContractExtractionService contracts;
    private final BillExtractionService bills;
    private final EnvelopeVerifier verifier;
    public InternalExtractionController(ContractExtractionService contracts,BillExtractionService bills,EnvelopeVerifier verifier){
        this.contracts=contracts;this.bills=bills;this.verifier=verifier;
    }

    @PostMapping(value="/contract-extractions",consumes=MediaType.APPLICATION_JSON_VALUE)
    public Map<String,Object> contractText(@RequestBody Map<String,Object> body,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature){
        String text=Objects.toString(body.get("text"),"");
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_EXTRACT",
            EnvelopeVerifier.sha256(("CONTRACT_TEXT\n"+text).getBytes(StandardCharsets.UTF_8)));
        return contracts.text(tenant,text);
    }

    @PostMapping(value="/contract-extractions:file",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> contractFile(@RequestParam("file") MultipartFile file,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature) throws Exception {
        if(file==null||file.isEmpty())throw DocumentApiException.validation("上传文件为空");
        if(file.getSize()>2L*1024*1024)throw DocumentApiException.validation("合同 PDF 限 2 MB 以内");
        byte[] bytes=file.getBytes();
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_EXTRACT",EnvelopeVerifier.sha256(bytes));
        return contracts.file(tenant,bytes,file.getOriginalFilename());
    }

    @PostMapping(value="/bill-extractions",consumes=MediaType.APPLICATION_JSON_VALUE)
    public Map<String,Object> billText(@RequestBody Map<String,Object> body,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature){
        String text=Objects.toString(body.get("text"),"");
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_EXTRACT",
            EnvelopeVerifier.sha256(("BILL_TEXT\n"+text).getBytes(StandardCharsets.UTF_8)));
        return bills.extract(tenant,text,text.getBytes(StandardCharsets.UTF_8),"pasted.txt");
    }

    @PostMapping(value="/bill-extractions:file",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> billFile(@RequestParam("file") MultipartFile file,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature) throws Exception {
        if(file==null||file.isEmpty())throw DocumentApiException.validation("上传文件为空");
        if(file.getSize()>2L*1024*1024)throw DocumentApiException.validation("仅支持2MB以内文本PDF");
        byte[] bytes=file.getBytes();
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_EXTRACT",EnvelopeVerifier.sha256(bytes));
        return bills.file(tenant,bytes,file.getOriginalFilename());
    }

    @GetMapping("/extractions")
    public List<Map<String,Object>> extractions(@RequestParam(value="limit",defaultValue="10") int limit,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",digest("GET",request));
        return bills.list(tenant,limit);
    }

    @GetMapping("/extractions/{extractionId}")
    public Map<String,Object> extraction(@PathVariable UUID extractionId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",digest("GET",request));
        return bills.saved(tenant,extractionId);
    }

    @GetMapping("/extractions/{extractionId}/original")
    public ResponseEntity<byte[]> original(@PathVariable UUID extractionId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_DOWNLOAD",digest("GET",request));
        byte[] bytes=bills.bytes(tenant,extractionId);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(bytes.length)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(bytes);
    }

    private static String digest(String method,HttpServletRequest request){
        String query=request.getQueryString();
        return EnvelopeVerifier.requestDigest(method,request.getRequestURI()
            +(query==null||query.isBlank()?"":"?"+query));
    }
}
