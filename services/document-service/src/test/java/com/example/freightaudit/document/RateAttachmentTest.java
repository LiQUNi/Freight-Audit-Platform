package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-D / 02-09：费率附件原件、解析行与诊断由 document 保存；合同版本归属与人工映射
 * 仍归 audit（宿主），因此本库既不保存 version_id，也不承担按版本去重。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef",
    "document.handoff-ms=3600000"})
class RateAttachmentTest extends DocumentTestSupport {
    static final String MEDIA="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02_rate");
    static{PG.start();}
    static final HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        DocumentTestSupport.datasource(registry,PG,AUTHORITY);
    }
    @BeforeEach void reset(){AuthorityStub.reset(AuthorityStub.Mode.ALLOW);}

    @Test void uploadKeepsOriginalRowsAndCleanDiagnostic() throws Exception {
        byte[] bytes=workbook("28.00");
        String space=space("rate-upload");
        var response=upload(space,bytes);
        assertEquals(200,response.status(),response.text());
        var body=response.json();
        UUID attachment=UUID.fromString(body.path("id").asText());
        UUID source=UUID.fromString(body.path("source_document_id").asText());
        assertEquals(EnvelopeVerifier.sha256(bytes),body.path("sha256").asText());
        assertEquals("",body.path("diagnostic").asText());
        assertEquals(2,body.path("sheets").size());
        int rows=body.path("row_count").asInt();
        assertTrue(rows>0,"费率附件应写入解析行");
        assertArrayEquals(bytes,jdbc.queryForObject("select content from source_document where id=?",byte[].class,source),
            "原件字节必须与上传一致");
        assertEquals("RATE_ATTACHMENT",jdbc.queryForObject("select kind from source_document where id=?",String.class,source));
        assertEquals(rows,jdbc.queryForObject("select count(*) from tariff_rate_row where attachment_id=?",Integer.class,attachment));
        assertEquals("alice",jdbc.queryForObject("select uploaded_by from tariff_rate_attachment where id=?",String.class,attachment));
        assertEquals(1,jdbc.queryForObject("select count(*) from audit_event where resource_id=? and action='TARIFF_RATE_ATTACHMENT'",
            Integer.class,attachment.toString()));
    }

    @Test void sameWorkbookKeepsOneOriginalAndLeavesVersionDedupeToAudit() throws Exception {
        byte[] bytes=workbook("28.00");
        String space=space("rate-dedupe");
        var first=upload(space,bytes);
        var second=upload(space,bytes);
        assertEquals(200,first.status(),first.text());
        assertEquals(200,second.status(),second.text());
        assertNotEquals(first.json().path("id").asText(),second.json().path("id").asText(),
            "document 按附件保存，不按合同版本去重");
        assertEquals(first.json().path("source_document_id").asText(),second.json().path("source_document_id").asText(),
            "同内容原件只保存一次");
        assertEquals(1,jdbc.queryForObject("select count(*) from source_document where space=? and kind='RATE_ATTACHMENT'",
            Integer.class,space));
        assertEquals(2,jdbc.queryForObject("select count(*) from tariff_rate_attachment where space=?",Integer.class,space));
        assertEquals(0,jdbc.queryForObject("select count(*) from information_schema.columns "
            +"where table_name='tariff_rate_attachment' and column_name='version_id'",Integer.class),
            "V4 后附件表不得再保存合同版本列");
    }

    @Test void summariesKeepRequestOrderAndStayDigestBound() throws Exception {
        String space=space("rate-summaries");
        UUID one=UUID.fromString(upload(space,workbook("28.00")).json().path("id").asText());
        UUID two=UUID.fromString(upload(space,workbook("29.00")).json().path("id").asText());
        var body=orderedIds(List.of(two,one));
        String canonical="RATE_ATTACHMENT_IDS\n"+two+","+one;
        var response=postJson("/internal/documents/rate-attachments:summaries",body,space,"alice","LOGISTICS",
            "DOCUMENT_STATUS",digest(canonical));
        assertEquals(200,response.status(),response.text());
        var items=response.json();
        assertEquals(2,items.size());
        assertEquals(two.toString(),items.get(0).path("id").asText());
        assertEquals(one.toString(),items.get(1).path("id").asText());
        var other=space("rate-summaries-other");
        var hidden=postJson("/internal/documents/rate-attachments:summaries",body,other,"alice","LOGISTICS",
            "DOCUMENT_STATUS",digest(canonical));
        assertEquals(200,hidden.status(),hidden.text());
        assertEquals(0,hidden.json().size(),"其他空间不得读到本空间附件摘要");
        var tampered=postJson("/internal/documents/rate-attachments:summaries",body,space,"alice","LOGISTICS",
            "DOCUMENT_STATUS",digest(canonical.replace(two.toString(),one.toString())));
        assertEquals(403,tampered.status(),tampered.text());
    }

    @Test void rowsAndSourceStayTenantScopedAndPaged() throws Exception {
        byte[] bytes=workbook("28.00");
        String space=space("rate-read");
        UUID attachment=UUID.fromString(upload(space,bytes).json().path("id").asText());
        var page=get("/internal/documents/rate-attachments/"+attachment+"/rows?sheet=1&offset=1&limit=1",
            space,"alice","LOGISTICS","DOCUMENT_STATUS");
        assertEquals(200,page.status(),page.text());
        assertEquals(2,page.json().path("total").asInt());
        assertEquals(1,page.json().path("rows").size());
        assertEquals(2,page.json().path("rows").get(0).path("row_no").asInt());
        var source=get("/internal/documents/rate-attachments/"+attachment+"/source",space,"alice","LOGISTICS","DOCUMENT_DOWNLOAD");
        assertEquals(200,source.status(),source.text());
        assertArrayEquals(bytes,source.body());
        var hidden=get("/internal/documents/rate-attachments/"+attachment,space("rate-read-other"),"alice","LOGISTICS",
            "DOCUMENT_STATUS");
        assertEquals(404,hidden.status(),hidden.text());
    }

    @Test void unsafeWorkbookIsRejectedWithoutFacts() throws Exception {
        String space=space("rate-reject");
        var fake=postFile("/internal/documents/rate-attachments","fake.xlsx",MEDIA,"%PDF-1.7".getBytes(StandardCharsets.UTF_8),
            space,"alice","LOGISTICS","DOCUMENT_EXTRACT");
        assertEquals(400,fake.status(),fake.text());
        var csv=postFile("/internal/documents/rate-attachments","rates.csv","text/csv","a,b\n1,2\n".getBytes(StandardCharsets.UTF_8),
            space,"alice","LOGISTICS","DOCUMENT_EXTRACT");
        assertEquals(400,csv.status(),csv.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from tariff_rate_attachment where space=?",Integer.class,space));
        assertEquals(0,jdbc.queryForObject("select count(*) from source_document where space=? and kind='RATE_ATTACHMENT'",
            Integer.class,space));
    }

    private Response upload(String space,byte[] bytes) throws Exception {
        return postFile("/internal/documents/rate-attachments","rates.xlsx",MEDIA,bytes,space,"alice","LOGISTICS","DOCUMENT_EXTRACT");
    }
    private static Map<String,Object> orderedIds(List<UUID> ids){
        var body=new LinkedHashMap<String,Object>();
        body.put("ids",ids);
        return body;
    }
    private static String digest(String canonical){
        return EnvelopeVerifier.sha256(canonical.getBytes(StandardCharsets.UTF_8));
    }
    static byte[] workbook(String firstPrice) throws Exception {
        try(var wb=new XSSFWorkbook()){
            var rate=wb.createSheet("费率");
            fill(rate,0,new Object[]{"体积除数","首重克数","首重价格","续重克数","续重价格","偏远费","旺季费率"});
            fill(rate,1,new Object[]{5000,500,firstPrice,100,4.00,12.00,"8%"});
            var note=wb.createSheet("备注");
            fill(note,0,new Object[]{"本表为合成费率样例，仅用于测试"});
            var out=new ByteArrayOutputStream();wb.write(out);return out.toByteArray();
        }
    }
    private static void fill(org.apache.poi.ss.usermodel.Sheet sheet,int index,Object[] values){
        Row row=sheet.createRow(index);
        for(int c=0;c<values.length;c++){
            if(values[c]==null)continue;
            var cell=row.createCell(c);
            if(values[c] instanceof Number number)cell.setCellValue(number.doubleValue());
            else cell.setCellValue(values[c].toString());
        }
    }
}
