package com.example.freightaudit;

import static com.example.freightaudit.Json.*;
import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.ingestion.BillStatementImportService;
import com.example.freightaudit.ingestion.BillStatementParser;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.BillCandidateRepository;
import com.example.freightaudit.reconciliation.ParcelRating;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * R4-06-03: evaluates the frozen 40-document holdout declared in
 * fixtures/r4/documents-v2/manifest.json. File/structured mapping, local OCR,
 * DOCX embedded images and deterministic rules are measured separately; LIVE model
 * candidates are reported as not executed because no model budget was authorized.
 */
@EnabledIfSystemProperty(named="audit.holdout",matches="true")
class HoldoutDocumentEvalTest {
    static final Path ROOT=Path.of("fixtures/r4/documents-v2");

    record Doc(String name,String type,String format,String family,boolean needsOcr,JsonNode truth){}
    record Check(String field,String expected,boolean matched){}
    record ParsedText(String status,String reason,String text){}

    @Test void frozenHoldoutLayers() throws Exception {
        String stamp=DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(java.time.LocalDateTime.now());
        Path output=Path.of("reports/r4/R4-06-03",stamp);Files.createDirectories(output.resolve("texts"));
        byte[] manifestBytes=Files.readAllBytes(ROOT.resolve("manifest.json"));
        var manifest=Json.parse(new String(manifestBytes,java.nio.charset.StandardCharsets.UTF_8));
        var parser=new DocumentParser();
        var docs=new ArrayList<Doc>();
        for(var entry:manifest.path("documents")){
            if(!"holdout".equals(s(entry,"split")))continue;
            docs.add(new Doc(s(entry,"file"),s(entry,"type"),s(entry,"format"),s(entry,"templateFamily"),
                entry.path("needsOcr").asBoolean(),Json.parse(Files.readString(ROOT.resolve(s(entry,"truth"))))));
        }
        assertEquals(40,docs.size(),"冻结留出集必须为40份");
        var structured=new ArrayList<Map<String,Object>>();
        var ocr=new ArrayList<Map<String,Object>>();
        var docxEmbedded=new ArrayList<Map<String,Object>>();
        var rules=new ArrayList<Map<String,Object>>();
        var live=new ArrayList<Map<String,Object>>();
        long started=System.nanoTime();
        for(var doc:docs){
            Path file=ROOT.resolve(doc.name());
            String name=file.getFileName().toString();
            var row=new LinkedHashMap<String,Object>();
            row.put("file",doc.name());row.put("type",doc.type());row.put("format",doc.format());
            row.put("templateFamily",doc.family());
            List<Check> checks;
            String text="";
            try{
                if(doc.type().equals("INVOICE")&&(doc.format().equals("CSV")||doc.format().equals("XLSX"))){
                    BillStatementParser.Parsed parsed;
                    if(doc.format().equals("CSV")){
                        try(InputStream input=Files.newInputStream(file)){parsed=BillStatementParser.parseCsv(input,Files.size(file));}
                    }else parsed=BillStatementParser.parseXlsx(parser,Files.readAllBytes(file));
                    var lines=BillStatementImportService.mapped(parsed);
                    text=describe(parsed,lines);
                    checks=exactInvoice(parsed,lines,doc.truth());
                }else{
                    var parsed=parse(parser,doc,Files.readAllBytes(file));
                    if(!"READY".equals(parsed.status()))throw new IllegalStateException(parsed.status()+":"+parsed.reason());
                    text=parsed.text();
                    checks=doc.type().equals("CONTRACT")?contractChecks(text,doc.truth(),doc.needsOcr())
                        :invoiceChecks(text,doc.truth(),doc.needsOcr());
                    Files.writeString(output.resolve("texts").resolve(name+".txt"),text);
                }
            }catch(Exception failure){
                row.put("error",failure.getClass().getSimpleName()+":"+failure.getMessage());
                checks=List.of(new Check("parse",Objects.toString(failure.getMessage(),"失败"),false));
            }
            long matched=checks.stream().filter(Check::matched).count();
            row.put("checks",checks.stream().map(c->Map.of("field",c.field(),"expected",c.expected(),"matched",c.matched())).toList());
            row.put("fields",checks.size());row.put("matched",matched);
            row.put("textLength",text.length());
            row.put("allFields",matched==checks.size()&&!checks.isEmpty());
            boolean sheet=doc.type().equals("INVOICE")&&(doc.format().equals("CSV")||doc.format().equals("XLSX"));
            if(sheet){
                structured.add(row);
            }else if(doc.needsOcr()){
                row.put("identityVerbatim",identityVerbatim(text,doc.type().equals("CONTRACT")
                    ?s(doc.truth().path("fields"),"contract"):s(doc.truth().path("fields"),"statementId")));
                ocr.add(row);
            }else{
                structured.add(row);
                if(doc.type().equals("CONTRACT")&&doc.format().equals("DOCX")){
                    var embedded=new ArrayList<Map<String,Object>>();
                    for(String field:List.of("firstGrams","firstCents","stepGrams","stepCents"))
                        embedded.add(Map.of("field",field,"expected",String.valueOf(d(doc.truth().path("fields"),field)),
                            "matched",contains(text,String.valueOf(d(doc.truth().path("fields"),field)))));
                    var embeddedRow=new LinkedHashMap<String,Object>();
                    embeddedRow.put("file",doc.name());embeddedRow.put("checks",embedded);
                    embeddedRow.put("matched",embedded.stream().filter(m->Boolean.TRUE.equals(m.get("matched"))).count());
                    embeddedRow.put("fields",embedded.size());
                    docxEmbedded.add(embeddedRow);
                }
            }
            var rule=new LinkedHashMap<String,Object>();
            rule.put("file",doc.name());rule.put("type",doc.type());
            try{rule.putAll(doc.type().equals("CONTRACT")?contractRule(doc.truth()):invoiceRule(doc.truth()));}
            catch(RuntimeException failure){rule.put("passed",false);rule.put("error",failure.getMessage());}
            rules.add(rule);
            if(!sheet)live.add(new LinkedHashMap<>(Map.of("file",doc.name(),"format",doc.format(),"type",doc.type(),
                "executed",false,"reason","未提供模型预算与授权（AUDIT_LIVE_AUTHORIZED/DEEPSEEK_API_KEY），LIVE 候选未执行")));
        }
        long structuredFields=structured.stream().mapToLong(r->((Number)r.get("fields")).longValue()).sum();
        long structuredMatched=structured.stream().mapToLong(r->((Number)r.get("matched")).longValue()).sum();
        long structuredDocs=structured.stream().filter(r->Boolean.TRUE.equals(r.get("allFields"))).count();
        long ocrFields=ocr.stream().mapToLong(r->((Number)r.get("fields")).longValue()).sum();
        long ocrMatched=ocr.stream().mapToLong(r->((Number)r.get("matched")).longValue()).sum();
        long ocrDocs=ocr.stream().filter(r->Boolean.TRUE.equals(r.get("allFields"))).count();
        long ocrIdentity=ocr.stream().filter(r->Boolean.TRUE.equals(r.get("identityVerbatim"))).count();
        long ocrStructured=ocr.stream().filter(r->r.get("error")==null&&((Number)r.get("textLength")).longValue()>0).count();
        long keyFields=0,keyMatched=0;
        for(var row:ocr){
            for(var check:(List<Map<String,Object>>)row.get("checks")){
                String field=String.valueOf(check.get("field"));
                if(keyToken(field)){keyFields++;if(Boolean.TRUE.equals(check.get("matched")))keyMatched++;}
            }
        }
        long embeddedFields=docxEmbedded.stream().mapToLong(r->((Number)r.get("fields")).longValue()).sum();
        long embeddedMatched=docxEmbedded.stream().mapToLong(r->((Number)r.get("matched")).longValue()).sum();
        long rulePassed=rules.stream().filter(r->Boolean.TRUE.equals(r.get("passed"))).count();
        var report=new LinkedHashMap<String,Object>();
        report.put("task","R4-06-03");
        report.put("generatedAt",java.time.OffsetDateTime.now().toString());
        report.put("manifestSha256",sha256(manifestBytes));
        report.put("environment",Map.of("os",System.getProperty("os.name"),"java",System.getProperty("java.version"),
            "processors",Runtime.getRuntime().availableProcessors(),"maxHeapBytes",Runtime.getRuntime().maxMemory()));
        report.put("elapsedMillis",(System.nanoTime()-started)/1_000_000);
        report.put("normalization",List.of("ASCII letter case and whitespace/thousands separators normalized",
            "integer tokens matched with digit boundaries","printed cents compared as 元 with two decimals",
            "peak basis points compared as printed percent when the template prints a percentage",
            "语义枚举字段（remoteCondition/peakBase/peakBillingMode/rounding）只在LIVE提取与人工复核层核对，文本层不要求字面出现",
            "period columns absent from the CSV/XLSX statement template are declared N/A, not defaulted"));
        report.put("structured",Map.of("documents",structured.size(),"documentsPassed",structuredDocs,
            "fields",structuredFields,"matched",structuredMatched,"target","CSV/XLSX逐字段金额100%一致",
            "passed",structuredMatched==structuredFields));
        var ocrSummary=new LinkedHashMap<String,Object>();
        ocrSummary.put("documents",ocr.size());ocrSummary.put("structuredSuccess",ocrStructured);
        ocrSummary.put("documentsPassed",ocrDocs);ocrSummary.put("fields",ocrFields);ocrSummary.put("matched",ocrMatched);
        ocrSummary.put("keyAmountUnitFields",keyFields);ocrSummary.put("keyAmountUnitMatched",keyMatched);
        ocrSummary.put("tokenPrecision",keyFields==0?null:(double)keyMatched/keyFields);
        ocrSummary.put("identityVerbatim",ocrIdentity);
        ocrSummary.put("target","结构/内容成功率≥95%（15份至少15份）、关键金额与单位token≥99%");
        ocrSummary.put("characterErrorRate","未计算：冻结真值为字段级而非全文字级，保留字段级一致与整份全字段通过率");
        ocrSummary.put("thresholdMet",ocrStructured==ocr.size()&&keyMatched==keyFields);
        report.put("ocr",ocrSummary);
        report.put("docxEmbedded",Map.of("documents",docxEmbedded.size(),"fields",embeddedFields,"matched",embeddedMatched,
            "details",docxEmbedded,"note","DOCX嵌图OCR另列，不计入15份OCR分母"));
        report.put("rules",Map.of("documents",rules.size(),"passed",rulePassed,"details",rules,
            "target","冻结真值确定性计算100%一致（不计入模型成绩）","thresholdMet",rulePassed==rules.size()));
        report.put("live",Map.of("executed",false,"documents",live.size(),
            "reason","本轮未获模型预算授权；LIVE 候选未执行，不以离线结果冒充模型准确率","documentsDetail",live));
        report.put("structuredDocuments",structured);
        report.put("ocrDocuments",ocr);
        Files.writeString(output.resolve("holdout.json"),Json.write(report));
        Files.writeString(Path.of("reports/r4/R4-06-03","latest.txt"),stamp);
        System.out.println("R4-06-03 holdout -> "+output.resolve("holdout.json"));
        System.out.println("structured "+structuredMatched+"/"+structuredFields+" docs "+structuredDocs+"/"+structured.size());
        System.out.println("ocr "+ocrMatched+"/"+ocrFields+" docs "+ocrDocs+"/"+ocr.size()+" identity "+ocrIdentity
            +" key "+keyMatched+"/"+keyFields);
        System.out.println("docxEmbedded "+embeddedMatched+"/"+embeddedFields+" rules "+rulePassed+"/"+rules.size());
        // Structured mapping and deterministic rules are hard gates; OCR results are recorded verbatim.
        assertEquals(structuredFields,structuredMatched,"CSV/XLSX 与结构化文本必须逐字段一致");
        assertEquals(rules.size(),rulePassed,"冻结真值的确定性计算必须全部一致");
    }

