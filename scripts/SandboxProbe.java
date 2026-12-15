import java.nio.file.*;
import java.util.*;

/** Synthetic resource probes; never run against a user application process. */
class SandboxProbe {
    public static void main(String[] args) throws Exception {
        if(args[0].equals("allocate")){
            var buffers=new ArrayList<byte[]>();
            try{
                for(;;){var bytes=new byte[8*1024*1024];Arrays.fill(bytes,(byte)1);buffers.add(bytes);}
            }catch(OutOfMemoryError exhausted){
                Files.writeString(Path.of("allocation.txt"),"allocatedMiB="+(buffers.size()*8));System.exit(42);
            }
        }else if(args[0].equals("spawn")){
            var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"-Xms16m","-Xmx32m",
                Path.of(args[1]).toAbsolutePath().toString(),"sleep").start();
            Files.writeString(Path.of("child.pid"),Long.toString(child.pid()));child.waitFor();
        }else Thread.sleep(120000);
    }
}
