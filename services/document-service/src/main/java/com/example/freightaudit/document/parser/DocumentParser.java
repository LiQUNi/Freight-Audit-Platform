package com.example.freightaudit.document.parser;

import static com.example.freightaudit.document.Json.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import org.springframework.stereotype.Component;

/** Launches a bounded child process (Windows Job Object or Linux process group); there is deliberately no unbounded in-process fallback. */
@Component
public class DocumentParser {
    private final Semaphore slot=new Semaphore(1);
    public record ParsedPage(int number,int width,int height,String method,String text,String anchors,Path image){}
    public record ParsedBlock(int number,String kind,String label,String text,String anchors,Path image,int width,int height){}
    public static final class Parsed implements AutoCloseable {
        public final String status,reason;public final List<ParsedPage> pages;public final Map<String,String> metrics;
        private final Path directory;private final Semaphore slot;private boolean closed;
        Parsed(String status,String reason,List<ParsedPage> pages,Map<String,String> metrics,Path directory,Semaphore slot){this.status=status;this.reason=reason;this.pages=pages;this.metrics=metrics;this.directory=directory;this.slot=slot;}
        public String text(){return String.join("\n",pages.stream().map(ParsedPage::text).toList());}
        @Override public synchronized void close(){if(closed)return;closed=true;try{clean(directory);}finally{slot.release();}}
    }
    public static final class ParsedDocx implements AutoCloseable {
        public final String status,reason;public final List<ParsedBlock> blocks;public final Map<String,String> metrics;
        private final Path directory;private final Semaphore slot;private boolean closed;
        ParsedDocx(String status,String reason,List<ParsedBlock> blocks,Map<String,String> metrics,Path directory,Semaphore slot){this.status=status;this.reason=reason;this.blocks=blocks;this.metrics=metrics;this.directory=directory;this.slot=slot;}
        public String text(){return String.join("\n",blocks.stream().map(ParsedBlock::text).toList());}
        @Override public synchronized void close(){if(closed)return;closed=true;try{clean(directory);}finally{slot.release();}}
    }
    public record ParsedSheet(int index,String name,int rows){}
    public record ParsedCell(int column,String text,String type){}
    @FunctionalInterface public interface RowConsumer {void accept(int sheetIndex,int rowNo,List<ParsedCell> cells) throws IOException;}
    /** Rate workbook rows stream from rows.jsonl; only the sheet index stays in memory. */
    public static final class ParsedXlsx implements AutoCloseable {
        public final String status,reason;public final List<ParsedSheet> sheets;public final int rows;public final Map<String,String> metrics;
        private final Path directory;private final Semaphore slot;private boolean closed;
        ParsedXlsx(String status,String reason,List<ParsedSheet> sheets,int rows,Map<String,String> metrics,Path directory,Semaphore slot){this.status=status;this.reason=reason;this.sheets=sheets;this.rows=rows;this.metrics=metrics;this.directory=directory;this.slot=slot;}
        public void forEachRow(RowConsumer consumer) throws IOException {
            if(!"READY".equals(status))throw new IOException("费率附件尚未解析成功");
            Path file=directory.resolve("rows.jsonl");
            if(!Files.isRegularFile(file)||Files.size(file)>64L*1024*1024)throw new IOException("费率行数据无效");
            int total=0;
            try(var lines=Files.newBufferedReader(file,java.nio.charset.StandardCharsets.UTF_8)){
                String line;
                while((line=lines.readLine())!=null){
                    if(line.isBlank())continue;
                    var node=com.example.freightaudit.document.Json.parse(line);
                    int sheet=node.path("s").asInt(),row=node.path("r").asInt(),previous=0;
                    if(sheet<1||sheet>10||row<1||row>1_000_000)throw new IOException("费率行标识无效");
                    var cells=node.path("cells");
                    if(!cells.isArray()||cells.isEmpty()||cells.size()>32)throw new IOException("费率行单元格无效");
                    var parsed=new ArrayList<ParsedCell>();
                    for(var cell:cells){
                        if(!cell.isArray()||cell.size()!=3)throw new IOException("费率单元格结构无效");
                        int column=cell.get(0).asInt();String text=cell.get(1).asText(),type=cell.get(2).asText();
                        if(column<=previous||column>32||text.isBlank()||text.length()>8192||!Set.of("t","n").contains(type))
                            throw new IOException("费率单元格内容无效");
                        previous=column;parsed.add(new ParsedCell(column,text,type));
                    }
                    if(++total>100_000)throw new IOException("费率行数超限");
                    consumer.accept(sheet,row,List.copyOf(parsed));
                }
            }
        }
        @Override public synchronized void close(){if(closed)return;closed=true;try{clean(directory);}finally{slot.release();}}
    }
    /** Streams one part into the sandbox directory without buffering the whole group in the heap. */
    @FunctionalInterface public interface PartWriter {void write(Path directory) throws IOException;}

