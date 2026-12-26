package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** V3-01-06：契约文档中的 schema 示例必须可解析，避免冻结不可用的字段样例。 */
class ContractSamplesTest {
    static final Path CONTRACTS=Path.of("docs/v3/contracts");
    static final Pattern JSON_BLOCK=Pattern.compile("```json\\s*\\n(.*?)```",Pattern.DOTALL);

    @Test void contractDocumentsExposeParseableSchemas() throws Exception {
        var mapper=new ObjectMapper();
        List<Path> files;
        try(var stream=Files.list(CONTRACTS)){
            files=stream.filter(path->path.toString().endsWith(".md")).sorted().toList();
        }
        assertTrue(files.size()>=5,"contract documents present: "+files);
        int blocks=0;
        for(var file:files){
            String text=Files.readString(file);
            Matcher matcher=JSON_BLOCK.matcher(text);
            var local=new ArrayList<String>();
            while(matcher.find()){
                String json=matcher.group(1).trim();
                assertDoesNotThrow(()->mapper.readTree(json),()->file.getFileName()+" has invalid JSON: "+json);
                local.add(json);
                blocks++;
            }
            if(file.getFileName().toString().equals("README.md"))continue;
            assertFalse(local.isEmpty(),file.getFileName()+" must include at least one schema example");
        }
        assertTrue(blocks>=6,"schema examples: "+blocks);
    }
}
