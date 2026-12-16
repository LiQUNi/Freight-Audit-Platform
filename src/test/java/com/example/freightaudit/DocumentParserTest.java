package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;

class DocumentParserTest {
    @Test void boundedWorkerParsesAllPagesAndOcrWithoutInheritedSecrets() throws Exception {
        var parser=new DocumentParser();Path image;
        try(var parsed=parser.parse(mixedPdf())){
            assertEquals("READY",parsed.status,parsed.reason+parsed.metrics);
            assertEquals(2,parsed.pages.size());
            assertEquals("TEXT",parsed.pages.getFirst().method());
            assertTrue(parsed.pages.getFirst().text().contains("FIRST PAGE 2800"));
            var scan=parsed.pages.get(1);assertEquals("OCR",scan.method());
            assertTrue(scan.text().contains("1200"),scan.text());
            assertFalse(Json.parse(scan.anchors()).isEmpty());image=scan.image();assertTrue(Files.isRegularFile(image));
            assertEquals("0",parsed.metrics.get("inheritedSecrets"));
            assertEquals("201326592",parsed.metrics.get("javaMaxHeapBytes"),"per-document heap budget");
            assertTrue(Long.parseLong(parsed.metrics.get("peakJobMemory"))>0);
            assertTrue(Long.parseLong(parsed.metrics.get("peakJobMemory"))<=512L*1024*1024);
            assertTrue(Long.parseLong(parsed.metrics.get("peakRssBytes"))<=512L*1024*1024);
            Path evidence=Path.of("reports/r4/RESUME4-20261215");Files.createDirectories(evidence);
            Files.writeString(evidence.resolve("mixed-worker-metrics.json"),Json.write(parsed.metrics));
            Files.writeString(evidence.resolve("mixed-worker-pages.json"),Json.write(parsed.pages.stream().map(p->Map.of("number",p.number(),"method",p.method(),"text",p.text(),"width",p.width(),"height",p.height())).toList()));
            Files.write(evidence.resolve("synthetic-mixed.pdf"),mixedPdf());
        }
        assertFalse(Files.exists(image));
    }
    @Test void badEncryptedPageAndPixelLimitsNeverProducePartialPages() throws Exception {
        var parser=new DocumentParser();
        try(var parsed=parser.parse("%PDF-invalid".getBytes())){assertEquals("FAILED",parsed.status);assertTrue(parsed.pages.isEmpty());}
        try(var pdf=new PDDocument()){
            for(int i=0;i<31;i++)pdf.addPage(new PDPage());
            try(var parsed=parser.parse(bytes(pdf))){assertEquals("PAGE_LIMIT",parsed.reason);assertTrue(parsed.pages.isEmpty());}
        }
        try(var pdf=new PDDocument()){
            pdf.addPage(new PDPage(new PDRectangle(10000,10000)));
            try(var parsed=parser.parse(bytes(pdf))){assertEquals("PIXEL_LIMIT",parsed.reason);assertTrue(parsed.pages.isEmpty());}
        }
        try(var pdf=new PDDocument()){
            pdf.addPage(new PDPage());pdf.protect(new StandardProtectionPolicy("owner-synthetic","reader-synthetic",new AccessPermission()));
            try(var parsed=parser.parse(bytes(pdf))){assertEquals("ENCRYPTED_PDF",parsed.reason);assertTrue(parsed.pages.isEmpty());}
        }
        // All error paths release the slot; a later document can still be parsed.
        try(var parsed=parser.parse(mixedPdf())){assertEquals("READY",parsed.status);}
    }
    @Test void interruptionKillsWorkerReclaimsDirectoryAndReleasesSlot() throws Exception {
        var parser=new DocumentParser();Path root=Path.of("work/document-processing");Files.createDirectories(root);
        var before=new HashSet<Path>();try(var paths=Files.list(root)){paths.forEach(before::add);}
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var done=new java.util.concurrent.CountDownLatch(1);
        var task=executor.submit(()->{try(var parsed=parser.parse(mixedPdf())){return parsed.status;}finally{done.countDown();}});
        Path directory=null;long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        try{
            while(System.nanoTime()<deadline&&directory==null){
                try(var paths=Files.list(root)){directory=paths.filter(p->!before.contains(p)&&Files.exists(p.resolve("worker.pid"))).findFirst().orElse(null);}
                if(directory==null)Thread.sleep(20);
            }
            assertNotNull(directory,"Worker must be assigned to the Job Object before cancellation");
            long pid=Long.parseLong(Files.readString(directory.resolve("worker.pid")).strip());
            assertTrue(task.cancel(true));assertTrue(done.await(10,java.util.concurrent.TimeUnit.SECONDS));
            deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)&&System.nanoTime()<deadline)Thread.sleep(20);
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
            assertFalse(Files.exists(directory));
        }finally{task.cancel(true);executor.shutdownNow();}
        try(var parsed=parser.parse("%PDF-invalid".getBytes())){assertEquals("FAILED",parsed.status);}
    }
    static byte[] mixedPdf() throws Exception {
        try(var pdf=new PDDocument()){
            var first=new PDPage();pdf.addPage(first);
            try(var content=new PDPageContentStream(pdf,first)){
                content.beginText();content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),20);content.newLineAtOffset(40,700);content.showText("FIRST PAGE 2800");content.endText();
            }
            var second=new PDPage();pdf.addPage(second);
            var image=new BufferedImage(1500,700,BufferedImage.TYPE_INT_RGB);var graphics=image.createGraphics();
            graphics.setColor(Color.WHITE);graphics.fillRect(0,0,1500,700);graphics.setColor(Color.BLACK);graphics.setFont(new Font("Arial",Font.PLAIN,64));
            graphics.drawString("SECOND PAGE",70,150);graphics.drawString("REMOTE FEE 1200",70,300);graphics.dispose();
            try(var content=new PDPageContentStream(pdf,second)){content.drawImage(LosslessFactory.createFromImage(pdf,image),20,350,570,266);}
            image.flush();return bytes(pdf);
        }
    }
    private static byte[] bytes(PDDocument pdf) throws Exception {var out=new ByteArrayOutputStream();pdf.save(out);return out.toByteArray();}
}
