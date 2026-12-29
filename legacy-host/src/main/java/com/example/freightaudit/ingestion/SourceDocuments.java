package com.example.freightaudit.ingestion;

import com.example.freightaudit.ingestion.mapper.SourceDocumentMapper;
import com.example.freightaudit.security.*;
import java.io.*;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

@Repository
public class SourceDocuments {
    private final SourceDocumentMapper documents;
    private final TenantTransactions transactions;
    public SourceDocuments(SourceDocumentMapper documents,TenantTransactions transactions){this.documents=documents;this.transactions=transactions;}
    public record Document(UUID id,String kind,String sha256,String mediaType,String filename,long byteSize) {}
    public List<Document> list(TenantContext tenant,int offset,int limit) {
        if(offset<0||limit<1||limit>100)throw new IllegalArgumentException("单据分页范围无效");
        return transactions.read(tenant,()->documents.documentList(tenant.tenant(),limit,offset).stream().map(SourceDocuments::document).toList());
    }
    public Document get(TenantContext tenant,UUID id) {
        return transactions.read(tenant,()->document(one(documents.documentGet(tenant.tenant(),id))));
    }
    public Document forExtraction(TenantContext tenant,UUID id) {
        return transactions.read(tenant,()->document(one(documents.documentForExtraction(tenant.tenant(),id))));
    }
    public Document forCandidate(TenantContext tenant,UUID id) {
        return transactions.read(tenant,()->document(one(documents.documentForCandidate(tenant.tenant(),id))));
    }
    public void copyTo(TenantContext tenant,UUID id,OutputStream output) {
        transactions.read(tenant,()->{
            var rows=documents.documentContent(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            byte[] content=(byte[])rows.getFirst().get("content");
            try{output.write(content);}
            catch(IOException e){throw new UncheckedIOException(e);}
            return null;
        });
    }
    public byte[] legacyBytes(TenantContext tenant,Document document) {
        if(document.byteSize()>2L*1024*1024)throw new IllegalArgumentException("请通过统一单据下载入口读取原件");
        var output=new ByteArrayOutputStream();copyTo(tenant,document.id(),output);return output.toByteArray();
    }
    private static Map<String,Object> one(List<Map<String,Object>> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    private static Document document(Map<String,Object> row){
        return new Document((UUID)row.get("id"),(String)row.get("kind"),(String)row.get("sha256"),
            (String)row.get("media_type"),(String)row.get("filename"),((Number)row.get("byte_size")).longValue());
    }
}
