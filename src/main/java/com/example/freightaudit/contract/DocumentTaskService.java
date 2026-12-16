package com.example.freightaudit.contract;

import com.example.freightaudit.security.TenantAccess;
import com.example.freightaudit.security.TenantContext;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

/** Unified 20 MiB receipt: original bytes stream to source_document, parse runs in a persistent task. */
@Service
public class DocumentTaskService {
    public static final long MAX_BYTES=20L*1024*1024,MAX_PART_BYTES=10L*1024*1024,MAX_GROUP_BYTES=50L*1024*1024;
    private final DocumentTaskRepository tasks;
    private final TenantAccess access;
    public DocumentTaskService(DocumentTaskRepository tasks,TenantAccess access){this.tasks=tasks;this.access=access;}

    public record Upload(String kind,String filename,String mediaType,long size,String sha256,Path content){}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,Object> receive(Upload upload) throws Exception {
        return receive(upload,Map.of());
    }
    public Map<String,Object> receive(Upload upload,Map<String,Object> context) throws Exception {
        var tenant=access.current();
        try{
            var receipt=tasks.receive(tenant,upload.kind(),upload.sha256(),upload.filename(),upload.mediaType(),upload.size(),Files.newInputStream(upload.content()),context);
            return status(tenant,receipt.id());
        }finally{Files.deleteIfExists(upload.content());}
    }
    /**
     * Ordered image group receipt: every part is stored once as its own original,
     * the group keeps a stable identity so a retried upload stays idempotent.
     */
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,Object> receiveImages(String kind,List<org.springframework.web.multipart.MultipartFile> files,
            Map<String,Object> context) throws Exception {
        var usable=files==null?List.<org.springframework.web.multipart.MultipartFile>of()
            :files.stream().filter(file->file!=null&&!file.isEmpty()).toList();
        if(usable.isEmpty())throw new IllegalArgumentException("请选择1至10张图片");
        if(usable.size()>DocumentTaskRepository.MAX_IMAGES)throw new IllegalArgumentException("一次最多上传10张图片");
        var tenant=access.current();
        Path directory=Path.of("work/document-processing");Files.createDirectories(directory);
        var temps=new ArrayList<Path>();
        try{
            long total=0;var parts=new ArrayList<DocumentTaskRepository.Part>();
            var digest=MessageDigest.getInstance("SHA-256");
            digest.update((kind+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for(var file:usable){
                if(file.getSize()>MAX_PART_BYTES)throw new IllegalArgumentException("单张图片限 10 MiB，请压缩后重新上传");
                String media=imageMedia(head(file));
                if(media==null)throw new IllegalArgumentException("仅支持 PNG 或 JPEG 图片，请转换后重新上传");
                total+=file.getSize();
                if(total>MAX_GROUP_BYTES)throw new IllegalArgumentException("图片组超过 50 MiB，请拆分后上传");
                Path temp=Files.createTempFile(directory,"image-",".bin");
                temps.add(temp);
                try(var input=file.getInputStream();var output=Files.newOutputStream(temp)){input.transferTo(output);}
                String sha=sha256(temp),name=safeName(file.getOriginalFilename());
                digest.update((sha+"\n"+name+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                parts.add(new DocumentTaskRepository.Part(name,media,Files.size(temp),sha,temp));
            }
            var receipt=tasks.receiveImages(tenant,kind,HexFormat.of().formatHex(digest.digest()),parts,context);
            return status(tenant,receipt.id());
        }finally{for(Path temp:temps)Files.deleteIfExists(temp);}
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> status(UUID id){return status(access.current(),id);}
    private Map<String,Object> status(TenantContext tenant,UUID id){
        var receipt=tasks.task(tenant,id);
        var out=new LinkedHashMap<String,Object>();
        out.put("id",receipt.candidateId());
        out.put("taskId",receipt.id());
        out.put("kind",receipt.kind());
        out.put("status",receipt.status());
        out.put("processingStatus",receipt.status().equals("READY")?"READY":receipt.status());
        out.put("progressDone",receipt.progressDone());
        out.put("progressTotal",receipt.progressTotal());
        out.put("attempts",receipt.attempts());
        out.put("sourceUrl","/api/documents/"+receipt.sourceDocumentId()+"/source");
        if(receipt.candidateId()!=null){
            out.put("pagesUrl",receipt.kind().equals(DocumentTaskRepository.DOCX)?"":"/api/tariffs/candidates/"+receipt.candidateId()+"/pages");
            out.put("blocksUrl",receipt.kind().equals(DocumentTaskRepository.DOCX)?"/api/tariffs/candidates/"+receipt.candidateId()+"/blocks":"");
        }
        out.put("fields",Map.of());
        out.put("warning",warning(receipt));
        return out;
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public void cancel(UUID id){tasks.cancel(access.current(),id);}
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> recent(){return tasks.recent(access.current(),10);}

    static String warning(DocumentTaskRepository.Receipt receipt){
        return switch(receipt.status()){
            case "QUEUED"->"已进入处理队列，完成后自动载入页图/段落；可在本页取消。";
            case "RUNNING"->"本地受限进程正在处理（已处理 "+receipt.progressDone()+" 项），请勿重复上传。";
            case "READY"->"处理完成，请对照原件逐项核对费率并完成字段复核后再发布。";
            case "CANCELLED"->"处理已取消，原件仍保留；如需继续请重新上传同一文件。";
            default->reason(receipt.diagnostic());
        };
    }
    public static String reason(String diagnostic){
        return switch(Objects.toString(diagnostic,"")){
            case "PAGE_LIMIT"->"PDF 最多 30 页，请拆分后上传。";
            case "PIXEL_LIMIT"->"页面超过 1200 万像素，请检查页面尺寸。";
            case "UNSUPPORTED_PAGE_ROTATION"->"当前请将 PDF 页面旋正后重新上传。";
            case "ENCRYPTED_PDF"->"请提供未加密的 PDF。";
            case "OCR_TIMEOUT","TIME_LIMIT"->"处理超时，请检查清晰度与页面复杂度。";
            case "TEXT_LIMIT"->"文字超过 200 万字符，请拆分。";
            case "ACTIVE_CONTENT"->"请移除文档动作或嵌入附件后重传。";
            case "MACRO_DOCUMENT"->"DOCX 含宏，已拒绝处理；请另存为不含宏的文档。";
            case "EXTERNAL_LINK"->"DOCX 含外部链接，已拒绝处理。";
            case "EMBEDDED_OBJECT"->"DOCX 含嵌入对象，已拒绝处理。";
            case "INVALID_ARCHIVE_PATH"->"DOCX 压缩包路径异常，已拒绝处理。";
            case "ENTRY_LIMIT","ARCHIVE_LIMIT"->"DOCX 压缩包结构或体积超限，已拒绝处理。";
            case "IMAGE_LIMIT"->"文档内图片数量或像素超限。";
            case "FORMULA_CELL"->"费率表含公式，无法确认真实值，请另存为数值后重新上传。";
            case "MEMORY_LIMIT","DISK_LIMIT"->"文档处理资源超出限制，请拆分后重试。";
            case "BLOCK_LIMIT"->"文档段落或单元格超过 500 项，请拆分。";
            case "OCR_FAILED"->"本地 OCR 失败，请检查图片清晰度或改用其他原件。";
            case "EMPTY_DOCUMENT"->"文档没有可提取的正文或表格，请检查原件。";
            case "AUTHORIZATION_REVOKED"->"上传账号已失去当前空间权限，任务已终止。";
            case "FILE_LIMIT"->"文件超过 20 MiB 处理上限。";
            case ""->"";
            default->"请检查文件是否损坏，或重新导出后上传。";
        };
    }
    public static byte[] head(org.springframework.web.multipart.MultipartFile file){
        try(var input=file.getInputStream()){return input.readNBytes(8);}
        catch(java.io.IOException e){throw new IllegalArgumentException("无法读取上传文件");}
    }
    public static boolean isPdf(byte[] head){
        return head.length>=5&&head[0]=='%'&&head[1]=='P'&&head[2]=='D'&&head[3]=='F'&&head[4]=='-';
    }
    public static String imageMedia(byte[] head){
        if(head.length>=8&&(head[0]&0xff)==0x89&&head[1]=='P'&&head[2]=='N'&&head[3]=='G')return "image/png";
        if(head.length>=3&&(head[0]&0xff)==0xff&&(head[1]&0xff)==0xd8&&(head[2]&0xff)==0xff)return "image/jpeg";
        return null;
    }
    public static String safeName(String original){
        String name=Objects.toString(original,"document");
        name=name.replace('\\','/');name=name.substring(name.lastIndexOf('/')+1).replaceAll("[\\r\\n\\x00]","_");
        if(name.isBlank()||name.length()>180)name="document";
        return name;
    }
    public static String sha256(Path file) throws Exception {
        try(var input=Files.newInputStream(file)){
            var digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[64*1024];int read;
            while((read=input.read(buffer))>0)digest.update(buffer,0,read);
            return HexFormat.of().formatHex(digest.digest());
        }
    }
}
