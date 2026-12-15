package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.security.DemoQuota;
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


import com.example.freightaudit.contract.ContractExtractionApplicationService;
import com.example.freightaudit.contract.DocumentTaskService;
import com.example.freightaudit.contract.DocumentTaskWorker;
import com.example.freightaudit.contract.DocumentTaskRepository;
@RestController
public class ContractExtraction {
    private final ContractExtractionApplicationService service;
    private final SourceDocuments documents;
    private final com.example.freightaudit.contract.ContractRepository contracts;
    private final com.example.freightaudit.security.TenantAccess access;
    private final DocumentTaskService uploads;
    private final DocumentTaskRepository tasks;
    private final DocumentTaskWorker worker;
    public ContractExtraction(ContractExtractionApplicationService service,SourceDocuments documents,com.example.freightaudit.security.TenantAccess access,
            com.example.freightaudit.contract.ContractRepository contracts,DocumentTaskService uploads,DocumentTaskRepository tasks,DocumentTaskWorker worker){
        this.service=service;this.documents=documents;this.access=access;this.contracts=contracts;this.uploads=uploads;this.tasks=tasks;this.worker=worker;
    }
    private ContractExtractionApplicationService.ModelRequest modelRequest(HttpServletRequest request){
        return new ContractExtractionApplicationService.ModelRequest(request.getSession().getId(),request.getRemoteAddr());
    }

    @PostMapping("/api/tariffs/extract")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> extract(@RequestParam String text,HttpServletRequest request){ return service.extract(text,modelRequest(request)); }

    @PostMapping(value="/api/tariffs/extract-file",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> extractFile(@RequestParam MultipartFile file,HttpServletRequest request) throws Exception{
        if(file.isEmpty()||file.getSize()>2*1024*1024)throw new IllegalArgumentException("合同 PDF 限 2 MB 以内");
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
        if(DocumentTaskService.isPdf(head)||(head.length>=2&&head[0]=='P'&&head[1]=='K'&&name.toLowerCase(Locale.ROOT).endsWith(".docx"))){
            if(usable.size()>1)throw new IllegalArgumentException("PDF 或 DOCX 合同请单个上传，图片合同请按顺序多选");
            if(first.getSize()>DocumentTaskService.MAX_BYTES)throw new IllegalArgumentException("合同原件限 20 MiB 以内");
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
                return uploads.receive(new DocumentTaskService.Upload(kind,name,media,size,sha,temp));
            }finally{if(!handed)Files.deleteIfExists(temp);}
        }
        return uploads.receiveImages(DocumentTaskRepository.IMAGE,usable,Map.of());
    }

    @GetMapping("/api/tariffs/uploads")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> uploads(){return uploads.recent();}

    @GetMapping("/api/tariffs/uploads/{id}")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public Map<String,Object> uploadStatus(@PathVariable UUID id){return uploads.status(id);}

    @PostMapping("/api/tariffs/uploads/{id}/cancel")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> cancelUpload(@PathVariable UUID id){
        uploads.cancel(id);
        worker.interrupt(id);
        return uploads.status(id);
    }

    @GetMapping("/api/tariffs/candidates/{id}/source")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public ResponseEntity<?> source(@PathVariable UUID id){
        var tenant=access.current();
        UUID source=null;
        try{source=documents.forCandidate(tenant,id).id();}
        catch(org.springframework.dao.EmptyResultDataAccessException ignored){}
        if(source==null)source=tasks.sourceForCandidate(tenant,id);
        if(source==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        UUID documentId=source;
        var document=documents.get(tenant,documentId);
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
        if(document.byteSize()<=2L*1024*1024)return new ResponseEntity<>(documents.legacyBytes(tenant,document),headers,HttpStatus.OK);
        return new ResponseEntity<>((StreamingResponseBody)output->documents.copyTo(tenant,documentId,output),headers,HttpStatus.OK);
    }

    @GetMapping("/api/tariffs/candidates/{id}/blocks")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> blocks(@PathVariable UUID id){return contracts.blocks(access.current(),id);}

    @GetMapping("/api/tariffs/candidates/{id}/blocks/{block}/image")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public ResponseEntity<StreamingResponseBody> blockImage(@PathVariable UUID id,@PathVariable int block){
        if(block<1||block>500)throw new IllegalArgumentException("段落范围为1至500");
        var tenant=access.current();
        contracts.requireBlock(tenant,id,block);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body(output->contracts.blockImage(tenant,id,block,output));
    }

    @GetMapping("/api/tariffs/candidates/{id}/pages")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> pages(@PathVariable UUID id){return contracts.pages(access.current(),id);}

    @GetMapping("/api/tariffs/candidates/{id}/pages/{page}/image")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> image(@PathVariable UUID id,@PathVariable int page){
        if(page<1||page>30)throw new IllegalArgumentException("页码范围为1至30");
        var tenant=access.current();
        contracts.requirePage(tenant,id,page);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body(output->contracts.pageImage(tenant,id,page,output));
    }

    static String safeName(String original){
        String name=Objects.toString(original,"contract");
        name=name.replace('\\','/');name=name.substring(name.lastIndexOf('/')+1).replaceAll("[\\r\\n\\x00]","_");
        if(name.isBlank()||name.length()>180)name="contract";
        return name;
    }
}