    public Parsed parse(byte[] bytes) throws IOException{return parse(bytes,null);}
    public Parsed parse(byte[] bytes,IntConsumer progress) throws IOException {
        var run=execute("input.pdf",directory->Files.write(directory.resolve("input.pdf"),bytes,StandardOpenOption.CREATE_NEW),PdfDocumentWorker.class,192,progress);
        try{
            if(!run.exited||run.result==null){run.handOff();return new Parsed("FAILED",run.exited?"WORKER_FAILED":"TIME_LIMIT",List.of(),run.metrics,run.directory,slot);}
            var json=run.result;
            if(!s(json,"status").equals("READY")||run.exitCode!=0){run.handOff();return new Parsed("FAILED",safeReason(s(json,"reason")),List.of(),run.metrics,run.directory,slot);}
            if(json.path("inheritedSecrets").asInt(-1)!=0)throw new IOException("文档处理进程环境验证失败");
            var pages=new ArrayList<ParsedPage>();int characters=0;
            if(!json.path("pages").isArray()||json.path("pages").isEmpty()||json.path("pages").size()>30)throw new IOException("文档处理结果页数无效");
            for(var page:json.path("pages")){
                int number=page.path("number").asInt(),width=page.path("width").asInt(),height=page.path("height").asInt();
                String expected=String.format(Locale.ROOT,"page-%03d.png",pages.size()+1),text=s(page,"text");
                if(number!=pages.size()+1||width<1||height<1||(long)width*height>12_000_000||!expected.equals(s(page,"image")))throw new IOException("文档处理页标识无效");
                Path image=run.directory.resolve(expected);
                if(!Files.isRegularFile(image)||Files.size(image)>48L*1024*1024)throw new IOException("页图无效或超限");
                characters+=text.length();if(characters>2_000_000)throw new IOException("文字总量超限");
                pages.add(new ParsedPage(number,width,height,s(page,"method"),text,write(page.path("anchors")),image));
            }
            run.metrics.put("inheritedSecrets","0");run.metrics.put("javaMaxHeapBytes","201326592");
            run.handOff();return new Parsed("READY","",List.copyOf(pages),run.metrics,run.directory,slot);
        }finally{run.close();}
    }
    public ParsedDocx parseDocx(byte[] bytes,IntConsumer progress) throws IOException {
        var run=execute("input.docx",directory->Files.write(directory.resolve("input.docx"),bytes,StandardOpenOption.CREATE_NEW),DocxDocumentWorker.class,256,progress);
        try{
            if(!run.exited||run.result==null){run.handOff();return new ParsedDocx("FAILED",run.exited?"WORKER_FAILED":"TIME_LIMIT",List.of(),run.metrics,run.directory,slot);}
            var json=run.result;
            if(!s(json,"status").equals("READY")||run.exitCode!=0){run.handOff();return new ParsedDocx("FAILED",safeReason(s(json,"reason")),List.of(),run.metrics,run.directory,slot);}
            if(json.path("inheritedSecrets").asInt(-1)!=0)throw new IOException("文档处理进程环境验证失败");
            var blocks=new ArrayList<ParsedBlock>();int characters=0;
            if(!json.path("blocks").isArray()||json.path("blocks").isEmpty()||json.path("blocks").size()>500)throw new IOException("DOCX处理结果结构无效");
            for(var block:json.path("blocks")){
                int number=block.path("number").asInt(),width=block.path("width").asInt(0),height=block.path("height").asInt(0);
                String kind=s(block,"kind"),text=s(block,"text"),label=s(block,"label"),imageName=s(block,"image");
                if(number!=blocks.size()+1||!Set.of("PARAGRAPH","TABLE_CELL","IMAGE").contains(kind))throw new IOException("DOCX块标识无效");
                if(label.isBlank()||label.length()>120||text.length()>20_000)throw new IOException("DOCX块内容超限");
                characters+=text.length();if(characters>2_000_000)throw new IOException("文字总量超限");
                Path image=null;
                if(!imageName.isBlank()){
                    String expected=String.format(Locale.ROOT,"block-%03d.png",number);
                    if(!expected.equals(imageName)||width<1||height<1||(long)width*height>12_000_000)throw new IOException("DOCX嵌图标识无效");
                    image=run.directory.resolve(expected);
                    if(!Files.isRegularFile(image)||Files.size(image)>48L*1024*1024)throw new IOException("DOCX嵌图无效或超限");
                }else if(kind.equals("IMAGE")||width!=0||height!=0)throw new IOException("DOCX嵌图缺失");
                blocks.add(new ParsedBlock(number,kind,label,text,write(block.path("anchors")),image,width,height));
            }
            run.metrics.put("inheritedSecrets","0");run.metrics.put("javaMaxHeapBytes","268435456");
            run.handOff();return new ParsedDocx("READY","",List.copyOf(blocks),run.metrics,run.directory,slot);
        }finally{run.close();}
    }
    /** Ordered image parts (1..10) become OCR pages; each part is streamed to disk first. */
    public Parsed parseImages(int count,PartWriter writer,IntConsumer progress) throws IOException {
        if(count<1||count>10)throw new IllegalArgumentException("图片数量应为1至10张");
        var run=execute(null,writer,ImageDocumentWorker.class,192,progress);
        try{
            if(!run.exited||run.result==null){run.handOff();return new Parsed("FAILED",run.exited?"WORKER_FAILED":"TIME_LIMIT",List.of(),run.metrics,run.directory,slot);}
            var json=run.result;
            if(!s(json,"status").equals("READY")||run.exitCode!=0){run.handOff();return new Parsed("FAILED",safeReason(s(json,"reason")),List.of(),run.metrics,run.directory,slot);}
            if(json.path("inheritedSecrets").asInt(-1)!=0)throw new IOException("文档处理进程环境验证失败");
            var pages=new ArrayList<ParsedPage>();int characters=0;
            if(!json.path("pages").isArray()||json.path("pages").size()!=count)throw new IOException("图片处理结果页数无效");
            for(var page:json.path("pages")){
                int number=page.path("number").asInt(),width=page.path("width").asInt(),height=page.path("height").asInt();
                String expected=String.format(Locale.ROOT,"page-%03d.png",pages.size()+1),text=s(page,"text");
                if(number!=pages.size()+1||width<1||height<1||(long)width*height>12_000_000||!expected.equals(s(page,"image")))throw new IOException("图片处理页标识无效");
                Path image=run.directory.resolve(expected);
                if(!Files.isRegularFile(image)||Files.size(image)>48L*1024*1024)throw new IOException("页图无效或超限");
                characters+=text.length();if(characters>2_000_000)throw new IOException("文字总量超限");
                pages.add(new ParsedPage(number,width,height,s(page,"method"),text,write(page.path("anchors")),image));
            }
            run.metrics.put("inheritedSecrets","0");run.metrics.put("javaMaxHeapBytes","201326592");
            run.handOff();return new Parsed("READY","",List.copyOf(pages),run.metrics,run.directory,slot);
        }finally{run.close();}
    }

