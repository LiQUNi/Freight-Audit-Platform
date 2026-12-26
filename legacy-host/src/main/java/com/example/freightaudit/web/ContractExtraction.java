package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.*;
import static com.example.freightaudit.Json.*;
import java.nio.file.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;


import com.example.freightaudit.authority.DocumentEventInbox;
import com.example.freightaudit.boundary.DocumentIntake;
import com.example.freightaudit.boundary.ExtractionEvidence;
import com.example.freightaudit.boundary.IdentityAccess;
import com.example.freightaudit.contract.ContractExtractionApplicationService;
import com.example.freightaudit.contract.DocumentTaskService;
import com.example.freightaudit.contract.DocumentTaskWorker;
import com.example.freightaudit.contract.DocumentTaskRepository;
import com.example.freightaudit.document.RemoteDeniedException;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
@RestController
public class ContractExtraction {
    private final ContractExtractionApplicationService service;
    private final ExtractionEvidence evidence;
    private final IdentityAccess identity;
    private final DocumentIntake intake;
    private final DocumentTaskWorker worker;
    private final RemoteDocumentClient remote;
    private final RemoteReplies replies;
    private final DocumentEventInbox inbox;
    private final boolean remoteEnabled;
    private final com.example.freightaudit.security.DemoQuota quota;
    public ContractExtraction(ContractExtractionApplicationService service,ExtractionEvidence evidence,IdentityAccess identity,
            DocumentIntake intake,DocumentTaskWorker worker,RemoteDocumentClient remote,RemoteReplies replies,
            DocumentEventInbox inbox,com.example.freightaudit.security.DemoQuota quota,
            @Value("${audit.document.remote-enabled:false}") boolean remoteEnabled){
        this.service=service;this.evidence=evidence;this.identity=identity;this.intake=intake;this.worker=worker;
        this.remote=remote;this.replies=replies;this.inbox=inbox;this.quota=quota;this.remoteEnabled=remoteEnabled;
    }
    private ContractExtractionApplicationService.ModelRequest modelRequest(HttpServletRequest request){
        return new ContractExtractionApplicationService.ModelRequest(request.getSession().getId(),request.getRemoteAddr());
    }

    @PostMapping("/api/tariffs/extract")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> extract(@RequestParam String text,HttpServletRequest request){
        // 远程模式：脱敏、模型与候选归 document；额度仍在宿主唯一权威处按用户动作扣减一次。
        if(remoteEnabled){
            if(text.isBlank()||text.length()>6000)throw new IllegalArgumentException("合同条款限 1 至 6000 字");
            quota.acquire(request.getSession().getId(),request.getRemoteAddr());
            return replies.object(remote.extractContractText(identity.current(),text));
        }
        return service.extract(text,modelRequest(request));
    }

