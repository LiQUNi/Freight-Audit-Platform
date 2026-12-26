package com.example.freightaudit.boundary;

import com.example.freightaudit.contract.DocumentTaskService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** V3-01 同进程适配：把 {@link DocumentIntake} 委托给现有文档任务服务，行为与错误保持不变。 */
@Component
public class LocalDocumentIntake implements DocumentIntake {
    private final DocumentTaskService uploads;
    public LocalDocumentIntake(DocumentTaskService uploads){this.uploads=uploads;}

    @Override public Map<String,Object> receive(Receipt receipt,Map<String,Object> context) throws Exception {
        return uploads.receive(new DocumentTaskService.Upload(receipt.kind(),receipt.filename(),receipt.mediaType(),
            receipt.size(),receipt.sha256(),receipt.content()),context);
    }
    @Override public Map<String,Object> receiveImages(String kind,List<MultipartFile> files,Map<String,Object> context) throws Exception {
        return uploads.receiveImages(kind,files,context);
    }
    @Override public Map<String,Object> status(UUID taskId){return uploads.status(taskId);}
    @Override public List<Map<String,Object>> recent(){return uploads.recent();}
    @Override public void cancel(UUID taskId){uploads.cancel(taskId);}
}
