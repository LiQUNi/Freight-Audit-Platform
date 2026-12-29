package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.*;
import java.io.*;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContextHolder;

/** D08 XLSX rate attachments: mapping evidence, publish guard and unsafe workbooks. */
class TariffRateAttachmentTest {
    static final Map<String,Integer> COLUMNS=Map.of("divisor",1,"firstGrams",2,"firstCents",3,"stepGrams",4,"stepCents",5,"remoteFeeCents",6,"peakBps",7);
    static final String MEDIA="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    @BeforeAll static void start(){DocumentTaskTest.start();}
    @AfterAll static void stop(){DocumentTaskTest.stop();}

    static ContractTerms terms(UUID candidate,LocalDate from,LocalDate through,int firstCents){
        return new ContractTerms("CN","RATE-2026",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            from,through,5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,firstCents,400,true,"合同约定偏远地区在交运时已确认授权方可收取",1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,candidate);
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
    static byte[] formulaWorkbook() throws Exception {
        try(var wb=new XSSFWorkbook()){
            var rate=wb.createSheet("费率");
            fill(rate,0,new Object[]{"体积除数","首重价格"});
            var row=rate.createRow(1);row.createCell(0).setCellValue(5000);row.createCell(1).setCellFormula("100*28");
            var out=new ByteArrayOutputStream();wb.write(out);return out.toByteArray();
        }
    }
    static void fill(org.apache.poi.ss.usermodel.Sheet sheet,int index,Object[] values){
        Row row=sheet.createRow(index);
        for(int c=0;c<values.length;c++){
            if(values[c]==null)continue;
            var cell=row.createCell(c);
            if(values[c] instanceof Number number)cell.setCellValue(number.doubleValue());
            else cell.setCellValue(values[c].toString());
        }
    }
    interface ZipEditor {void edit(ZipOutputStream zip) throws IOException;}
    static void put(ZipOutputStream zip,String name,byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));zip.write(bytes);zip.closeEntry();
    }
    static byte[] repack(byte[] source,ZipEditor editor) throws IOException {
        var output=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(output);var input=new ZipInputStream(new ByteArrayInputStream(source))){
            ZipEntry entry;
            while((entry=input.getNextEntry())!=null){
                zip.putNextEntry(new ZipEntry(entry.getName()));input.transferTo(zip);zip.closeEntry();
            }
            editor.edit(zip);
        }
        return output.toByteArray();
    }
    static MockMultipartFile file(String name,byte[] bytes){
        return new MockMultipartFile("file",name,MEDIA,bytes);
    }

    @Test void attachmentMappingIsRequiredAndMustMatchContract() throws Exception {
        var scope=DocumentTaskTest.scope("d08a","d08a_alice","d08a_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"d08a_alice");
            var repository=new TariffRateAttachmentRepository(scope.mappers().rateAttachments(),scope.tx());
            var service=new TariffRateAttachmentService(repository,scope.parser(),scope.access());
            byte[] bytes=workbook("28.00");
            Files.createDirectories(java.nio.file.Path.of("reports/r4/R4-03-03"));
            Files.write(java.nio.file.Path.of("reports/r4/R4-03-03/synthetic-rate-attachment.xlsx"),bytes);
            var terms=terms(null,LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),2800);
            UUID version=scope.contracts().draft(alice,UUID.randomUUID(),terms,write(terms.toJson()));
            var uploaded=service.upload(version,file("rates.xlsx",bytes));
            assertEquals("",uploaded.get("diagnostic"),String.valueOf(uploaded.get("warning")));
            assertEquals(2,((List<?>)uploaded.get("sheets")).size());
            assertEquals(3,uploaded.get("row_count"));
            assertEquals("/api/tariffs/attachments/"+uploaded.get("id")+"/source",uploaded.get("sourceUrl"));
            assertEquals(uploaded.get("id"),service.upload(version,file("rates.xlsx",bytes)).get("id"),"the same workbook is received once");
            UUID attachment=(UUID)uploaded.get("id");
            var rows=service.rows(attachment,1,0,50);
            assertEquals(2,((Number)rows.get("total")).intValue());
            assertTrue(rows.get("rows").toString().contains("5000"),rows.toString());
            // Review cannot pass while a required fee column is still unconfirmed.
            scope.contracts().submit(alice,version);
            var missing=assertThrows(IllegalArgumentException.class,()->scope.contracts().approve(alice,version));
            assertTrue(missing.getMessage().contains("请先在费率附件中确认"),missing.getMessage());
            // A wrong cell is confirmed as a conflict, never silently accepted.
            var conflict=service.map(attachment,"firstCents",1,2,2);
            assertEquals(true,conflict.get("conflict"),conflict.toString());
            var unreadable=assertThrows(IllegalArgumentException.class,()->service.map(attachment,"peakBps",2,1,1));
            assertTrue(unreadable.getMessage().contains("第 2 表 第 1 行第 1 列"),unreadable.getMessage());
            var blocked=assertThrows(IllegalArgumentException.class,()->scope.contracts().approve(alice,version));
            assertTrue(blocked.getMessage().contains("请先在费率附件中确认")||blocked.getMessage().contains("冲突"),blocked.getMessage());
            for(var entry:COLUMNS.entrySet()){
                var result=service.map(attachment,entry.getKey(),1,2,entry.getValue());
                assertEquals(false,result.get("conflict"),entry.getKey()+" -> "+result);
            }
            var first=service.map(attachment,"firstCents",1,2,3);
            assertEquals(2800,first.get("value"));
            assertEquals(2800,first.get("expected"));
            assertEquals("28.00",first.get("raw"));
            scope.contracts().approve(alice,version);
            scope.contracts().publish(alice,version);
            assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where id=?",String.class,version));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where space='user:d08a_alice' and action='TARIFF_RATE_ATTACHMENT'",Integer.class));
            assertEquals(7,admin.queryForObject("select count(*) from tariff_rate_mapping where space='user:d08a_alice' and attachment_id=?",Integer.class,attachment));
            // Published evidence is frozen: neither the mapping nor the original rows can change.
            assertThrows(IllegalArgumentException.class,()->service.map(attachment,"firstCents",1,2,3));
            assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                "delete from tariff_rate_mapping where space='user:d08a_alice' and attachment_id=? and field='firstCents'",attachment));
            assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                "update tariff_rate_row set cells='[]'::jsonb where space='user:d08a_alice' and attachment_id=? and sheet_index=1 and row_no=2",attachment));
            // Another tenant can neither list, read rows nor upload onto the version.
            var bob=DocumentTaskTest.login(scope.access(),"d08a_bob");
            assertTrue(service.list(version).isEmpty());
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->service.rows(attachment,1,0,10));
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->service.upload(version,file("rates.xlsx",bytes)));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void ambiguousAttachmentsAndUnsafeWorkbooks() throws Exception {
        var scope=DocumentTaskTest.scope("d08b","d08b_alice");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"d08b_alice");
            var repository=new TariffRateAttachmentRepository(scope.mappers().rateAttachments(),scope.tx());
            var service=new TariffRateAttachmentService(repository,scope.parser(),scope.access());
            var terms=terms(null,LocalDate.of(2026,1,1),LocalDate.of(2026,6,30),2800);
            UUID version=scope.contracts().draft(alice,UUID.randomUUID(),terms,write(terms.toJson()));
            byte[] first=workbook("28.00"),second=workbook("29.00");
            UUID one=(UUID)service.upload(version,file("rates-a.xlsx",first)).get("id");
            UUID two=(UUID)service.upload(version,file("rates-b.xlsx",second)).get("id");
            for(var entry:COLUMNS.entrySet()){
                service.map(one,entry.getKey(),1,2,entry.getValue());
                service.map(two,entry.getKey(),1,2,entry.getValue());
            }
            scope.contracts().submit(alice,version);
            var ambiguous=assertThrows(IllegalArgumentException.class,()->scope.contracts().approve(alice,version));
            assertTrue(ambiguous.getMessage().contains("不一致"),ambiguous.getMessage());
            service.clear(one,"firstCents");service.clear(two,"firstCents");
            service.map(one,"firstCents",1,2,3);
            service.clear(two,"firstCents");
            scope.contracts().approve(alice,version);
            // A rejected workbook keeps its original but never becomes a rate source.
            var formula=service.upload(version,file("formula.xlsx",formulaWorkbook()));
            assertEquals("FORMULA_CELL",formula.get("diagnostic"));
            assertEquals(0,formula.get("row_count"));
            assertTrue(String.valueOf(formula.get("warning")).contains("公式"),String.valueOf(formula.get("warning")));
            assertThrows(IllegalArgumentException.class,()->service.map((UUID)formula.get("id"),"divisor",1,1,1));
            assertThrows(IllegalArgumentException.class,()->service.upload(version,file("fake.xlsx","%PDF-1.7".getBytes())));
            assertEquals("MACRO_DOCUMENT",diagnostic(service,version,repack(first,zip->put(zip,"xl/vbaProject.bin","macro".getBytes()))));
            assertEquals("EXTERNAL_LINK",diagnostic(service,version,repack(first,zip->put(zip,"xl/externalLinks/externalLink1.xml","<externalLink/>".getBytes()))));
            assertEquals("EMBEDDED_OBJECT",diagnostic(service,version,repack(first,zip->put(zip,"xl/embeddings/oleObject1.bin","ole".getBytes()))));
            assertEquals("INVALID_ARCHIVE_PATH",diagnostic(service,version,repack(first,zip->put(zip,"../escape.xml","x".getBytes()))));
            assertTrue(admin.queryForObject("select count(*) from source_document where space='user:d08b_alice' and kind='RATE_ATTACHMENT'",Integer.class)>=1);
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    static String diagnostic(TariffRateAttachmentService service,UUID version,byte[] bytes) throws Exception {
        return String.valueOf(service.upload(version,file("broken-"+Math.abs(Arrays.hashCode(bytes))+".xlsx",bytes)).get("diagnostic"));
    }
}
