package com.example.freightaudit.document.web;

import com.example.freightaudit.document.Json;
import com.example.freightaudit.document.domain.DocumentIntakeService;
import com.example.freightaudit.document.domain.DocumentRepository;
import com.example.freightaudit.document.domain.DocumentTaskWorker;
import com.example.freightaudit.document.security.DocumentApiException;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * document 服务内部 API（契约 document-intake-and-evidence v1.0）。
 * 每个动作先校验服务信封，再按资源 space 做本地资源范围判断；不传播浏览器会话。
 * 请求摘要约定：读操作与取消为 sha256("METHOD path")，单件受理为原件字节 sha256，
 * 图片组为组身份 sha256（kind + 各件 sha/filename，与受理算法一致）。
 */
@RestController
@RequestMapping("/internal/documents")
public class InternalDocumentController {
    private static final Set<String> KINDS=Set.of("CONTRACT_PDF","CONTRACT_DOCX","CONTRACT_IMAGE","BILL_PDF","BILL_IMAGE");
    private static final Path WORK=Path.of("work/document-processing");
    private final DocumentIntakeService intake;
    private final DocumentRepository documents;
    private final DocumentTaskWorker worker;
    private final EnvelopeVerifier verifier;
    private final com.example.freightaudit.document.extraction.ModelGateway gateway;
    private final com.example.freightaudit.document.extraction.PrivacyMasker masker;
    public InternalDocumentController(DocumentIntakeService intake,DocumentRepository documents,
            DocumentTaskWorker worker,EnvelopeVerifier verifier,
            com.example.freightaudit.document.extraction.ModelGateway gateway,
            com.example.freightaudit.document.extraction.PrivacyMasker masker){
        this.intake=intake;this.documents=documents;this.worker=worker;this.verifier=verifier;
        this.gateway=gateway;this.masker=masker;
    }

    @GetMapping("/health")
    public Map<String,Object> health(){return Map.of("status","UP","service","document");}

