package com.example.freightaudit.web;
import com.example.freightaudit.AcceptanceFiles;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.file.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import static org.junit.jupiter.api.Assertions.*;
class FileAcceptanceTest {
    @Test void generateAndReadFixtures() throws Exception {
        AcceptanceFiles.generate();
        var privacy=new com.example.freightaudit.ingestion.PrivacyMasker("tools/en-ner-person.bin");
        var masking=new java.util.ArrayList<java.util.Map<String,Object>>();
        for(var row:com.example.freightaudit.Json.parse(Files.readString(AcceptanceFiles.ROOT.resolve("truth.json")))){
            var result=privacy.mask(com.example.freightaudit.Json.s(row,"source"));
            masking.add(java.util.Map.of("file",com.example.freightaudit.Json.s(row,"file"),"masked",result.text(),"counts",result.counts()));
        }
        Files.createDirectories(Path.of("reports/acceptance"));
        Files.writeString(Path.of("reports/acceptance/masking.json"),com.example.freightaudit.Json.write(masking));
        try(var pdf=Loader.loadPDF(AcceptanceFiles.ROOT.resolve("multi-page.pdf").toFile())){
            assertEquals(2,pdf.getNumberOfPages());
            assertTrue(new PDFTextStripper().getText(pdf).contains("Total: $35.00"));
        }
        try(var pdf=Loader.loadPDF(AcceptanceFiles.ROOT.resolve("scanned.pdf").toFile())){
            assertTrue(new PDFTextStripper().getText(pdf).isBlank());
        }
        assertThrows(java.io.IOException.class,()->Loader.loadPDF(AcceptanceFiles.ROOT.resolve("encrypted.pdf").toFile()));
        for(String name:new String[]{"normal","formula","two-sheets","decimal","expanded-bomb"}){
            var file=new MockMultipartFile("bills",name+".xlsx","application/octet-stream",Files.readAllBytes(AcceptanceFiles.ROOT.resolve(name+".xlsx")));
            if(name.equals("normal"))assertTrue(WorkbookInput.csv(file).contains("CN001"));
            else assertThrows(IllegalArgumentException.class,()->WorkbookInput.csv(file),name);
        }
    }
}
