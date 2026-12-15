import java.nio.file.*;
import java.util.*;
import org.yaml.snakeyaml.Yaml;

class RunLiveCheck {
    public static void main(String[] args) throws Exception {
        var root=Path.of("").toAbsolutePath();
        Map<String,Object> config=new Yaml().load(Files.readString(root.resolve("config/application-local.yaml")));
        var audit=(Map<?,?>)config.get("audit");
        String key=Objects.toString(audit.get("model-key"),"").strip();
        if(key.isEmpty())throw new IllegalStateException("本地 YAML 中的 API Key 尚未填写");
        String maven=System.getenv().getOrDefault("AUDIT_MAVEN_CMD",root.resolve("mvnw.cmd").toString());
        String suite=System.getenv().getOrDefault("AUDIT_LIVE_SUITE","LiveModelTest");
        if(!Set.of("LiveModelTest","LiveHoldoutTest","LiveDocumentFlowTest").contains(suite))throw new IllegalArgumentException("Unknown live suite");
        var command=List.of("cmd.exe","/c",maven,"-q","-f",root.resolve("work/v3/live-suite/pom.xml").toString(),"test","-Dtest="+suite);
        var builder=new ProcessBuilder(command).directory(root.resolve("work/v3/live-suite").toFile());
        builder.environment().put("DEEPSEEK_API_KEY",key);
        builder.environment().put("DEEPSEEK_BASE_URL",Objects.toString(audit.get("model-base-url"),"https://api.deepseek.com"));
        builder.environment().put("DEEPSEEK_MODEL",Objects.toString(audit.get("model"),"deepseek-v4-flash"));
        builder.environment().put("AUDIT_LIVE_AUTHORIZED","true");
        Files.createDirectories(root.resolve("work/v3"));
        Path log=root.resolve("work/v3/live-"+suite+".log");
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        int code=builder.start().waitFor();
        System.out.println("Live model check exit="+code+"; log="+root.relativize(log));
        System.exit(code);
    }
}