    /** Rate workbook: the bounded worker writes rows.jsonl, the caller consumes them in batches. */
    public ParsedXlsx parseXlsx(byte[] bytes,IntConsumer progress) throws IOException {
        return parseXlsx(directory->Files.write(directory.resolve("input.xlsx"),bytes,StandardOpenOption.CREATE_NEW),progress);
    }
    public ParsedXlsx parseXlsx(PartWriter writer,IntConsumer progress) throws IOException {
        var run=execute("input.xlsx",writer,XlsxDocumentWorker.class,512,progress);
        try{
            if(!run.exited||run.result==null){run.handOff();return new ParsedXlsx("FAILED",run.exited?"WORKER_FAILED":"TIME_LIMIT",List.of(),0,run.metrics,run.directory,slot);}
            var json=run.result;
            if(!s(json,"status").equals("READY")||run.exitCode!=0){run.handOff();return new ParsedXlsx("FAILED",safeReason(s(json,"reason")),List.of(),0,run.metrics,run.directory,slot);}
            if(json.path("inheritedSecrets").asInt(-1)!=0)throw new IOException("文档处理进程环境验证失败");
            var sheets=new ArrayList<ParsedSheet>();int rows=json.path("rows").asInt();
            if(!json.path("sheets").isArray()||json.path("sheets").isEmpty()||json.path("sheets").size()>10||rows<1||rows>100_000)
                throw new IOException("费率附件解析结果结构无效");
            for(var sheet:json.path("sheets")){
                int index=sheet.path("index").asInt(),count=sheet.path("rows").asInt();String name=s(sheet,"name");
                if(index!=sheets.size()+1||name.isBlank()||name.length()>80||count<0)throw new IOException("费率工作表标识无效");
                sheets.add(new ParsedSheet(index,name,count));
            }
            Path file=run.directory.resolve("rows.jsonl");
            if(!Files.isRegularFile(file)||Files.size(file)>64L*1024*1024)throw new IOException("费率行数据无效");
            run.metrics.put("inheritedSecrets","0");run.metrics.put("javaMaxHeapBytes","536870912");
            run.handOff();return new ParsedXlsx("READY","",List.copyOf(sheets),rows,run.metrics,run.directory,slot);
        }finally{run.close();}
    }