    @PostMapping(value="/receipts",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> receipt(@RequestParam("metadata") String metadata,@RequestParam("file") MultipartFile file,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature) throws Exception {
        var request=metadata(metadata);
        String kind=text(request,"kind"),filename=DocumentIntakeService.safeName(text(request,"filename"));
        if(!KINDS.contains(kind))throw DocumentApiException.validation("文档类型不受支持");
        if(kind.endsWith("_IMAGE"))throw DocumentApiException.validation("图片合同请使用有序图片组接口");
        if(file==null||file.isEmpty())throw DocumentApiException.validation("上传文件为空");
        if(file.getSize()>DocumentIntakeService.MAX_BYTES)throw DocumentApiException.fileLimit("文件超过 20 MiB 处理上限");
        byte[] head=DocumentIntakeService.head(file);
        String media;
        if(kind.endsWith("_PDF")){
            if(!DocumentIntakeService.isPdf(head))throw DocumentApiException.validation("文件内容不是 PDF");
            media="application/pdf";
        }else{
            if(head.length<2||head[0]!='P'||head[1]!='K')throw DocumentApiException.validation("文件内容不是 DOCX");
            media="application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        Files.createDirectories(WORK);
        Path temp=Files.createTempFile(WORK,"upload-",".bin");
        boolean handed=false;
        try{
            try(var input=file.getInputStream();var output=Files.newOutputStream(temp)){input.transferTo(output);}
            long size=Files.size(temp);
            String sha=DocumentIntakeService.sha256(temp);
            String claimed=text(request,"sha256");
            if(!claimed.isBlank()&&!claimed.equalsIgnoreCase(sha))throw DocumentApiException.validation("文件摘要与请求元数据不一致");
            TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_UPLOAD",sha);
            handed=true;
            return intake.receive(tenant,new DocumentIntakeService.Upload(kind,filename,media,size,sha,temp),context(request));
        }finally{if(!handed)Files.deleteIfExists(temp);}
    }

    @PostMapping(value="/receipts:images",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> receiptImages(@RequestParam("metadata") String metadata,
            @RequestParam("file") List<MultipartFile> files,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature) throws Exception {
        var request=metadata(metadata);
        String kind=text(request,"kind");
        if(!Set.of("CONTRACT_IMAGE","BILL_IMAGE").contains(kind))throw DocumentApiException.validation("图片组类型不受支持");
        var batch=intake.prepareImages(kind,files);
        boolean handed=false;
        try{
            TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_UPLOAD",batch.groupSha256());
            handed=true;
            return intake.receiveImages(tenant,kind,batch,context(request));
        }finally{if(!handed)DocumentIntakeService.deleteParts(batch);}
    }

    /** V3-04-D：审计数据集原件（交运/账单表 CSV/XLSX）登记；不建解析任务，返回原件 id 供 audit 受控引用。 */
    @PostMapping(value="/originals",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> original(@RequestParam("metadata") String metadata,@RequestParam("file") MultipartFile file,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature) throws Exception {
        var request=metadata(metadata);
        String kind=text(request,"kind"),filename=DocumentIntakeService.safeName(text(request,"filename"));
        if(!Set.of("WAREHOUSE","INVOICE").contains(kind))throw DocumentApiException.validation("原件类型不受支持");
        if(file==null||file.isEmpty())throw DocumentApiException.validation("上传文件为空");
        if(file.getSize()>50L*1024*1024)throw DocumentApiException.fileLimit("原件超过 50 MiB 处理上限");
        String media=text(request,"mediaType");
        if(!Set.of("text/csv","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet").contains(media))
            throw DocumentApiException.validation("原件仅支持 CSV 或 XLSX");
        Files.createDirectories(WORK);
        Path temp=Files.createTempFile(WORK,"original-",".bin");
        boolean handed=false;
        try{
            try(var input=file.getInputStream();var output=Files.newOutputStream(temp)){input.transferTo(output);}
            long size=Files.size(temp);
            String sha=DocumentIntakeService.sha256(temp);
            String claimed=text(request,"sha256");
            if(!claimed.isBlank()&&!claimed.equalsIgnoreCase(sha))throw DocumentApiException.validation("文件摘要与请求元数据不一致");
            TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_UPLOAD",sha);
            handed=true;
            UUID id=documents.storeOriginal(tenant,kind,sha,filename,media,size,temp);
            return Map.of("id",id,"sha256",sha,"byteSize",size);
        }finally{if(!handed)Files.deleteIfExists(temp);}
    }

    @GetMapping("/tasks")
    public List<Map<String,Object>> tasks(@RequestParam(value="limit",defaultValue="10") int limit,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",
            digest("GET",request));
        return documents.recent(tenant,limit);
    }

    @GetMapping("/tasks/{taskId}")
    public Map<String,Object> task(@PathVariable UUID taskId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",
            digest("GET",request));
        return intake.status(tenant,taskId);
    }

    @PostMapping("/tasks/{taskId}:cancel")
    public Map<String,Object> cancel(@PathVariable UUID taskId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_CANCEL",
            digest("POST",request));
        intake.cancel(tenant,taskId);
        worker.interrupt(taskId);
        return intake.status(tenant,taskId);
    }

    @GetMapping("/candidates/{candidateId}/pages")
    public List<Map<String,Object>> pages(@PathVariable UUID candidateId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"CANDIDATE_REVIEW",
            digest("GET",request));
        return documents.pages(tenant,candidateId);
    }

