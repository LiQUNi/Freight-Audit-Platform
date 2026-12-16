package com.example.freightaudit.ingestion;

import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.TrackingId;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.commons.csv.*;

/**
 * D12: a provider statement delivered as CSV/XLSX carries one row per shipment with
 * a base line plus an optional supplement and an optional credit. The file is parsed
 * deterministically; every value stays an integer cent amount and no default is
 * invented. Columns that the template does not print (for example a billing period)
 * are never guessed.
 */
public final class BillStatementParser {
    public static final List<String> HEADER=List.of("bill","tracking","base_line","base_cents","supp_line",
        "supp_cents","supp_ref","credit_line","credit_cents","credit_ref","currency","weight_g");
    public static final String TEMPLATE=String.join(",",HEADER);
    public static final int MAX_ROWS=2000, MAX_LINES=200, MAX_CENTS=100_000_000, MAX_GRAMS=10_000_000;

    public record Row(int number,String statement,String trackingRaw,String trackingNormalized,
            String baseLine,int baseCents,String suppLine,Integer suppCents,String suppRef,
            String creditLine,Integer creditCents,String creditRef,String currency,int grams){}
    public record Parsed(String statement,String currency,List<Row> rows){
        public int lineCount(){return rows.size()*3-(int)rows.stream().filter(row->row.suppLine().isEmpty()).count()
            -(int)rows.stream().filter(row->row.creditLine().isEmpty()).count();}
    }

    private BillStatementParser(){}

    public static Parsed parseCsv(InputStream input,long size){
        if(size<=0)throw new IllegalArgumentException("账单表为空");
        try(var parser=CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setTrim(false)
                .get().parse(skipBom(new InputStreamReader(input,StandardCharsets.UTF_8)))){
            if(!parser.getHeaderNames().equals(HEADER))
                throw new IllegalArgumentException("账单表表头不正确，请使用模板："+TEMPLATE);
            var rows=new ArrayList<Row>();
            String statement=null,currency=null;
            var lineIds=new HashSet<String>();
            for(var record:parser){
                if(!record.isConsistent())throw new IllegalArgumentException("账单表第 "+(record.getRecordNumber()+1)+" 行列数不匹配");
                int number=(int)record.getRecordNumber()+1;
                var row=row(number,values(record));
                if(statement==null){statement=row.statement();currency=currency(row);}
                else{
                    if(!statement.equals(row.statement()))
                        throw new IllegalArgumentException("一个账单表只能包含同一账单号，第 "+number+" 行出现 "+row.statement());
                    if(!currency.equals(currency(row)))
                        throw new IllegalArgumentException("账单表第 "+number+" 行币种与首行不一致");
                }
                lineIds(row,lineIds);
                rows.add(row);
                if(rows.size()>MAX_ROWS)throw new IllegalArgumentException("账单表最多 "+MAX_ROWS+" 行，请拆分后上传");
            }
            if(rows.isEmpty())throw new IllegalArgumentException("账单表没有数据行");
            return new Parsed(statement,currency,List.copyOf(rows));
        }catch(IOException e){throw new IllegalArgumentException("无法读取账单表，请检查文件格式");}
    }