    /* ---------- parsing ---------- */

    static ParsedText parse(DocumentParser parser,Doc doc,byte[] bytes)throws Exception{
        if(doc.format().equals("DOCX")){
            try(var parsed=parser.parseDocx(bytes,null)){return new ParsedText(parsed.status,parsed.reason,parsed.text());}
        }
        if(doc.format().startsWith("PDF")){
            try(var parsed=parser.parse(bytes,null)){return new ParsedText(parsed.status,parsed.reason,parsed.text());}
        }
        try(var parsed=parser.parseImages(1,dir->Files.write(dir.resolve("input-001.png"),bytes),null)){
            return new ParsedText(parsed.status,parsed.reason,parsed.text());
        }
    }
    static String describe(BillStatementParser.Parsed parsed,List<BillCandidateRepository.Line> lines){
        var text=new StringBuilder("statement=").append(parsed.statement()).append('\n');
        for(var line:lines)text.append(line.number()).append('|').append(line.externalLineId()).append('|')
            .append(line.trackingNormalized()).append('|').append(line.fee()).append('|').append(line.kind())
            .append('|').append(line.reference()).append('|').append(line.grams()).append('|')
            .append(line.amountCents()).append('\n');
        return text.toString();
    }

    /* ---------- field checks ---------- */

    static List<Check> contractChecks(String text,JsonNode truth,boolean ocr){
        var fields=truth.path("fields");var checks=new ArrayList<Check>();
        for(String field:List.of("carrier","contract","route","service","currency","from","through"))
            checks.add(new Check(field,s(fields,field),contains(text,s(fields,field))));
        for(String field:List.of("firstGrams","stepGrams","divisor"))
            checks.add(new Check(field,String.valueOf(d(fields,field)),contains(text,String.valueOf(d(fields,field)))));
        for(String field:List.of("firstCents","stepCents","remoteFeeCents"))
            checks.add(new Check(field,String.valueOf(d(fields,field)),
                contains(text,String.valueOf(d(fields,field)))||contains(text,yuan(d(fields,field)))));
        checks.add(new Check("peakBps",String.valueOf(d(fields,"peakBps")),
            contains(text,String.valueOf(d(fields,"peakBps")))||contains(text,percent(d(fields,"peakBps")))));
        checks.add(new Check("handCheckExpectedCents",yuan(d(fields,"handCheckExpectedCents")),
            contains(text,yuan(d(fields,"handCheckExpectedCents")))));
        if(ocr)checks.add(new Check("contractIdentity",s(fields,"contract"),identityVerbatim(text,s(fields,"contract"))));
        return checks;
    }
    static List<Check> invoiceChecks(String text,JsonNode truth,boolean ocr){
        var fields=truth.path("fields");var checks=new ArrayList<Check>();
        checks.add(new Check("statementId",s(fields,"statementId"),contains(text,s(fields,"statementId"))));
        checks.add(new Check("periodFrom",s(fields,"periodFrom"),contains(text,s(fields,"periodFrom"))));
        checks.add(new Check("periodThrough",s(fields,"periodThrough"),contains(text,s(fields,"periodThrough"))));
        checks.add(new Check("currency",s(fields,"currency"),contains(text,s(fields,"currency"))));
        checks.add(new Check("trackingId",s(fields,"trackingId"),contains(text,s(fields,"trackingId"))));
        checks.add(new Check("ticketNetCents",yuan(d(fields,"ticketNetCents")),contains(text,yuan(d(fields,"ticketNetCents")))));
        for(var line:fields.path("lines")){
            String code=s(line,"chargeCode"),id=s(line,"lineId");
            checks.add(new Check("line:"+id+":lineId",id,contains(text,id)));
            checks.add(new Check("line:"+id+":amount",yuan(d(line,"amountCents")),contains(text,yuan(d(line,"amountCents")))));
            if(code.startsWith("SUPPLEMENT"))checks.add(new Check("line:"+id+":kind","SUPPLEMENT",contains(text,"SUPPLEMENT")));
            if(code.startsWith("CREDIT"))checks.add(new Check("line:"+id+":kind","CREDIT",contains(text,"CREDIT")));
            if(code.contains(":"))checks.add(new Check("line:"+id+":reference",code.substring(code.indexOf(':')+1),
                contains(text,code.substring(code.indexOf(':')+1))));
        }
        if(ocr){
            checks.add(new Check("statementIdentity",s(fields,"statementId"),identityVerbatim(text,s(fields,"statementId"))));
            checks.add(new Check("trackingIdentity",s(fields,"trackingId"),identityVerbatim(text,s(fields,"trackingId"))));
        }
        return checks;
    }
    static List<Check> exactInvoice(BillStatementParser.Parsed parsed,List<BillCandidateRepository.Line> lines,JsonNode truth){
        var fields=truth.path("fields");var checks=new ArrayList<Check>();
        checks.add(new Check("statementId",s(fields,"statementId"),s(fields,"statementId").equals(parsed.statement())));
        checks.add(new Check("currency",s(fields,"currency"),s(fields,"currency").equals(parsed.currency())));
        checks.add(new Check("trackingId",s(fields,"trackingId"),
            !lines.isEmpty()&&s(fields,"trackingId").equals(lines.getFirst().trackingNormalized())));
        checks.add(new Check("lineCount",String.valueOf(d(fields,"lineCount")),
            d(fields,"lineCount")==parsed.lineCount()));
        int net=lines.stream().mapToInt(BillCandidateRepository.Line::amountCents).sum();
        checks.add(new Check("ticketNetCents",String.valueOf(d(fields,"ticketNetCents")),
            d(fields,"ticketNetCents")==net));
        for(var line:fields.path("lines")){
            String code=s(line,"chargeCode"),id=s(line,"lineId");
            var mapped=lines.stream().filter(l->l.externalLineId().equals(id)).findFirst();
            boolean kindOk=mapped.isPresent()&&(code.startsWith("BASE")?mapped.get().kind().equals("ORIGINAL")
                :code.startsWith("SUPPLEMENT")?mapped.get().kind().equals("SUPPLEMENT")&&code.endsWith(":"+mapped.get().reference())
                :mapped.get().kind().equals("CREDIT")&&code.endsWith(":"+mapped.get().reference()));
            checks.add(new Check("line:"+id+":chargeCode",code,kindOk));
            checks.add(new Check("line:"+id+":amountCents",String.valueOf(d(line,"amountCents")),
                mapped.isPresent()&&mapped.get().amountCents()==d(line,"amountCents")));
            if(line.has("reportedGrams"))checks.add(new Check("line:"+id+":reportedGrams",
                String.valueOf(d(line,"reportedGrams")),mapped.isPresent()&&mapped.get().grams()==d(line,"reportedGrams")));
        }
        return checks;
    }