    @PostMapping(value="/api/tariffs/extract-file",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> extractFile(@RequestParam MultipartFile file,HttpServletRequest request) throws Exception{
        if(file.isEmpty()||file.getSize()>2*1024*1024)throw new IllegalArgumentException("合同 PDF 限 2 MB 以内");
        if(remoteEnabled){
            byte[] bytes=file.getBytes();
            if(!DocumentTaskService.isPdf(DocumentTaskService.head(file)))throw new IllegalArgumentException("仅支持 PDF 合同");
            quota.acquire(request.getSession().getId(),request.getRemoteAddr());
            return replies.object(remote.extractContractFile(identity.current(),safeName(file.getOriginalFilename()),bytes));
        }
        return service.extractFile(file.getBytes(),file.getOriginalFilename(),modelRequest(request));
    }

    /** 20 MiB streaming receipt: the original is stored once, parsing continues in a persistent task. */
    @PostMapping(value="/api/tariffs/uploads",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> upload(@RequestParam("file") List<MultipartFile> files) throws Exception{
        var usable=files==null?List.<MultipartFile>of():files.stream().filter(file->file!=null&&!file.isEmpty()).toList();
        if(usable.isEmpty())throw new IllegalArgumentException("请选择合同原件");
        var first=usable.getFirst();
        String name=safeName(first.getOriginalFilename());
        byte[] head=DocumentTaskService.head(first);
        boolean single=DocumentTaskService.isPdf(head)
            ||(head.length>=2&&head[0]=='P'&&head[1]=='K'&&name.toLowerCase(Locale.ROOT).endsWith(".docx"));
        if(single&&usable.size()>1)throw new IllegalArgumentException("PDF 或 DOCX 合同请单个上传，图片合同请按顺序多选");
        if(single&&first.getSize()>DocumentTaskService.MAX_BYTES)throw new IllegalArgumentException("合同原件限 20 MiB 以内");
        if(remoteEnabled)return remoteUpload(usable,single,name,head);
        if(single){
            Path directory=Path.of("work/document-processing");Files.createDirectories(directory);
            Path temp=Files.createTempFile(directory,"upload-",".bin");
            boolean handed=false;
            try{
                try(var input=first.getInputStream();var output=Files.newOutputStream(temp)){input.transferTo(output);}
                long size=Files.size(temp);
                if(size==0)throw new IllegalArgumentException("上传文件为空");
                String sha=DocumentTaskService.sha256(temp);
                String kind,media;
                if(DocumentTaskService.isPdf(head)){kind=DocumentTaskRepository.PDF;media="application/pdf";}
                else{kind=DocumentTaskRepository.DOCX;media="application/vnd.openxmlformats-officedocument.wordprocessingml.document";}
                handed=true;
                return intake.receive(new DocumentIntake.Receipt(kind,name,media,size,sha,temp),Map.of());
            }finally{if(!handed)Files.deleteIfExists(temp);}
        }
        return intake.receiveImages(DocumentTaskRepository.IMAGE,usable,Map.of());
    }

    /** 远程模式：同一入口只做会话/角色校验与信封封装，受理与解析全部在 document 服务完成。 */
    private Map<String,Object> remoteUpload(List<MultipartFile> usable,boolean single,String name,byte[] head) throws Exception{
        var tenant=identity.current();
        if(single){
            String kind=DocumentTaskService.isPdf(head)?DocumentTaskRepository.PDF:DocumentTaskRepository.DOCX;
            String media=DocumentTaskService.isPdf(head)?"application/pdf"
                :"application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            return replies.object(remote.upload(tenant,kind,name,media,usable.getFirst().getBytes(),Map.of()));
        }
        var parts=new ArrayList<RemoteDocumentClient.Part>();
        for(var file:usable)parts.add(new RemoteDocumentClient.Part(safeName(file.getOriginalFilename()),"image/png",file.getBytes()));
        return replies.object(remote.uploadImages(tenant,DocumentTaskRepository.IMAGE,parts,Map.of()));
    }

    @GetMapping("/api/tariffs/uploads")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> uploads(){
        if(remoteEnabled)return replies.list(remote.get(identity.current(),"/internal/documents/tasks?limit=10","DOCUMENT_STATUS"));
        return intake.recent();
    }

    @GetMapping("/api/tariffs/uploads/{id}")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public Map<String,Object> uploadStatus(@PathVariable UUID id){
        if(remoteEnabled)return replies.object(remote.get(identity.current(),
            "/internal/documents/tasks/"+id,"DOCUMENT_STATUS"));
        return intake.status(id);
    }

    @PostMapping("/api/tariffs/uploads/{id}/cancel")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> cancelUpload(@PathVariable UUID id){
        if(remoteEnabled)return replies.object(remote.post(identity.current(),
            "/internal/documents/tasks/"+id+":cancel","DOCUMENT_CANCEL"));
        intake.cancel(id);
        worker.interrupt(id);
        return intake.status(id);
    }

    @GetMapping("/api/tariffs/candidates/{id}/source")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public ResponseEntity<?> source(@PathVariable UUID id){
        if(remoteEnabled)return replies.bytes(candidate(id,"/internal/documents/candidates/"+id+"/original","DOCUMENT_DOWNLOAD"));
        var tenant=identity.current();
        var document=evidence.candidateOriginal(tenant,id);
        MediaType type;
        try{type=MediaType.parseMediaType(document.mediaType());}catch(Exception e){type=MediaType.APPLICATION_OCTET_STREAM;}
        if(!Set.of("application/pdf","application/vnd.openxmlformats-officedocument.wordprocessingml.document","application/octet-stream").contains(type.toString()))
            type=MediaType.APPLICATION_OCTET_STREAM;
        String filename=safeName(document.filename());
        var headers=new HttpHeaders();
        headers.setContentType(type);
        headers.setContentLength(document.byteSize());
        headers.set(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename,StandardCharsets.UTF_8).build().toString());
        headers.set("X-Content-Type-Options","nosniff");
        headers.setCacheControl(CacheControl.noStore());
        // Small legacy originals stay a synchronous body; larger 20 MiB receipts stream.
        if(document.byteSize()<=2L*1024*1024)return new ResponseEntity<>(evidence.smallOriginal(tenant,document),headers,HttpStatus.OK);
        return new ResponseEntity<>((StreamingResponseBody)output->evidence.copySource(tenant,document.id(),output),headers,HttpStatus.OK);
    }

    @GetMapping("/api/tariffs/candidates/{id}/blocks")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> blocks(@PathVariable UUID id){
        if(remoteEnabled)return replies.list(remote.get(identity.current(),
            "/internal/documents/candidates/"+id+"/blocks","CANDIDATE_REVIEW"));
        return evidence.blocks(identity.current(),id);
    }

    @GetMapping("/api/tariffs/candidates/{id}/blocks/{block}/image")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public ResponseEntity<StreamingResponseBody> blockImage(@PathVariable UUID id,@PathVariable int block){
        if(block<1||block>500)throw new IllegalArgumentException("段落范围为1至500");
        if(remoteEnabled)return replies.stream(candidate(id,
            "/internal/documents/candidates/"+id+"/blocks/"+block+"/image","CANDIDATE_REVIEW"));
        var tenant=identity.current();
        evidence.requireBlock(tenant,id,block);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body((StreamingResponseBody)output->evidence.blockImage(tenant,id,block,output));
    }

    @GetMapping("/api/tariffs/candidates/{id}/pages")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> pages(@PathVariable UUID id){
        if(remoteEnabled)return replies.list(remote.get(identity.current(),
            "/internal/documents/candidates/"+id+"/pages","CANDIDATE_REVIEW"));
        return evidence.pages(identity.current(),id);
    }

    @GetMapping("/api/tariffs/candidates/{id}/pages/{page}/image")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public ResponseEntity<StreamingResponseBody> image(@PathVariable UUID id,@PathVariable int page){
        if(page<1||page>30)throw new IllegalArgumentException("页码范围为1至30");
        if(remoteEnabled)return replies.stream(candidate(id,
            "/internal/documents/candidates/"+id+"/pages/"+page+"/image","CANDIDATE_REVIEW"));
        var tenant=identity.current();
        evidence.requirePage(tenant,id,page);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body((StreamingResponseBody)output->evidence.pageImage(tenant,id,page,output));
    }

    /** 只有宿主已消费交接事件（DELIVERED）的候选才可读取证据；缺映射返回真实待交接状态。 */
    private com.example.freightaudit.document.RemoteDocumentClient.Reply candidate(UUID id,String path,String action){
        var tenant=identity.current();
        if(!inbox.delivered(tenant.tenant(),id.toString()))
            throw new RemoteDeniedException(409,"候选尚未完成交接，暂不可查看或下载；请等待处理完成后再打开");
        return remote.get(tenant,path,action);
    }

    static String safeName(String original){
        String name=Objects.toString(original,"contract");
        name=name.replace('\\','/');name=name.substring(name.lastIndexOf('/')+1).replaceAll("[\\r\\n\\x00]","_");
        if(name.isBlank()||name.length()>180)name="contract";
        return name;
    }
}