    public static Parsed parseXlsx(DocumentParser parser,byte[] bytes){
        try(var parsed=parser.parseXlsx(bytes,null)){
            if(!"READY".equals(parsed.status))
                throw new IllegalArgumentException("账单表解析失败："+reason(parsed.reason));
            int[] sheet=new int[1];
            try{
                parsed.forEachRow((index,row,cells)->{
                    if(sheet[0]==0&&row==1&&headerMatches(cells))sheet[0]=index;
                });
                if(sheet[0]==0)throw new IllegalArgumentException("未找到账单表表头，请使用模板："+TEMPLATE);
                var rows=new ArrayList<Row>();
                String[] statement={null},currency={null};
                var lineIds=new HashSet<String>();
                parsed.forEachRow((index,row,cells)->{
                    if(index!=sheet[0]||row==1)return;
                    var row_=row(row,cellsOf(cells));
                    if(statement[0]==null){statement[0]=row_.statement();currency[0]=currency(row_);}
                    else{
                        if(!statement[0].equals(row_.statement()))
                            throw new IllegalArgumentException("一个账单表只能包含同一账单号，第 "+row+" 行出现 "+row_.statement());
                        if(!currency[0].equals(currency(row_)))
                            throw new IllegalArgumentException("账单表第 "+row+" 行币种与首行不一致");
                    }
                    lineIds(row_,lineIds);
                    rows.add(row_);
                    if(rows.size()>MAX_ROWS)throw new IllegalArgumentException("账单表最多 "+MAX_ROWS+" 行，请拆分后上传");
                });
                if(rows.isEmpty())throw new IllegalArgumentException("账单表没有数据行");
                return new Parsed(statement[0],currency[0],List.copyOf(rows));
            }catch(IOException e){throw new IllegalArgumentException("无法读取账单表，请检查文件格式");}
        }catch(IOException e){throw new IllegalArgumentException("无法读取账单表，请检查文件格式");}
    }