    /* ---------- deterministic rules ---------- */

    static Map<String,Object> contractRule(JsonNode truth){
        var fields=truth.path("fields");
        var terms=new ContractTerms(s(fields,"carrier"),s(fields,"contract"),s(fields,"route"),s(fields,"service"),
            s(fields,"currency"),LocalDate.parse(s(fields,"from")),LocalDate.parse(s(fields,"through")),
            d(fields,"divisor"),ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            d(fields,"firstGrams"),d(fields,"stepGrams"),d(fields,"firstCents"),d(fields,"stepCents"),
            d(fields,"remoteFeeCents")>0,s(fields,"remoteCondition"),d(fields,"remoteFeeCents"),
            d(fields,"peakBps"),s(fields,"peakBase"),s(fields,"peakBillingMode"),s(fields,"rounding"),null);
        var rating=ParcelRating.rate(terms,new ParcelRating.Facts(BigDecimal.valueOf(620),BigDecimal.valueOf(30),
            BigDecimal.valueOf(20),BigDecimal.valueOf(10),true,false));
        boolean passed=rating.weightBaseCents()+rating.peakCents()==d(fields,"handCheckExpectedCents")
            &&d(fields,"handCheckBilledCents")-d(fields,"handCheckExpectedCents")==d(fields,"handCheckDifferenceCents");
        return Map.of("passed",passed,"computedCents",rating.weightBaseCents()+rating.peakCents(),
            "expectedCents",d(fields,"handCheckExpectedCents"),"billedCents",d(fields,"handCheckBilledCents"),
            "differenceCents",d(fields,"handCheckDifferenceCents"),
            "basis","620g, 30x20x10cm 按合同体积除数折算为 1200g；手算行比较计入旺季的重量基础费小计，偏远费另列");
    }
    static Map<String,Object> invoiceRule(JsonNode truth){
        var fields=truth.path("fields");
        int sum=0,count=0;
        for(var line:fields.path("lines")){sum+=d(line,"amountCents");count++;}
        boolean passed=sum==d(fields,"ticketNetCents")&&count==d(fields,"lineCount");
        return Map.of("passed",passed,"sumCents",sum,"ticketNetCents",d(fields,"ticketNetCents"),
            "lineCount",count,"declaredLineCount",d(fields,"lineCount"));
    }