    @GetMapping("/candidates/{candidateId}/blocks")
    public List<Map<String,Object>> blocks(@PathVariable UUID candidateId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"CANDIDATE_REVIEW",
            digest("GET",request));
        return documents.blocks(tenant,candidateId);
    }

    @GetMapping("/candidates/{candidateId}/pages/{page}/image")
    public ResponseEntity<StreamingResponseBody> pageImage(@PathVariable UUID candidateId,@PathVariable int page,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        if(page<1||page>30)throw DocumentApiException.validation("页码范围为1至30");
        TenantContext tenant=verifier.verify(envelope,signature,"CANDIDATE_REVIEW",
            digest("GET",request));
        return image(output->documents.pageImage(tenant,candidateId,page,output));
    }

    @GetMapping("/candidates/{candidateId}/blocks/{block}/image")
    public ResponseEntity<StreamingResponseBody> blockImage(@PathVariable UUID candidateId,@PathVariable int block,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        if(block<1||block>500)throw DocumentApiException.validation("段落范围为1至500");
        TenantContext tenant=verifier.verify(envelope,signature,"CANDIDATE_REVIEW",
            digest("GET",request));
        return image(output->documents.blockImage(tenant,candidateId,block,output));
    }

    @GetMapping("/candidates/{candidateId}/original")
    public ResponseEntity<?> original(@PathVariable UUID candidateId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_DOWNLOAD",
            digest("GET",request));
        var document=documents.candidateOriginal(tenant,candidateId);
        MediaType type;
        try{type=MediaType.parseMediaType(document.mediaType());}catch(Exception failure){type=MediaType.APPLICATION_OCTET_STREAM;}
        if(!Set.of("application/pdf","application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/octet-stream").contains(type.toString()))type=MediaType.APPLICATION_OCTET_STREAM;
        var headers=new HttpHeaders();
        headers.setContentType(type);
        headers.setContentLength(document.byteSize());
        headers.set(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
            .filename(DocumentIntakeService.safeName(document.filename()),StandardCharsets.UTF_8).build().toString());
        headers.set("X-Content-Type-Options","nosniff");
        headers.setCacheControl(CacheControl.noStore());
        if(document.candidateBytes()){
            if(document.byteSize()<=2L*1024*1024)
                return new ResponseEntity<>(documents.candidateSourceBytes(tenant,candidateId,2L*1024*1024),headers,HttpStatus.OK);
            return new ResponseEntity<>((StreamingResponseBody)output->documents.copyCandidateSource(tenant,candidateId,output),headers,HttpStatus.OK);
        }
        if(document.byteSize()<=2L*1024*1024)
            return new ResponseEntity<>(documents.sourceBytes(tenant,document.id(),2L*1024*1024),headers,HttpStatus.OK);
        return new ResponseEntity<>((StreamingResponseBody)output->documents.copySource(tenant,document.id(),output),headers,HttpStatus.OK);
    }

    private static ResponseEntity<StreamingResponseBody> image(StreamingResponseBody body){
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body(body);
    }
    /** 摘要覆盖方法与完整请求目标（含查询串），避免同路径不同参数复用签名。 */
    /** 宿主页面能力标志：远程模式下模型/脱敏是否可用由 document 回答，避免按钮与真实能力不符。 */
    @GetMapping("/capabilities")
    public Map<String,Object> capabilities(@RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,HttpServletRequest request){
        verifier.verify(envelope,signature,"DOCUMENT_STATUS",digest("GET",request));
        return Map.of("model",gateway.available(),"privacy",masker.ready());
    }
    private static String digest(String method,HttpServletRequest request){
        String query=request.getQueryString();
        return EnvelopeVerifier.requestDigest(method,request.getRequestURI()
            +(query==null||query.isBlank()?"":"?"+query));
    }
    private static JsonNode metadata(String metadata){
        try{return Json.parse(metadata);}catch(RuntimeException failure){throw DocumentApiException.validation("请求元数据不是有效 JSON");}
    }
    private static String text(JsonNode node,String key){return node.path(key).asText("");}
    @SuppressWarnings("unchecked")
    private static Map<String,Object> context(JsonNode request){
        var node=request.path("context");
        if(node.isMissingNode()||node.isNull())return Map.of();
        if(!node.isObject())throw DocumentApiException.validation("context 必须是对象");
        return new LinkedHashMap<>((Map<String,Object>)Json.MAPPER.convertValue(node,Map.class));
    }
}
