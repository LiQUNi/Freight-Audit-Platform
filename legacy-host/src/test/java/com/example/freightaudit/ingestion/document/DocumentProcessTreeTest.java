package com.example.freightaudit.ingestion.document;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** R4-03-04: cancellation must reclaim the launcher and every child it spawned. */
class DocumentProcessTreeTest {
    @Test void killsLauncherAndDescendants() throws Exception {
        boolean windows=System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
        Process parent=windows
            ? new ProcessBuilder("powershell","-NoProfile","-Command",
                "$p=Start-Process ping -ArgumentList '-n','60','127.0.0.1' -PassThru -NoNewWindow; Start-Sleep 60").start()
            : new ProcessBuilder("sh","-c","sleep 60 & sleep 60").start();
        try{
            long deadline=System.currentTimeMillis()+5000;
            List<ProcessHandle> descendants=List.of();
            while(System.currentTimeMillis()<deadline){
                descendants=parent.descendants().toList();
                if(!descendants.isEmpty())break;
                Thread.sleep(100);
            }
            assertFalse(descendants.isEmpty(),"fixture must spawn at least one child process");
            DocumentParser.killTree(parent);
            long wait=System.currentTimeMillis()+5000;
            while(System.currentTimeMillis()<wait&&(parent.isAlive()||descendants.stream().anyMatch(ProcessHandle::isAlive)))
                Thread.sleep(100);
            assertFalse(parent.isAlive(),"launcher must be killed");
            assertTrue(descendants.stream().noneMatch(ProcessHandle::isAlive),"every descendant must be killed");
        }finally{
            parent.destroyForcibly();
        }
    }
}