    private static String safeReason(String reason){return reason.matches("[A-Z_]{1,50}")?reason:"WORKER_FAILED";}

    private final class SandboxRun implements AutoCloseable {
        final Path directory;final boolean exited;final int exitCode;final com.fasterxml.jackson.databind.JsonNode result;final Map<String,String> metrics;
        private boolean handedOff,released;
        SandboxRun(Path directory,boolean exited,int exitCode,com.fasterxml.jackson.databind.JsonNode result,Map<String,String> metrics){this.directory=directory;this.exited=exited;this.exitCode=exitCode;this.result=result;this.metrics=metrics;}
        void handOff(){handedOff=true;}
        @Override public void close(){
            if(handedOff)return;
            try{clean(directory);}finally{if(!released){released=true;slot.release();}}
        }
    }
    private SandboxRun execute(String inputName,PartWriter writer,Class<?> worker,int heapMegabytes,IntConsumer progress) throws IOException {
        if(!slot.tryAcquire())throw new IllegalStateException("文档解析正在占用本地处理槽，请稍后重试");
        String os=System.getProperty("os.name").toLowerCase(Locale.ROOT);
        boolean windows=os.startsWith("windows"),linux=os.startsWith("linux");
        Path directory=null;Process helper=null;boolean handedOff=false;
        try{
            if(!windows&&!linux)throw new IllegalStateException("当前文档隔离执行器仅支持Windows与Linux；请保留原件并使用人工入口");
            Path project=Path.of("").toAbsolutePath().normalize();
            Path sandbox=null,tesseract,tessdata;
            if(windows){
                sandbox=project.resolve("tools/document-sandbox.exe");
                if(!Files.isRegularFile(sandbox)||!Files.isRegularFile(project.resolve("tools/document-sandbox.source.sha256"))||
                    !Files.readString(project.resolve("tools/document-sandbox.source.sha256")).strip().equalsIgnoreCase(hash(project.resolve("scripts/DocumentSandbox.cs"))))
                    throw new IllegalStateException("文档隔离组件未安装或源码已变化，请先运行Setup-OcrWindows.ps1");
                tesseract=project.resolve("tools/ocr/tesseract.exe");tessdata=project.resolve("tools/tessdata");
            }else{
                tesseract=Path.of(System.getenv().getOrDefault("AUDIT_TESSERACT","/usr/bin/tesseract"));
                tessdata=project.resolve("tools/tessdata");
                if(!Files.isDirectory(tessdata))tessdata=Path.of(System.getenv().getOrDefault("AUDIT_TESSDATA","/usr/share/tesseract-ocr/5/tessdata"));
            }
            verifyOcr(project,windows,tesseract);
            Path work=project.resolve("work/document-processing");Files.createDirectories(work);
            directory=Files.createTempDirectory(work,"document-").toAbsolutePath();
            writer.write(directory);
            var javaHome=Path.of(System.getProperty("java.home"),"bin",windows?"java.exe":"java").toString();
            var command=new ArrayList<String>();
            if(windows){command.add(sandbox.toString());command.add(directory.toString());command.add(javaHome);}
            else{
                if(Files.isRegularFile(Path.of("/usr/bin/setsid")))command.add("/usr/bin/setsid");
                if(Files.isRegularFile(Path.of("/usr/bin/prlimit")))
                    command.addAll(List.of("/usr/bin/prlimit","--nproc=256","--fsize=536870912","--core=0","--"));
                command.add(javaHome);
            }
            command.addAll(List.of("-Xms16m","-Xmx"+heapMegabytes+"m","-XX:MaxMetaspaceSize=96m","-XX:ReservedCodeCacheSize=32m","-Xss512k","-XX:ActiveProcessorCount=2","-XX:+UseSerialGC","-Djava.awt.headless=true","-Djava.io.tmpdir="+directory));
            String classpath=Arrays.stream(System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(File.pathSeparator))).map(p->project.resolve(p).normalize().toString()).collect(java.util.stream.Collectors.joining(File.pathSeparator));
            if(classpath.endsWith(".jar")&&!classpath.contains(File.pathSeparator)){
                command.addAll(List.of("-Dloader.main="+worker.getName(),"-cp",classpath,"org.springframework.boot.loader.launch.PropertiesLauncher"));
            }else command.addAll(List.of("-cp",classpath,worker.getName()));
            command.addAll(List.of(inputName==null?directory.toString():directory.resolve(inputName).toString(),tesseract.toString(),tessdata.toString()));
            var builder=new ProcessBuilder(command).directory(directory.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
            // No model/database credentials, JVM option injection or proxy configuration
            // is inherited by the worker on either platform.
            var environment=builder.environment();environment.clear();
            if(windows){var root=System.getenv("SystemRoot");if(root!=null){environment.put("SystemRoot",root);environment.put("WINDIR",root);}}
            environment.put("TEMP",directory.toString());environment.put("TMP",directory.toString());environment.put("TMPDIR",directory.toString());
            helper=builder.start();
            long pid=helper.pid();
            if(!windows)Files.writeString(directory.resolve("worker.pid"),Long.toString(pid));
            boolean exited=false;String killReason=null;long rssPeak=0,diskPeak=0;int samples=0;
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(605);int lastProgress=0;
            while(true){
                try{if(helper.waitFor(250,TimeUnit.MILLISECONDS)){exited=true;break;}}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("解析已中断",e);}
                if(progress!=null){
                    int done=readProgress(directory);
                    if(done>lastProgress){
                        lastProgress=done;
                        try{progress.accept(done);}
                        catch(RuntimeException failure){killTree(helper);helper.waitFor(5,TimeUnit.SECONDS);throw new IOException("任务进度更新失败",failure);}
                    }
                }
                if(!windows){
                    // Linux has no Job Object equivalent available to an unprivileged
                    // container user, so the launcher enforces the same limits here.
                    rssPeak=Math.max(rssPeak,rss(helper));
                    if(++samples%8==0)diskPeak=Math.max(diskPeak,disk(directory));
                    if(rssPeak>520093696L){killReason="MEMORY_LIMIT";killTree(helper);break;}
                    if(diskPeak>536870912L){killReason="DISK_LIMIT";killTree(helper);break;}
                }
                if(System.nanoTime()>deadline){killReason="TIME_LIMIT";killTree(helper);break;}
            }
            if(!windows){
                diskPeak=Math.max(diskPeak,disk(directory));
                Files.writeString(directory.resolve("sandbox.tsv"),"reason\texitCode\tpeakJobMemory\tpeakRssBytes\tpeakDiskBytes\tpid\n"+
                    (killReason!=null?killReason:(exited?"EXITED":"LAUNCH_FAILED"))+"\t"+(exited?helper.exitValue():-1)+"\t"+rssPeak+"\t"+rssPeak+"\t"+diskPeak+"\t"+pid+"\n");
            }
            var metrics=metrics(directory);
            int exitCode=exited?helper.exitValue():-1;
            Path result=directory.resolve("result.json");
            com.fasterxml.jackson.databind.JsonNode json=null;
            if(exited&&Files.isRegularFile(result)&&Files.size(result)<=32L*1024*1024)json=com.example.freightaudit.document.Json.parse(Files.readString(result));
            handedOff=true;return new SandboxRun(directory,exited&&json!=null,exitCode,json,metrics);
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("隔离进程退出等待已中断",e);}
        finally{
            if(helper!=null&&helper.isAlive()){
                boolean interrupted=Thread.interrupted();killTree(helper);
                try{helper.waitFor(5,TimeUnit.SECONDS);}catch(InterruptedException e){interrupted=true;}
                finally{if(interrupted)Thread.currentThread().interrupt();}
            }
            if(!handedOff){try{clean(directory);}finally{slot.release();}}
        }
    }
    /** Kills the launcher and every descendant so no orphan OCR/parser process survives cancellation. */
    static void killTree(Process process){
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
    private static long rss(Process process){
        long total=0;
        var handles=new ArrayList<ProcessHandle>();handles.add(process.toHandle());
        process.descendants().forEach(handles::add);
        for(var handle:handles){
            try{
                var status=Files.readAllLines(Path.of("/proc",Long.toString(handle.pid()),"status"));
                for(String line:status)if(line.startsWith("VmRSS:")){total+=Long.parseLong(line.replaceAll("[^0-9]",""))*1024L;break;}
            }catch(IOException|RuntimeException ignored){}
        }
        return total;
    }
    private static long disk(Path directory){
        long total=0;
        try(var paths=Files.walk(directory)){
            var iterator=paths.iterator();
            while(iterator.hasNext()){
                Path path=iterator.next();
                try{if(Files.isRegularFile(path))total+=Files.size(path);}catch(IOException ignored){}
                if(total>536870912L)return total;
            }
        }catch(IOException ignored){}
        return total;
    }
    private static int readProgress(Path directory){
        Path file=directory.resolve("progress.json");
        try{
            if(!Files.isRegularFile(file)||Files.size(file)>512)return 0;
            return com.example.freightaudit.document.Json.parse(Files.readString(file)).path("done").asInt(0);
        }catch(RuntimeException|IOException ignored){return 0;}
    }
    private static String hash(Path path) throws IOException {
        try(var stream=Files.newInputStream(path)){return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static volatile String verifiedVersion;
    private static void verifyOcr(Path project,boolean windows,Path executable) throws IOException {
        if(!Files.isRegularFile(executable))throw new IllegalStateException(windows?"OCR依赖未安装，请先运行Setup-OcrWindows.ps1":"OCR引擎缺失，请重建容器镜像");
        var lock=com.example.freightaudit.document.Json.parse(Files.readString(project.resolve("config/ocr-lock.json")));
        for(var entry:lock.path("files")){
            String path=s(entry,"path");
            // Linux containers reuse the same frozen tessdata; only tessdata is compared.
            if(!windows&&!path.startsWith("tools/tessdata/"))continue;
            Path file=project.resolve(path).normalize();
            if(!file.startsWith(project.resolve("tools"))||!Files.isRegularFile(file)||!hash(file).equalsIgnoreCase(s(entry,"sha256")))
                throw new IllegalStateException(windows?"OCR依赖未安装或摘要不符，请先运行Setup-OcrWindows.ps1":"OCR语言模型缺失或摘要不符，请重建容器镜像");
        }
        if(!windows){
            String expected=lock.path("linux").path("engineVersion").asText("");
            if(expected.isBlank())throw new IllegalStateException("OCR清单缺少Linux引擎版本");
            if(verifiedVersion==null)verifiedVersion=ocrVersion(executable);
            if(!verifiedVersion.startsWith(expected))
                throw new IllegalStateException("OCR引擎版本不符：需要"+expected+"，实际"+verifiedVersion);
        }
    }
    private static String ocrVersion(Path executable) throws IOException {
        var process=new ProcessBuilder(executable.toString(),"--version").redirectErrorStream(true).start();
        try{
            String first;
            try(var reader=new BufferedReader(new InputStreamReader(process.getInputStream(),java.nio.charset.StandardCharsets.UTF_8))){first=reader.readLine();}
            if(!process.waitFor(15,TimeUnit.SECONDS))throw new IllegalStateException("OCR引擎版本读取超时");
            if(first==null||!first.startsWith("tesseract "))throw new IllegalStateException("OCR引擎无法启动");
            return first.strip();
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("OCR引擎版本读取已中断",e);}
        finally{process.destroyForcibly();}
    }
    private static Map<String,String> metrics(Path directory) throws IOException {
        var metrics=new LinkedHashMap<String,String>();Path file=directory.resolve("sandbox.tsv");
        if(Files.isRegularFile(file)&&Files.size(file)<4096){var lines=Files.readAllLines(file);if(lines.size()>1){var keys=lines.get(0).split("\t");var values=lines.get(1).split("\t");for(int i=0;i<Math.min(keys.length,values.length);i++)metrics.put(keys[i],values[i]);}}
        return metrics;
    }
    private static void clean(Path directory){
        if(directory==null)return;
        // A terminated Windows descendant can retain its current-directory handle
        // briefly after the Job has been killed. Reclaim it before releasing a slot.
        boolean interrupted=Thread.interrupted();IOException last=null;
        try{
            for(int attempt=0;attempt<100;attempt++){
                if(!Files.exists(directory))return;
                try{
                    Files.walkFileTree(directory,new SimpleFileVisitor<Path>(){
                        @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs) throws IOException {Files.deleteIfExists(path);return FileVisitResult.CONTINUE;}
                        @Override public FileVisitResult postVisitDirectory(Path path,IOException error) throws IOException {Files.deleteIfExists(path);return FileVisitResult.CONTINUE;}
                    });
                    return;
                }catch(IOException e){last=e;}
                try{Thread.sleep(50);}catch(InterruptedException e){interrupted=true;}
            }
            throw new UncheckedIOException("无法清理文档临时目录",last);
        }finally{if(interrupted)Thread.currentThread().interrupt();}
    }
}
