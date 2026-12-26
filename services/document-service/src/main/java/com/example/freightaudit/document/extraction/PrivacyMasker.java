package com.example.freightaudit.document.extraction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import opennlp.tools.namefind.NameFinderME;
import opennlp.tools.namefind.TokenNameFinderModel;
import opennlp.tools.tokenize.SimpleTokenizer;
import opennlp.tools.util.Span;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本地脱敏（02-C 从过渡单体迁入）：发送模型前去掉联系人行、邮箱、电话、地址与人名，
 * 只保护有界运单号本身，不把无结构后缀送去外部。模型文件缺失时不启用模型路径。
 */
@Component
public class PrivacyMasker {
    private final TokenNameFinderModel personModel;
    private static final Pattern EMAIL=Pattern.compile("[\\w.+-]+@[\\w.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE=Pattern.compile("(?<![A-Za-z0-9])(?:\\+?\\d{1,3}[ .-]?)?\\(?\\d{3}\\)?[ .-]?\\d{3}[ .-]?\\d{4}(?![A-Za-z0-9])");
    private static final Pattern TRACK=Pattern.compile("(?im)^[ \\t]*(?:Tracking(?:[ \\t]+(?:Number|ID))?|Waybill(?:[ \\t]+(?:Number|ID))?|AWB|运单号)[ \\t]*[:：][ \\t]*([A-Za-z0-9_-]{1,120})(?=[ \\t\\r\\n]|$)([^\\r\\n]*)");
    private static final Pattern CONTACT=Pattern.compile("(?im)^[ \\t]*(?:Contact|Consignee|Recipient|Sender|Name|Address|收件人|寄件人|联系人|姓名|地址|收件地址|寄件地址)[ \\t]*[:：][^\\r\\n]*");
    private static final Pattern ADDRESS=Pattern.compile("(?i)\\b\\d{1,6}\\s+[A-Za-z0-9.'-]+(?:\\s+[A-Za-z0-9.'-]+){0,6}\\s+(?:Street|St|Avenue|Ave|Road|Rd|Boulevard|Blvd|Drive|Dr|Lane|Ln|Court|Ct|Circle|Cir|Place|Pl|Terrace|Ter|Way|Parkway|Pkwy|Highway|Hwy)\\b\\.?(?:,\\s*[A-Za-z.'-]+(?:\\s+[A-Za-z.'-]+){0,4})?(?:,\\s*[A-Z]{2}\\s+\\d{5}(?:-\\d{4})?)?");
    public PrivacyMasker(@Value("${document.ner-model:tools/en-ner-person.bin}") String path) throws IOException {
        if(path!=null&&Files.exists(Path.of(path))) try(var stream=Files.newInputStream(Path.of(path))) { personModel=new TokenNameFinderModel(stream); }
        else personModel=null;
    }
    public boolean ready() { return personModel!=null; }
    public record Masked(String text,Map<String,Integer> counts) {}
    public Masked mask(String original) {
        if(personModel==null) throw new IllegalStateException("本地人名脱敏模型缺失，请设置 DOCUMENT_NER_MODEL");
        List<String> protectedIds=new ArrayList<>();
        String prefix="ZXQ"+letters(UUID.randomUUID().toString().replace("-",""))+"TRACK";
        while(original.contains(prefix))prefix="ZXQ"+letters(UUID.randomUUID().toString().replace("-",""))+"TRACK";
        Matcher tracking=TRACK.matcher(original);
        StringBuffer safe=new StringBuffer();
        while(tracking.find()) {
            if(!tracking.group(1).matches(".*[0-9].*")) {
                tracking.appendReplacement(safe,"[REDACTED_UNVERIFIED_TRACKING]");
                continue;
            }
            String marker=prefix+letters(Integer.toString(protectedIds.size()))+"QXZ";
            protectedIds.add(tracking.group(1));
            tracking.appendReplacement(safe,Matcher.quoteReplacement(tracking.group().substring(0,tracking.start(1)-tracking.start())+marker+
                (tracking.group(2).isBlank()?"":" [REDACTED_TRACKING_SUFFIX]")));
        }
        tracking.appendTail(safe);
        String text=safe.toString();
        Map<String,Integer> counts=new LinkedHashMap<>();
        counts.put("contactLines",(int)CONTACT.matcher(text).results().count());
        text=CONTACT.matcher(text).replaceAll("[REDACTED_CONTACT]");
        counts.put("emails",(int)EMAIL.matcher(text).results().count()); text=EMAIL.matcher(text).replaceAll("[REDACTED_EMAIL]");
        counts.put("phones",(int)PHONE.matcher(text).results().count()); text=PHONE.matcher(text).replaceAll("[REDACTED_PHONE]");
        counts.put("addresses",(int)ADDRESS.matcher(text).results().count()); text=ADDRESS.matcher(text).replaceAll("[REDACTED_ADDRESS]");
        Span[] tokens=SimpleTokenizer.INSTANCE.tokenizePos(text);
        String finalText=text;
        String[] words=Arrays.stream(tokens).map(span->finalText.substring(span.getStart(),span.getEnd())).toArray(String[]::new);
        NameFinderME finder=new NameFinderME(personModel);
        Span[] names=finder.find(words);
        int redactions=0;
        for(int i=names.length-1;i>=0;i--) {
            int start=tokens[names[i].getStart()].getStart(),end=tokens[names[i].getEnd()-1].getEnd();
            if(text.substring(start,end).contains(prefix)) continue;
            text=text.substring(0,start)+"[REDACTED_NAME]"+text.substring(end);redactions++;
        }
        counts.put("names",redactions);
        for(int i=0;i<protectedIds.size();i++) text=text.replace(prefix+letters(Integer.toString(i))+"QXZ",protectedIds.get(i));
        return new Masked(text,counts);
    }
    private static String letters(String value){
        var result=new StringBuilder(value.length());
        for(char c:value.toCharArray())result.append(c>='0'&&c<='9'?(char)('G'+c-'0'):Character.toUpperCase(c));
        return result.toString();
    }
}
