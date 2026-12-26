package com.example.freightaudit.ingestion;

import com.example.freightaudit.security.*;
import java.io.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SourceDocuments {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public SourceDocuments(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}
    public record Document(UUID id,String kind,String sha256,String mediaType,String filename,long byteSize) {}
    private static final String COLUMNS="id,kind,sha256,media_type,filename,byte_size";
    private static final org.springframework.jdbc.core.RowMapper<Document> DOCUMENT=(rows,index)->new Document(rows.getObject(1,UUID.class),rows.getString(2),rows.getString(3),rows.getString(4),rows.getString(5),rows.getLong(6));
    public List<Document> list(TenantContext tenant,int offset,int limit) {
        if(offset<0||limit<1||limit>100)throw new IllegalArgumentException("单据分页范围无效");
        return transactions.read(tenant,()->jdbc.query("select "+COLUMNS+" from source_document where space=? order by created_at desc,id limit ? offset ?",DOCUMENT,tenant.tenant(),limit,offset));
    }
    public Document get(TenantContext tenant,UUID id) {
        return transactions.read(tenant,()->jdbc.queryForObject("select "+COLUMNS+" from source_document where space=? and id=?",DOCUMENT,tenant.tenant(),id));
    }
    public Document forExtraction(TenantContext tenant,UUID id) {
        return transactions.read(tenant,()->jdbc.queryForObject("select "+COLUMNS+" from source_document where space=? and extraction_id=?",DOCUMENT,tenant.tenant(),id));
    }
    public Document forCandidate(TenantContext tenant,UUID id) {
        return transactions.read(tenant,()->jdbc.queryForObject("select "+COLUMNS+" from source_document where space=? and candidate_id=?",DOCUMENT,tenant.tenant(),id));
    }
    public void copyTo(TenantContext tenant,UUID id,OutputStream output) {
        transactions.read(tenant,()->jdbc.query("""
            select coalesce(d.content,e.raw_bytes,c.source_bytes) from source_document d
            left join extraction e on e.space=d.space and e.id=d.extraction_id
            left join tariff_candidate c on c.space=d.space and c.id=d.candidate_id
            where d.space=? and d.id=?
            """,rows->{
                if(!rows.next())throw new org.springframework.dao.EmptyResultDataAccessException(1);
                try(var input=rows.getBinaryStream(1)){input.transferTo(output);}
                catch(IOException e){throw new java.io.UncheckedIOException(e);}
                return null;
            },tenant.tenant(),id));
    }
    public byte[] legacyBytes(TenantContext tenant,Document document) {
        if(document.byteSize()>2L*1024*1024)throw new IllegalArgumentException("请通过统一单据下载入口读取原件");
        var output=new ByteArrayOutputStream();copyTo(tenant,document.id(),output);return output.toByteArray();
    }
}
