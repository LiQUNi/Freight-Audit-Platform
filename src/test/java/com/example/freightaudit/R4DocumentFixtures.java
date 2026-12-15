package com.example.freightaudit;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.math.BigInteger;
import java.util.*;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.rendering.*;
import org.apache.poi.xwpf.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.util.Units;

/** Original synthetic templates and hand-specified truth, independent of pricing engines.
 * Run once; a frozen manifest can never be overwritten by this generator. */
public class R4DocumentFixtures {
    private static final Path ROOT=Path.of("fixtures/r4/documents-v2");
    private static final Path FONT=Path.of("tools/fonts/NotoSansSC.ttf");
    private static final List<Object> manifest=new ArrayList<>();
    public static void main(String[] args) throws Exception {
        if(Files.exists(ROOT.resolve("manifest.json")))throw new IllegalStateException("已冻结，不覆盖；需要新集合时使用新的版本目录");
        if(!Files.exists(FONT))throw new IllegalStateException("缺少已固定SHA的合成单据字体");
        for(String split:List.of("development","holdout")){
            int variants=split.equals("holdout")?5:3;
            for(String type:List.of("CONTRACT","INVOICE"))for(String format:type.equals("CONTRACT")?List.of("PDF_TEXT","PDF_SCAN","IMAGE","DOCX"):List.of("CSV","XLSX","PDF_TEXT","PDF_SCAN_IMAGE")){
                for(int i=0;i<variants;i++)generate(split,type,format,i);
            }
        }
        Files.writeString(ROOT.resolve("manifest.json"),Json.write(Map.of(
            "version","r4-documents-2","author","same project developer; original synthetic templates, no independent customer or human validation",
            "truthMethod","explicit source values and hand arithmetic; never calls production pricing/extraction engines",
            "normalization",List.of("whitespace and ASCII letter case for codes","ISO dates","exact numeric decimal values with declared cents/yuan conversion","Chinese/English unit names mapped explicitly, no approximate money matching"),
            "holdoutPolicy","files frozen before document parser implementation; first holdout use must be recorded; viewed failures remain in original denominator",
            "documents",manifest)),StandardCharsets.UTF_8);
        System.out.println(ROOT+" : "+manifest.size()+" primary documents frozen");
    }
    private static void generate(String split,String type,String format,int index) throws Exception {
        boolean held=split.equals("holdout");int style=(held?4:0)+index%4;
        String actual=format.equals("PDF_SCAN_IMAGE")?(index<2?"PDF_SCAN":index<4?"PNG":"JPEG"):format.equals("IMAGE")?(index%2==0?"PNG":"JPEG"):format;
        String name=type.toLowerCase(Locale.ROOT)+"-"+format.toLowerCase(Locale.ROOT)+"-"+index;
        String ext=switch(actual){case "CSV"->"csv";case "XLSX"->"xlsx";case "DOCX"->"docx";case "PNG"->"png";case "JPEG"->"jpg";default->"pdf";};
        Path input=ROOT.resolve(split+"/inputs/"+name+"."+ext),truth=ROOT.resolve(split+"/truth/"+name+".json");
        Files.createDirectories(input.getParent());Files.createDirectories(truth.getParent());
        String suffix=(held?"H":"D")+"-"+format+"-"+index;
        var fields=new LinkedHashMap<String,Object>();List<String> body=new ArrayList<>();
        if(type.equals("CONTRACT")){
            fields.put("carrier","R4-POST");fields.put("contract","AGREEMENT-"+suffix);fields.put("route","CN-US");fields.put("service","STANDARD_PARCEL");
            fields.put("currency","CNY");fields.put("from","2026-10-01");fields.put("through","2026-12-31");
            fields.put("firstGrams",500);fields.put("stepGrams",100);fields.put("firstCents",2800+index*100);fields.put("stepCents",400+index*50);
            fields.put("divisor",5000);fields.put("remoteFeeCents",1200+index*100);fields.put("remoteCondition","CONFIRMED_REMOTE");
            fields.put("peakBps",800+index*100);fields.put("peakBase","WEIGHT_SUBTOTAL");fields.put("peakBillingMode","BUNDLED_IN_BASE");fields.put("rounding","HALF_UP_CENTS");
            body.add("Synthetic contract / 合成运输合同");body.add("Template family C"+style+"; generated project example");
            var entries=new ArrayList<>(fields.entrySet());
            switch(style){
                case 0 -> entries.forEach(e->body.add(e.getKey()+": "+e.getValue()));
                case 1 -> {body.add("RATE AND SCOPE TABLE / 计费条款表");entries.forEach(e->body.add(e.getKey()+" | "+e.getValue()));}
                case 2 -> {int clause=1;for(var e:entries)body.add("Clause "+(clause++)+". Agreed "+e.getKey()+" is "+e.getValue()+".");}
                case 3 -> {body.add("合同信息 / 合成资料");Collections.reverse(entries);entries.forEach(e->body.add("[ "+e.getKey()+" ] = "+e.getValue()));}
                case 4 -> {body.add("SERVICE OFFER - scope and prices");for(int j=0;j<entries.size();j+=2){var a=entries.get(j);String right=j+1<entries.size()?entries.get(j+1).getKey()+" = "+entries.get(j+1).getValue():"";body.add(a.getKey()+" = "+a.getValue()+" | "+right);}}
                case 5 -> {body.add("ANNEX B / 三列收费附录");body.add("Parameter | Value | Unit / meaning");entries.forEach(e->body.add(e.getKey()+" | "+e.getValue()+" | "+unit(e.getKey())));}
                case 6 -> {
                    body.add("Agreement terms / 运输约定");body.add("Provider R4-POST offers agreement "+fields.get("contract")+".");
                    body.add("CN-US STANDARD_PARCEL shipments are billed in CNY.");body.add("Both 2026-10-01 and 2026-12-31 are included in the validity period.");
                    body.add("The first 500 g costs CNY "+new java.math.BigDecimal(fields.get("firstCents").toString()).movePointLeft(2)+".");
                    body.add("Every additional 100 g costs CNY "+new java.math.BigDecimal(fields.get("stepCents").toString()).movePointLeft(2)+"; fractional steps round upward.");
                    body.add("Dimensional divisor is 5000 cubic centimetres per kg.");body.add("Only confirmed remote destinations authorize CNY "+new java.math.BigDecimal(fields.get("remoteFeeCents").toString()).movePointLeft(2)+".");
                    body.add("Peak is "+new java.math.BigDecimal(fields.get("peakBps").toString()).movePointLeft(2)+"% of weight subtotal, bundled in BASE.");
                    body.add("All prices use HALF_UP rounding to CNY cents.");
                }
                default -> {body.add("COMMERCIAL FIELD CARDS / 商务信息卡");int section=0;for(var e:entries){if(section%5==0)body.add("SECTION "+(section/5+1));body.add("FIELD "+e.getKey());body.add("CONFIRMED VALUE: "+e.getValue());section++;}}
            }
            body.add("首续重克数，价格为人民币分；仅确认偏远地址收费。旺季费并入基础费。");
            body.add("旺季按重量基础费计算，金额四舍五入到分；起止日期均含当天。");
            int[] expected={6048,6595,7150,7715,8288};
            body.add("Hand check: 620g, 30x20x10cm -> 1200g; expected CNY "+new java.math.BigDecimal(expected[index]).movePointLeft(2));
            Path attachment=input.resolveSibling(name+"-rates.xlsx");
            workbook(attachment,List.of(new String[]{"component","grams","cents","basis_points"},new String[]{"FIRST","500",fields.get("firstCents").toString(),"0"},new String[]{"STEP","100",fields.get("stepCents").toString(),"0"},new String[]{"REMOTE","0",fields.get("remoteFeeCents").toString(),"0"},new String[]{"PEAK","0","0",fields.get("peakBps").toString()}),true);
            fields.put("handCheckExpectedCents",expected[index]);fields.put("handCheckBilledCents",expected[index]+912);fields.put("handCheckDifferenceCents",912);
        }else{
            fields.put("statementId","STATEMENT-"+suffix);fields.put("periodFrom","2026-10-01");fields.put("periodThrough","2026-10-31");fields.put("currency","CNY");
            String tracking="CN"+(held?"H":"D")+format.replace("_","")+index;
            int base=6960+index*200,supplement=300+index*100,credit=-100-index*50;
            fields.put("trackingId",tracking);fields.put("lineCount",3);fields.put("ticketNetCents",7160+index*250);
            fields.put("lines",List.of(Map.of("lineId","L1","chargeCode","BASE","amountCents",base,"reportedGrams",1200),
                Map.of("lineId","L2","chargeCode","SUPPLEMENT:L1","amountCents",supplement),Map.of("lineId","L3","chargeCode","CREDIT:L1","amountCents",credit)));
            List<String[]> rows;
            if(held)rows=List.of(new String[]{"bill","tracking","base_line","base_cents","supp_line","supp_cents","supp_ref","credit_line","credit_cents","credit_ref","currency","weight_g"},
                new String[]{fields.get("statementId").toString(),tracking,"L1",""+base,"L2",""+supplement,"L1","L3",""+credit,"L1","CNY","1200"});
            else rows=List.of(new String[]{"账单号","行号","运单号","费目","计费克","收费分","币种"},
                new String[]{fields.get("statementId").toString(),"L1",tracking,"BASE","1200",""+base,"CNY"},
                new String[]{fields.get("statementId").toString(),"L2",tracking,"SUPPLEMENT:L1","",""+supplement,"CNY"},new String[]{fields.get("statementId").toString(),"L3",tracking,"CREDIT:L1","",""+credit,"CNY"});
            if(actual.equals("CSV"))Files.writeString(input,"\ufeff"+String.join("\n",rows.stream().map(r->String.join(",",r)).toList())+"\n",StandardCharsets.UTF_8);
            else if(actual.equals("XLSX"))workbook(input,rows,held);
            body.add(held?"Settlement card / 合成结算凭证":"Carrier charge ledger / 合成账单");
            body.add("Statement: "+fields.get("statementId"));body.add("Period: 2026-10-01 through 2026-10-31");body.add("Tracking Number: "+tracking);
            if(held){
                body.add("ORIGINAL ITEM / 原始费用");body.add("External line L1; fee BASE; billed mass 1200 g");body.add("Original amount: CNY "+new java.math.BigDecimal(base).movePointLeft(2));
                body.add("SUPPLEMENT CARD / 补收费");body.add("External line L2; adjusts original line L1");body.add("Supplement amount: CNY "+new java.math.BigDecimal(supplement).movePointLeft(2));
                body.add("CREDIT CARD / 冲销项");body.add("External line L3; adjusts original line L1");body.add("Signed credit amount: CNY "+new java.math.BigDecimal(credit).movePointLeft(2));
            }else{body.add("Line | Fee / Amount CNY / Original reference");body.add("L1 | BASE / "+new java.math.BigDecimal(base).movePointLeft(2)+" / -");body.add("L2 | SUPPLEMENT / "+new java.math.BigDecimal(supplement).movePointLeft(2)+" / L1");body.add("L3 | CREDIT / "+new java.math.BigDecimal(credit).movePointLeft(2)+" / L1");}
            body.add("Billed mass: 1200 g; currency: CNY");body.add("Ticket net total: CNY "+new java.math.BigDecimal(7160+index*250).movePointLeft(2));body.add("项目合成数据；并非付款流水或真实退款。");
        }
        if(!Set.of("CSV","XLSX").contains(actual)){
            if(actual.equals("DOCX"))docx(input,body,index%2==0,fields.get("firstCents").toString(),fields.get("stepCents").toString());else document(input,actual,body,style);
        }
        Files.writeString(truth,Json.write(Map.of("type",type,"format",actual,"fields",fields,"author","same developer, explicit synthetic source values and hand arithmetic","quality","clean printed synthetic document","expectedDisposition","SUPPORTED_REVIEW_REQUIRED")),StandardCharsets.UTF_8);
        var item=new LinkedHashMap<String,Object>();item.put("split",split);item.put("type",type);item.put("format",actual);item.put("file",ROOT.relativize(input).toString().replace('\\','/'));
        item.put("sha256",hash(input));item.put("truth",ROOT.relativize(truth).toString().replace('\\','/'));item.put("truthSha256",hash(truth));
        item.put("templateFamily",type.equals("CONTRACT")?"CONTRACT-C"+style:Set.of("CSV","XLSX").contains(actual)?held?"BILL-SETTLEMENT-WIDE":"BILL-LEDGER-LONG":held?"BILL-SETTLEMENT-CARD":"BILL-LEDGER-PAPER");
        item.put("language","Chinese+English");item.put("needsOcr",Set.of("PDF_SCAN","PNG","JPEG").contains(actual));item.put("requiredStructure",type.equals("CONTRACT")?"all scope and pricing terms, their paragraph/table anchors; printed amounts and units":"statement, tracking, all three fee identities/signed amounts/references/currency, source row/cell anchors and total");
        if(type.equals("CONTRACT")){Path attachment=input.resolveSibling(name+"-rates.xlsx");item.put("attachment",ROOT.relativize(attachment).toString().replace('\\','/'));item.put("attachmentSha256",hash(attachment));}
        manifest.add(item);
    }
    private static String unit(String field){return field.endsWith("Grams")?"g":field.endsWith("Cents")?"CNY cent":field.equals("peakBps")?"basis points":field.equals("divisor")?"cm3/kg":"confirmed term";}
    private static String hash(Path path)throws Exception{return com.example.freightaudit.ingestion.AuditStore.hash(Files.readAllBytes(path));}
    private static void workbook(Path path,List<String[]> rows,boolean multiple)throws Exception{
        try(var book=new XSSFWorkbook()){
            if(multiple){var summary=book.createSheet("说明");summary.createRow(0).createCell(0).setCellValue("合成资料；数据在Charges工作表，请确认列映射。");}
            var sheet=book.createSheet("Charges");
            for(int r=0;r<rows.size();r++){var row=sheet.createRow(r);for(int c=0;c<rows.get(r).length;c++)row.createCell(c).setCellValue(rows.get(r)[c]);}
            for(int c=0;c<rows.getFirst().length;c++)sheet.setColumnWidth(c,18*256);
            try(var out=Files.newOutputStream(path)){book.write(out);}
        }
    }
    private static PDDocument pdf(List<String> lines,int style)throws Exception{
        var document=new PDDocument();
        var font=PDType0Font.load(document,Files.newInputStream(FONT),true);
        PDPageContentStream stream=null;
        try{
            float y=0;
            for(int i=0;i<lines.size();i++){
                if(y<55){if(stream!=null)stream.close();var page=new PDPage(PDRectangle.A4);document.addPage(page);stream=new PDPageContentStream(document,page);y=800;}
                String line=lines.get(i);float size=i==0?16:10;
                if(line.contains(" | ")){
                    String[] columns=line.split(" \\| ",-1);for(int c=0;c<columns.length;c++)text(stream,font,columns.length>2?9:size,40+c*(515f/columns.length),y,columns[c]);
                    stream.setLineWidth(0.3f);stream.moveTo(38,y-5);stream.lineTo(555,y-5);stream.stroke();
                }else text(stream,font,size,style==6?65:40,y,line);
                y-=i==0?32:22;
            }
        }finally{if(stream!=null)stream.close();}
        return document;
    }
    private static void text(PDPageContentStream stream,PDType0Font font,float size,float x,float y,String value)throws Exception{
        stream.beginText();stream.setFont(font,size);stream.newLineAtOffset(x,y);stream.showText(value);stream.endText();
    }
    private static void document(Path path,String format,List<String> lines,int style)throws Exception{
        try(var source=pdf(lines,style)){
            if(format.equals("PDF_TEXT")){source.save(path.toFile());return;}
            if(format.equals("PDF_SCAN"))try(var scanned=new PDDocument()){
                for(int p=0;p<source.getNumberOfPages();p++){var image=new PDFRenderer(source).renderImageWithDPI(p,180,ImageType.RGB);var page=new PDPage(PDRectangle.A4);scanned.addPage(page);
                    try(var stream=new PDPageContentStream(scanned,page)){stream.drawImage(LosslessFactory.createFromImage(scanned,image),0,0,page.getMediaBox().getWidth(),page.getMediaBox().getHeight());}}
                scanned.save(path.toFile());
            }else{
                var images=new ArrayList<BufferedImage>();int height=0,width=0;
                for(int p=0;p<source.getNumberOfPages();p++){var image=new PDFRenderer(source).renderImageWithDPI(p,180,ImageType.RGB);images.add(image);height+=image.getHeight();width=Math.max(width,image.getWidth());}
                if((long)height*width>12000000)throw new IllegalStateException("合成图片超出冻结像素预算");
                var combined=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);var graphics=combined.createGraphics();int top=0;
                for(var image:images){graphics.drawImage(image,0,top,null);top+=image.getHeight();}graphics.dispose();
                ImageIO.write(combined,format.equals("JPEG")?"jpg":"png",path.toFile());
            }
        }
    }
    private static void docx(Path path,List<String> lines,boolean embedded,String firstCents,String stepCents)throws Exception{
        try(var document=new XWPFDocument()){
            var title=document.createParagraph().createRun();title.setBold(true);title.setFontSize(16);title.setText(lines.getFirst());
            int columns=lines.stream().mapToInt(line->line.split(" \\| ",-1).length).max().orElse(2);columns=Math.max(2,columns);
            var table=document.createTable(1,columns);var first=table.getRow(0);first.getCell(0).setText("合成合同 / Confirm every field");
            for(String line:lines.subList(1,lines.size())){
                if(line.contains(" | ")){var row=table.createRow();String[] values=line.split(" \\| ",-1);for(int c=0;c<values.length;c++)row.getCell(c).setText(values[c]);}
                else document.createParagraph().createRun().setText(line);
            }
            first.getCell(0).getCTTc().addNewTcPr().addNewGridSpan().setVal(BigInteger.valueOf(columns));for(int c=columns-1;c>0;c--)first.removeCell(c);
            if(embedded){
                try(var source=pdf(List.of("Embedded rate evidence / 图片附录","firstGrams: 500","firstCents: "+firstCents,"stepGrams: 100","stepCents: "+stepCents),0)){
                    var image=new PDFRenderer(source).renderImageWithDPI(0,100,ImageType.RGB);var bytes=new ByteArrayOutputStream();ImageIO.write(image,"png",bytes);
                    document.createParagraph().createRun().addPicture(new ByteArrayInputStream(bytes.toByteArray()),Document.PICTURE_TYPE_PNG,"synthetic-terms.png",Units.toEMU(260),Units.toEMU(365));
                }
            }
            try(var output=Files.newOutputStream(path)){document.write(output);}
        }
    }
}
