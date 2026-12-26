package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;

/** V3-01-03：边界端口不得暴露 Repository/JDBC，只有本地适配可以实现，真实调用者只依赖端口。 */
class BoundaryPortsTest {
    static final Path BOUNDARY=Path.of("legacy-host/src/main/java/com/example/freightaudit/boundary");
    static final Path SOURCES=Path.of("legacy-host/src/main/java");
    static final List<String> PORTS=List.of("DocumentIntake","ExtractionEvidence","CandidateHandoff",
        "CandidateConfirmation","IdentityAccess");
    static final List<String> REPOSITORIES=List.of("DocumentTaskRepository","ContractRepository",
        "BillCandidateRepository","SourceDocuments","CaseRepository","ParcelRelationRepository",
        "AuditStore","RecoveryRepository");

    @Test void portInterfacesExposeNoRepositoryOrJdbcTypes() throws Exception {
        try(var files=Files.list(BOUNDARY)){
            var ports=files.filter(path->path.getFileName().toString().endsWith(".java")
                &&!path.getFileName().toString().startsWith("Local")).toList();
            assertEquals(PORTS.size(),ports.size(),"one file per port");
            for(var port:ports){
                String text=Files.readString(port);
                assertTrue(text.contains("public interface"),port.getFileName()+" must be an interface");
                assertFalse(text.contains("org.springframework.jdbc"),port.getFileName()+" must not depend on JDBC");
                for(String repository:REPOSITORIES)
                    assertFalse(text.contains(repository),port.getFileName()+" exposes "+repository);
            }
        }
    }

    @Test void onlyLocalAdaptersImplementPorts() throws Exception {
        try(var files=Files.walk(SOURCES)){
            for(var file:files.filter(path->path.toString().endsWith(".java")).toList()){
                String text=Files.readString(file);
                for(String port:PORTS){
                    if(text.contains("implements "+port))
                        assertEquals(BOUNDARY,file.getParent(),port+" is implemented outside the boundary: "+file);
                }
            }
        }
    }

    @Test void workerAndControllersDependOnPortsNotRepositories() throws Exception {
        String worker=Files.readString(Path.of("legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskWorker.java"));
        assertTrue(worker.contains("CandidateHandoff"),"worker hands candidates through the port");
        assertTrue(worker.contains("IdentityAccess"),"worker rebuilds identity through the port");
        assertFalse(worker.contains("ContractRepository"),"worker must not depend on the contract repository");
        assertFalse(worker.contains("BillCandidateRepository"),"worker must not depend on the bill repository");
        String controller=Files.readString(Path.of("legacy-host/src/main/java/com/example/freightaudit/web/ContractExtraction.java"));
        assertTrue(controller.contains("DocumentIntake"),"receipt endpoint uses the intake port");
        assertTrue(controller.contains("ExtractionEvidence"),"evidence endpoints use the evidence port");
        assertFalse(controller.contains("DocumentTaskService uploads"),"controller must not hold the receipt service");
        assertFalse(controller.contains("SourceDocuments"),"controller must not read originals directly");
        String bills=Files.readString(Path.of("legacy-host/src/main/java/com/example/freightaudit/web/BillCandidates.java"));
        assertTrue(bills.contains("CandidateConfirmation"),"bill confirmation goes through the port");
        assertFalse(bills.contains("bills.confirm("),"controller must not call the service confirmation directly");
    }
}