    /* ---------- token matching ---------- */

    static boolean contains(String text,String token){
        String needle=norm(token);
        if(needle.isEmpty())return false;
        for(String line:text.split("\\R")){
            String hay=norm(line);
            int at=hay.indexOf(needle);
            while(at>=0){
                int end=at+needle.length();
                boolean beforeOk=at==0||!Character.isDigit(hay.charAt(at-1))||!Character.isDigit(needle.charAt(0));
                boolean afterOk=end>=hay.length()||!Character.isDigit(hay.charAt(end))||!Character.isDigit(needle.charAt(needle.length()-1));
                if(beforeOk&&afterOk)return true;
                at=hay.indexOf(needle,at+1);
            }
        }
        return false;
    }
    static boolean identityVerbatim(String text,String token){
        String needle=norm(token);
        for(String line:text.split("\\R")){
            String hay=norm(line);
            int at=hay.indexOf(needle);
            while(at>=0){
                int end=at+needle.length();
                boolean before=at==0||!Character.isLetterOrDigit(hay.charAt(at-1));
                boolean after=end>=hay.length()||!Character.isLetterOrDigit(hay.charAt(end));
                if(before&&after)return true;
                at=hay.indexOf(needle,at+1);
            }
        }
        return false;
    }
    static String norm(String value){
        return Objects.toString(value,"").toLowerCase(Locale.ROOT).replaceAll("[\\s,\\u00a0]","");
    }
    static String yuan(int cents){return BigDecimal.valueOf(cents).movePointLeft(2).setScale(2).toPlainString();}
    static String percent(int bps){return BigDecimal.valueOf(bps).movePointLeft(2).setScale(2).toPlainString()+"%";}
    static boolean keyToken(String field){
        return field.equals("divisor")||field.equals("peakBps")||field.contains("Cents")||field.contains("cents")
            ||field.contains("amount")||field.contains("Grams")||field.contains("grams");
    }
    static int d(JsonNode node,String field){return node.path(field).asInt();}
    static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
