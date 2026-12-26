package com.example.freightaudit.contract;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Rate attachments of one contract revision: immutable workbook original, parsed
 * rows and the human-confirmed cell mapping. Nothing here is visible across spaces.
 */
@Repository
public class TariffRateAttachmentRepository {
    public static final List<String> FIELDS=List.of("divisor","firstGrams","firstCents","stepGrams","stepCents","remoteFeeCents","peakBps");
    private static final Set<String> EDITABLE=Set.of(ContractRepository.DRAFT,ContractRepository.RETURNED,ContractRepository.IN_REVIEW);
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public TariffRateAttachmentRepository(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public static String label(String field){
        return switch(field){
            case "divisor"->"体积除数";
            case "firstGrams"->"首重克数";
            case "firstCents"->"首重价格（分）";
            case "stepGrams"->"续重克数";
            case "stepCents"->"续重价格（分）";
            case "remoteFeeCents"->"偏远费（分）";
            case "peakBps"->"旺季费率（基点）";
            default->field;
        };
    }
    /** Fields that must be confirmed from the attachment before this contract can be reviewed or published. */
    public static List<String> required(ContractTerms terms){
        return terms.remoteAuthorized()?FIELDS:FIELDS.stream().filter(field->!field.equals("remoteFeeCents")).toList();
    }
    public static Integer expected(ContractTerms terms,String field){
        return switch(field){
            case "divisor"->terms.divisor();
            case "firstGrams"->terms.firstGrams();
            case "firstCents"->terms.firstCents();
            case "stepGrams"->terms.stepGrams();
            case "stepCents"->terms.stepCents();
            case "remoteFeeCents"->terms.remoteFeeCents();
            case "peakBps"->terms.peakBps();
            default->null;
        };
    }
    /**
     * One cell text becomes the stored integer: grams and divisor stay integers,
     * money is converted to cents and the peak rate to basis points.
     */
    public static int interpret(String field,String text){
        String raw=Objects.toString(text,"").strip();
        var matcher=java.util.regex.Pattern.compile("[-+]?\\d+(?:\\.\\d+)?").matcher(raw);
        if(!matcher.find())throw new IllegalArgumentException("所选单元格无法识别为数值："+raw);
        String matched=matcher.group();
        if(matcher.find())throw new IllegalArgumentException("所选单元格含多个数值，请选择单个费率单元格");
        var number=new java.math.BigDecimal(matched);
        try{
            switch(field){
                case "firstGrams","stepGrams","divisor"->{
                    if(number.stripTrailingZeros().scale()>0||number.signum()<=0)throw new IllegalArgumentException("所选单元格须为正整数："+raw);
                    return number.intValueExact();
                }
                case "firstCents","stepCents","remoteFeeCents"->{
                    var cents=number.movePointRight(2).setScale(0,java.math.RoundingMode.UNNECESSARY);
                    if(cents.abs().compareTo(java.math.BigDecimal.valueOf(Integer.MAX_VALUE))>0)
                        throw new IllegalArgumentException("所选金额超出范围："+raw);
                    return cents.intValueExact();
                }
                case "peakBps"->{
                    var bps=number.movePointRight(2).setScale(0,java.math.RoundingMode.UNNECESSARY);
                    if(bps.signum()<0||bps.compareTo(java.math.BigDecimal.valueOf(10000))>0)
                        throw new IllegalArgumentException("旺季费率须在0至100%之间："+raw);
                    return bps.intValueExact();
                }
                default->throw new IllegalArgumentException("不支持的费率字段");
            }
        }catch(ArithmeticException|NumberFormatException e){
            throw new IllegalArgumentException("所选单元格小数位过多，无法精确到分或基点："+raw);
        }
    }

    public record Part(String filename,String mediaType,long size,String sha256,Path content) {}

    public void requireEditable(TenantContext tenant,UUID version){
        transactions.read(tenant,()->{
            String status=jdbc.queryForObject("select status from tariff_version where space=? and id=?",String.class,tenant.tenant(),version);
            if(!EDITABLE.contains(status))throw new IllegalArgumentException("只有草稿、已退回或待审核的合同可以关联费率附件");
            return null;
        });
    }
    public Map<String,Object> completed(TenantContext tenant,UUID version,String sha256){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select a.id,a.filename,a.byte_size,a.sheets::text as sheets,a.row_count,a.diagnostic,a.uploaded_by,a.created_at,
                 l.version_id,l.content_sha256
                from tariff_rate_attachment a join tariff_version_attachment l on l.space=a.space and l.attachment_id=a.id
                where l.space=? and l.version_id=? and l.content_sha256=? and a.diagnostic=''
                """,tenant.tenant(),version,sha256);
            return rows.isEmpty()?null:summary(tenant,rows.getFirst());
        });
    }
    public UUID insertSource(TenantContext tenant,Part part) throws IOException {
        return transactions.write(tenant,()->{
            UUID source=jdbc.query("select id from source_document where space=? and kind='RATE_ATTACHMENT' and sha256=? and content is not null",
                (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),part.sha256()).stream().findFirst().orElse(null);
            if(source!=null)return source;
            UUID document=UUID.randomUUID();
            jdbc.update(connection->{
                var statement=connection.prepareStatement("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,'RATE_ATTACHMENT',?,?,?,?,?,?)");
                statement.setObject(1,document);statement.setString(2,tenant.tenant());statement.setString(3,part.sha256());
                statement.setString(4,part.mediaType());statement.setString(5,part.filename());statement.setLong(6,part.size());
                statement.setString(7,tenant.actor());
                try{statement.setBinaryStream(8,Files.newInputStream(part.content()),part.size());}
                catch(IOException e){throw new UncheckedIOException(e);}
                return statement;
            });
            return document;
        });
    }
    public UUID begin(TenantContext tenant,UUID version,UUID source,String sha256,String filename,long size){
        return transactions.write(tenant,()->{
            UUID id=UUID.randomUUID();
            jdbc.update("""
                insert into tariff_rate_attachment(id,space,source_document_id,sha256,filename,byte_size,uploaded_by)
                values(?,?,?,?,?,?,?)
                """,id,tenant.tenant(),source,sha256,filename,size,tenant.actor());
            attach(tenant,version,id,sha256);
            return id;
        });
    }
    public int storeRows(TenantContext tenant,UUID attachment,DocumentParser.ParsedXlsx parsed) throws IOException {
        var batch=new ArrayList<Object[]>();int[] count={0};
        try{
            parsed.forEachRow((sheet,row,cells)->{
                batch.add(new Object[]{tenant.tenant(),attachment,sheet,row,write(cells.stream()
                    .map(cell->new Object[]{cell.column(),cell.text(),cell.type()}).toList())});
                count[0]++;
                if(batch.size()>=500)flushRows(tenant,batch);
            });
            flushRows(tenant,batch);
        }catch(IOException e){throw e;}
        return count[0];
    }
    private void flushRows(TenantContext tenant,List<Object[]> batch){
        if(batch.isEmpty())return;
        var copy=List.copyOf(batch);batch.clear();
        transactions.write(tenant,()->{
            jdbc.batchUpdate("insert into tariff_rate_row(space,attachment_id,sheet_index,row_no,cells) values(?,?,?,?,?::jsonb)",copy);
            return null;
        });
    }
    public void finish(TenantContext tenant,UUID attachment,List<DocumentParser.ParsedSheet> sheets,int rows){
        transactions.write(tenant,()->{
            var encoded=new ArrayList<Map<String,Object>>();
            for(var sheet:sheets)encoded.add(Map.of("index",sheet.index(),"name",sheet.name(),"rows",sheet.rows()));
            int changed=jdbc.update("""
                update tariff_rate_attachment set sheets=?::jsonb,row_count=?,diagnostic=''
                where space=? and id=? and diagnostic='INCOMPLETE'
                """,write(encoded),rows,tenant.tenant(),attachment);
            if(changed!=1)throw new IllegalStateException("费率附件状态已变化，请重新上传");
            event(tenant,"TARIFF_RATE_ATTACHMENT",attachment,Map.of("rows",rows,"sheets",sheets.size()));
            return null;
        });
    }
    public void fail(TenantContext tenant,UUID attachment,String reason){
        transactions.write(tenant,()->{
            jdbc.update("update tariff_rate_attachment set diagnostic=? where space=? and id=? and diagnostic='INCOMPLETE'",
                reason.length()>200?reason.substring(0,200):reason,tenant.tenant(),attachment);
            return null;
        });
    }
    public Map<String,Object> summary(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select a.id,l.version_id,a.filename,a.byte_size,a.sheets::text as sheets,a.row_count,a.diagnostic,a.uploaded_by,a.created_at,
                 a.sha256,a.source_document_id
                from tariff_rate_attachment a left join tariff_version_attachment l on l.space=a.space and l.attachment_id=a.id
                where a.space=? and a.id=?
                """,tenant.tenant(),attachment);
            if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            return summary(tenant,rows.getFirst());
        });
    }
    private Map<String,Object> summary(TenantContext tenant,Map<String,Object> row){
        var out=new LinkedHashMap<String,Object>(row);
        UUID id=(UUID)row.get("id");
        out.put("sheets",MAPPER.convertValue(parse(String.valueOf(row.get("sheets"))),List.class));
        out.put("sourceUrl","/api/tariffs/attachments/"+id+"/source");
        out.put("mappings",mappingsOf(tenant,id));
        String diagnostic=Objects.toString(row.get("diagnostic"),"");
        out.put("warning",reason(diagnostic));
        out.put("usable",diagnostic.isEmpty());
        return out;
    }
    public List<Map<String,Object>> list(TenantContext tenant,UUID version){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select a.id,l.version_id,a.filename,a.byte_size,a.sheets::text as sheets,a.row_count,a.diagnostic,a.uploaded_by,a.created_at,
                 a.sha256,a.source_document_id
                from tariff_rate_attachment a join tariff_version_attachment l on l.space=a.space and l.attachment_id=a.id
                where l.space=? and l.version_id=? order by a.created_at,a.id
                """,tenant.tenant(),version);
            var result=new ArrayList<Map<String,Object>>();
            for(var row:rows)result.add(summary(tenant,row));
            return result;
        });
    }
    private List<Map<String,Object>> mappingsOf(TenantContext tenant,UUID attachment){
        return jdbc.queryForList("""
            select field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by,created_at
            from tariff_rate_mapping where space=? and attachment_id=? order by field
            """,tenant.tenant(),attachment);
    }
    /** 远程模式下映射仍写宿主：读取当前空间内的确认记录。 */
    public List<Map<String,Object>> mappings(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->mappingsOf(tenant,attachment));
    }
    /** audit 归属关系：附件属于哪个合同版本；不读取 document 的表。 */
    public List<Map<String,Object>> attachments(TenantContext tenant,UUID version){
        return transactions.read(tenant,()->jdbc.queryForList("""
            select attachment_id,content_sha256,created_at from tariff_version_attachment
            where space=? and version_id=? order by created_at,attachment_id
            """,tenant.tenant(),version));
    }
    public void attach(TenantContext tenant,UUID version,UUID attachment,String sha256){
        transactions.write(tenant,()->{
            jdbc.update("""
                insert into tariff_version_attachment(space,version_id,attachment_id,content_sha256) values(?,?,?,?)
                on conflict(space,version_id,attachment_id) do nothing
                """,tenant.tenant(),version,attachment,sha256);
            return null;
        });
    }
    public Map<String,Object> versionOf(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select l.version_id,v.status,v.terms::text as terms from tariff_version_attachment l
                join tariff_version v on v.space=l.space and v.id=l.version_id
                where l.space=? and l.attachment_id=?
                """,tenant.tenant(),attachment);
            if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    /** 远程上传前的幂等检查：同一版本、同一内容只保留一个附件。 */
    public UUID attachmentIdForContent(TenantContext tenant,UUID version,String sha256){
        return transactions.read(tenant,()->{
            var ids=jdbc.query("select attachment_id from tariff_version_attachment where space=? and version_id=? and content_sha256=?",
                (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),version,sha256);
            return ids.stream().findFirst().orElse(null);
        });
    }
    /** 远程模式的映射确认：单元格文本已由 document 校验存在，本地只保存快照与确认人。 */
    public Map<String,Object> recordMapping(TenantContext tenant,UUID attachment,UUID version,String field,
            int sheet,int rowNo,int column,String raw,int value){
        return transactions.write(tenant,()->{
            jdbc.update("""
                insert into tariff_rate_mapping(space,attachment_id,field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by)
                values(?,?,?,?,?,?,?,?,?)
                on conflict(space,attachment_id,field) do update set sheet_index=excluded.sheet_index,row_no=excluded.row_no,
                 col_no=excluded.col_no,raw_text=excluded.raw_text,value_text=excluded.value_text,
                 confirmed_by=excluded.confirmed_by,created_at=now()
                """,tenant.tenant(),attachment,field,sheet,rowNo,column,
                raw.length()>500?raw.substring(0,500):raw,Integer.toString(value),tenant.actor());
            event(tenant,"TARIFF_RATE_MAPPING",version,
                Map.of("attachment",attachment.toString(),"field",field,"value",value,"row",rowNo,"column",column));
            var out=new LinkedHashMap<String,Object>();
            out.put("field",field);out.put("label",label(field));out.put("raw",raw);out.put("value",value);
            return out;
        });
    }
    /** 用 document 的附件摘要组装宿主响应：映射/警告/可用性仍由宿主与 document 诊断共同决定。 */
    public Map<String,Object> compose(TenantContext tenant,Map<String,Object> document){
        var out=new LinkedHashMap<String,Object>(document);
        UUID id=UUID.fromString(String.valueOf(document.get("id")));
        out.put("sourceUrl","/api/tariffs/attachments/"+id+"/source");
        out.put("mappings",mappings(tenant,id));
        String diagnostic=Objects.toString(document.get("diagnostic"),"");
        out.put("warning",reason(diagnostic));
        out.put("usable",diagnostic.isEmpty());
        return out;
    }
    public Map<String,Object> rows(TenantContext tenant,UUID attachment,int sheet,int offset,int limit){
        if(sheet<1||sheet>10)throw new IllegalArgumentException("工作表序号无效");
        if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("行分页范围无效");
        return transactions.read(tenant,()->{
            var header=jdbc.queryForList("select sheets::text as sheets,row_count,diagnostic from tariff_rate_attachment where space=? and id=?",
                tenant.tenant(),attachment);
            if(header.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            int total=jdbc.queryForObject("""
                select count(*) from tariff_rate_row where space=? and attachment_id=? and sheet_index=?
                """,Integer.class,tenant.tenant(),attachment,sheet);
            var rows=jdbc.queryForList("""
                select row_no,cells::text as cells from tariff_rate_row
                where space=? and attachment_id=? and sheet_index=? order by row_no limit ? offset ?
                """,tenant.tenant(),attachment,sheet,limit,offset);
            var out=new LinkedHashMap<String,Object>();
            out.put("sheets",MAPPER.convertValue(parse(String.valueOf(header.getFirst().get("sheets"))),List.class));
            out.put("diagnostic",header.getFirst().get("diagnostic"));
            out.put("sheet",sheet);out.put("offset",offset);out.put("total",total);
            out.put("rows",rows);
            return out;
        });
    }
    /** Confirms one cell as the source of one fee field; the cell must exist in this attachment. */
    public Map<String,Object> map(TenantContext tenant,UUID attachment,String field,int sheet,int rowNo,int column){
        if(!FIELDS.contains(field))throw new IllegalArgumentException("不支持的费率字段");
        if(sheet<1||sheet>10||rowNo<1||rowNo>1_000_000||column<1||column>32)throw new IllegalArgumentException("所选单元格位置无效");
        return transactions.write(tenant,()->{
            var versions=jdbc.queryForList("""
                select l.version_id,a.diagnostic,v.status,v.terms::text as terms
                from tariff_version_attachment l
                join tariff_rate_attachment a on a.space=l.space and a.id=l.attachment_id
                join tariff_version v on v.space=l.space and v.id=l.version_id
                where l.space=? and l.attachment_id=?
                """,tenant.tenant(),attachment);
            if(versions.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            var version=versions.getFirst();
            if(!Objects.toString(version.get("diagnostic"),"").isEmpty())throw new IllegalArgumentException("该附件未解析成功，不能确认费率，请重新上传");
            if(!EDITABLE.contains(version.get("status")))throw new IllegalArgumentException("合同已发布或撤回，费率映射不可改写");
            var cells=jdbc.queryForList("select cells::text as cells from tariff_rate_row where space=? and attachment_id=? and sheet_index=? and row_no=?",
                tenant.tenant(),attachment,sheet,rowNo);
            if(cells.isEmpty())throw new IllegalArgumentException("所选行不存在，请刷新后重新选择");
            String text=null;
            for(var cell:parse(String.valueOf(cells.getFirst().get("cells")))){
                if(cell.get(0).asInt()==column){text=cell.get(1).asText();break;}
            }
            if(text==null)throw new IllegalArgumentException("所选单元格为空，请重新选择");
            int value;
            // A cell that cannot be read as the chosen fee field names its exact
            // sheet, row and column so the reviewer can correct the source table.
            try{value=interpret(field,text);}
            catch(IllegalArgumentException e){throw new IllegalArgumentException(e.getMessage()+"（第 "+sheet+" 表 第 "+rowNo+" 行第 "+column+" 列）");}
            jdbc.update("""
                insert into tariff_rate_mapping(space,attachment_id,field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by)
                values(?,?,?,?,?,?,?,?,?)
                on conflict(space,attachment_id,field) do update set sheet_index=excluded.sheet_index,row_no=excluded.row_no,
                 col_no=excluded.col_no,raw_text=excluded.raw_text,value_text=excluded.value_text,
                 confirmed_by=excluded.confirmed_by,created_at=now()
                """,tenant.tenant(),attachment,field,sheet,rowNo,column,text.length()>500?text.substring(0,500):text,Integer.toString(value),tenant.actor());
            var terms=ContractTerms.parse(parse(String.valueOf(version.get("terms"))));
            Integer expected=expected(terms,field);
            event(tenant,"TARIFF_RATE_MAPPING",(UUID)version.get("version_id"),
                Map.of("attachment",attachment.toString(),"field",field,"value",value,"row",rowNo,"column",column));
            var out=new LinkedHashMap<String,Object>();
            out.put("field",field);out.put("label",label(field));out.put("raw",text);out.put("value",value);
            out.put("expected",expected);out.put("conflict",expected!=null&&expected!=value);
            return out;
        });
    }
    public void clear(TenantContext tenant,UUID attachment,String field){
        transactions.write(tenant,()->{
            var versions=jdbc.queryForList("""
                select v.status from tariff_version_attachment l
                join tariff_version v on v.space=l.space and v.id=l.version_id
                where l.space=? and l.attachment_id=?
                """,tenant.tenant(),attachment);
            if(versions.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            if(!EDITABLE.contains(versions.getFirst().get("status")))throw new IllegalArgumentException("合同已发布或撤回，费率映射不可改写");
            jdbc.update("delete from tariff_rate_mapping where space=? and attachment_id=? and field=?",tenant.tenant(),attachment,field);
            return null;
        });
    }
    public UUID sourceDocument(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->jdbc.queryForObject("select source_document_id from tariff_rate_attachment where space=? and id=?",
            UUID.class,tenant.tenant(),attachment));
    }
    /**
     * Publish/review guard: when a parsed rate attachment exists, every required
     * payment parameter must be confirmed from exactly one consistent cell.
     */
    public static void requireConsistent(JdbcTemplate jdbc,TenantContext tenant,UUID version,ContractTerms terms){
        int attachments=jdbc.queryForObject("""
            select count(*) from tariff_version_attachment l join tariff_rate_attachment a
             on a.space=l.space and a.id=l.attachment_id
            where l.space=? and l.version_id=? and a.diagnostic=''
            """,Integer.class,tenant.tenant(),version);
        if(attachments==0)return;
        var mappings=jdbc.queryForList("""
            select m.field,m.value_text,m.raw_text from tariff_rate_mapping m
            join tariff_version_attachment l on l.space=m.space and l.attachment_id=m.attachment_id
            join tariff_rate_attachment a on a.space=l.space and a.id=l.attachment_id
            where m.space=? and l.version_id=? and a.diagnostic='' order by m.field,m.attachment_id
            """,tenant.tenant(),version);
        requireConsistent(true,mappings,terms);
    }
    /**
     * Publish/review guard over already-loaded facts: document 已确认存在可用附件，映射为宿主快照。
     */
    public static void requireConsistent(boolean usableAttachment,List<Map<String,Object>> mappings,ContractTerms terms){
        if(!usableAttachment)return;
        var byField=new LinkedHashMap<String,List<Map<String,Object>>>();
        for(var mapping:mappings)byField.computeIfAbsent((String)mapping.get("field"),key->new ArrayList<>()).add(mapping);
        var required=required(terms);
        for(String field:FIELDS){
            var confirmed=byField.get(field);
            if(confirmed==null||confirmed.isEmpty()){
                if(required.contains(field))throw new IllegalArgumentException("请先在费率附件中确认栏目："+label(field)+"，再复核或发布合同");
                continue;
            }
            int value;
            try{value=Integer.parseInt(Objects.toString(confirmed.getFirst().get("value_text"),""));}
            catch(NumberFormatException e){throw new IllegalArgumentException("附件费率无法解释："+label(field)+"，请重新确认该栏目");}
            for(var other:confirmed){
                if(Integer.parseInt(Objects.toString(other.get("value_text"),""))!=value)
                    throw new IllegalArgumentException("不同附件对"+label(field)+"的确认值不一致，请先确认唯一费率来源");
            }
            Integer expected=expected(terms,field);
            if(expected!=null&&expected!=value)
                throw new IllegalArgumentException("附件费率与合同参数冲突："+label(field)+" 附件为 "+Objects.toString(confirmed.getFirst().get("raw_text"),"")+
                    "，合同为 "+display(field,expected)+"，请更正后重新确认");
        }
    }
    public static String display(String field,int value){
        return switch(field){
            case "firstCents","stepCents","remoteFeeCents"->String.format(Locale.ROOT,"%.2f 元",value/100.0);
            case "firstGrams","stepGrams"->value+" 克";
            case "peakBps"->(value/100.0)+"%";
            default->Integer.toString(value);
        };
    }
    public static String reason(String diagnostic){
        return switch(Objects.toString(diagnostic,"")){
            case ""->"";
            case "INCOMPLETE"->"附件写入未完成，请重新上传同一文件。";
            case "FORMULA_CELL"->"工作表含公式单元格，请另存为数值后重新上传。";
            case "MACRO_DOCUMENT"->"工作簿含宏，已拒绝处理；请另存为不含宏的 .xlsx。";
            case "EXTERNAL_LINK"->"工作簿含外部链接，已拒绝处理。";
            case "EMBEDDED_OBJECT"->"工作簿含嵌入对象，已拒绝处理。";
            case "INVALID_ARCHIVE_PATH"->"压缩包路径异常，已拒绝处理。";
            case "ENTRY_LIMIT","COMPRESSION_RATIO","ARCHIVE_LIMIT","RELATION_LIMIT"->"压缩包结构或体积超限，已拒绝处理。";
            case "SHEET_LIMIT"->"工作表数量或名称超过限制（最多10个）。";
            case "ROW_LIMIT"->"有效行数超过10万，请拆分后上传。";
            case "COLUMN_LIMIT"->"列数超过32列，请整理费率表后上传。";
            case "CELL_LIMIT","TEXT_LIMIT"->"单元格或文字总量超限，请精简。";
            case "EMPTY_DOCUMENT"->"工作簿没有可读取的数值或文字。";
            case "FILE_LIMIT"->"文件超过20 MiB处理上限。";
            case "TIME_LIMIT","WORKER_FAILED"->"处理超时或本地受限进程异常，请重试。";
            case "INVALID_OR_UNSUPPORTED_XLSX"->"不是有效的 XLSX 工作簿，请另存为 .xlsx 后上传。";
            default->"请检查文件是否损坏，或重新导出后上传。";
        };
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