    private static List<String> values(CSVRecord record){
        var cells=new ArrayList<String>(HEADER.size());
        for(int i=0;i<HEADER.size();i++)cells.add(record.get(i));
        return cells;
    }
    private static List<String> cellsOf(List<DocumentParser.ParsedCell> cells){
        var values=new ArrayList<String>(Collections.nCopies(HEADER.size(),""));
        for(var cell:cells){
            if(cell.column()>HEADER.size())throw new IllegalArgumentException("账单表存在模板之外的列");
            values.set(cell.column()-1,cell.text());
        }
        return values;
    }
    private static boolean headerMatches(List<DocumentParser.ParsedCell> cells){
        if(cells.size()!=HEADER.size())return false;
        for(int i=0;i<HEADER.size();i++){
            var cell=cells.get(i);
            if(cell.column()!=i+1||!HEADER.get(i).equals(cell.text()))return false;
        }
        return true;
    }
    private static String currency(Row row){return row.currency();}
    private static Row row(int number,List<String> cells){
        if(cells.size()!=HEADER.size())throw new IllegalArgumentException("账单表第 "+number+" 行列数不匹配");
        try{
            String statement=text(cells.get(0)),raw=text(cells.get(1));
            String normalized=TrackingId.normalize(raw);
            if(normalized.isEmpty())throw new IllegalArgumentException("运单号为空或格式无效");
            if(raw.length()>120||normalized.length()>80)throw new IllegalArgumentException("运单号过长");
            String baseLine=text(cells.get(2));
            int baseCents=cents(cells.get(3),"基础费（分）");
            String suppLine=text(cells.get(4)),suppCentsRaw=text(cells.get(5)),suppRef=text(cells.get(6));
            String creditLine=text(cells.get(7)),creditCentsRaw=text(cells.get(8)),creditRef=text(cells.get(9));
            String currency=text(cells.get(10)),gramsRaw=text(cells.get(11));
            if(statement.isEmpty()||statement.length()>80)throw new IllegalArgumentException("账单号为空或过长");
            if(baseLine.isEmpty()||baseLine.length()>160)throw new IllegalArgumentException("基础费行号为空或过长");
            if(baseCents<0)throw new IllegalArgumentException("基础费金额不能为负，冲销请填写 credit 列");
            if(currency.isEmpty()||!currency.equals("CNY"))
                throw new IllegalArgumentException("当前仅支持人民币（CNY）账单，实际为 "+(currency.isEmpty()?"空":currency));
            int grams=integer(gramsRaw,"计费克");
            if(grams<0||grams>MAX_GRAMS)throw new IllegalArgumentException("计费克必须为 0 至 1000 万的整数");
            Integer suppCents=null,creditCents=null;
            if(!suppLine.isEmpty()){
                if(suppLine.length()>160)throw new IllegalArgumentException("补收行号过长");
                suppCents=integer(suppCentsRaw,"补收金额（分）");
                if(suppCents<=0)throw new IllegalArgumentException("补收金额请填写正数");
                if(Math.abs((long)suppCents)>MAX_CENTS)throw new IllegalArgumentException("补收金额不能超过一百万");
                if(suppRef.isEmpty()||suppRef.length()>160)throw new IllegalArgumentException("补收需写明原账单行号");
            }else if(!suppCentsRaw.isEmpty()||!suppRef.isEmpty())
                throw new IllegalArgumentException("补收行号为空时不能填写补收金额或引用");
            if(!creditLine.isEmpty()){
                if(creditLine.length()>160)throw new IllegalArgumentException("冲销行号过长");
                creditCents=integer(creditCentsRaw,"冲销金额（分）");
                if(creditCents>=0)throw new IllegalArgumentException("冲销金额请填写负数");
                if(Math.abs((long)creditCents)>MAX_CENTS)throw new IllegalArgumentException("冲销金额不能超过一百万");
                if(creditRef.isEmpty()||creditRef.length()>160)throw new IllegalArgumentException("冲销需写明原账单行号");
            }else if(!creditCentsRaw.isEmpty()||!creditRef.isEmpty())
                throw new IllegalArgumentException("冲销行号为空时不能填写冲销金额或引用");
            return new Row(number,statement,raw,normalized,baseLine,baseCents,suppLine,suppCents,suppRef,
                creditLine,creditCents,creditRef,currency,grams);
        }catch(IllegalArgumentException e){throw new IllegalArgumentException("账单表第 "+number+" 行 · "+e.getMessage());}
    }
    private static void lineIds(Row row,Set<String> seen){
        for(String id:new String[]{row.baseLine(),row.suppLine(),row.creditLine()})
            if(!id.isEmpty()&&!seen.add(id))
                throw new IllegalArgumentException("账单表第 "+row.number()+" 行 · 行号 "+id+" 重复，同一账单内行号必须唯一");
    }
    private static String text(String value){return value==null?"":value.strip();}
    private static int cents(String value,String label){
        int number=integer(value,label);
        if(Math.abs((long)number)>MAX_CENTS)throw new IllegalArgumentException(label+"不能超过一百万");
        return number;
    }
    private static int integer(String value,String label){
        try{return Integer.parseInt(text(value));}
        catch(NumberFormatException e){throw new IllegalArgumentException(label+"必须为整数");}
    }
    private static Reader skipBom(Reader reader)throws IOException{
        var push=new PushbackReader(reader,1);
        int first=push.read();
        if(first!=-1&&first!='\uFEFF')push.unread(first);
        return push;
    }
    private static String reason(String reason){
        return switch(Objects.toString(reason,"")){
            case "FILE_LIMIT"->"文件超过 20 MiB";
            case "SHEET_LIMIT"->"工作表数量或名称超限";
            case "ROW_LIMIT"->"行数超过 10 万，请拆分";
            case "COLUMN_LIMIT"->"列数超过模板";
            case "FORMULA_CELL"->"单元格包含公式，请粘贴为值";
            case "MACRO_DOCUMENT"->"工作簿含宏，已拒绝";
            case "EXTERNAL_LINK"->"工作簿含外部链接，已拒绝";
            case "EMBEDDED_OBJECT"->"工作簿含嵌入对象，已拒绝";
            case "INVALID_ARCHIVE_PATH"->"工作簿压缩包路径异常，已拒绝";
            case "COMPRESSION_RATIO","ARCHIVE_LIMIT","ENTRY_LIMIT"->"工作簿结构或体积超限";
            default->"请使用 CSV 或标准 XLSX 模板";
        };
    }
}
