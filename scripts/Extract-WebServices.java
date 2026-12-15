import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** One-time AST-preserving migration, not an application runtime dependency. */
class ExtractWebServices {
    record Edit(int start,int end,String text){}
    static final Set<String> IO=Set.of("Controller","RestController","RequestMapping","GetMapping","PostMapping","PutMapping","PatchMapping","DeleteMapping","ResponseBody","RequestParam","RequestBody","PathVariable","RequestPart","ModelAttribute");
    static final Set<String> ROUTES=Set.of("GetMapping","PostMapping","PutMapping","DeleteMapping","PatchMapping","RequestMapping");
    static final Path BASE=Path.of("src/main/java/com/example/freightaudit");
    public static void main(String[] args)throws Exception{
        var targets=new LinkedHashMap<String,String>();
        targets.put("AuditController","ingestion.AuditApplicationService");
        targets.put("WorkspaceController","web.WorkspaceApplicationService");
        targets.put("RecoveryController","dispute.RecoveryApplicationService");
        targets.put("TariffController","contract.TariffApplicationService");
        targets.put("OrganizationController","security.OrganizationApplicationService");
        targets.put("ContractExtraction","contract.ContractExtractionApplicationService");
        targets.put("ParcelImports","ingestion.ParcelImportApplicationService");
        targets.put("RegistrationController","security.RegistrationApplicationService");
        targets.put("DemoController","web.DemoApplicationService");
        Path backup=Path.of("work/r4/pre-service-extraction",LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(backup);
        var writes=new LinkedHashMap<Path,String>();
        for(var target:targets.entrySet()){
            String oldName=target.getKey(),relative=target.getValue();
            int dot=relative.lastIndexOf('.');String newName=relative.substring(dot+1),pkg="com.example.freightaudit."+relative.substring(0,dot);
            Path controller=BASE.resolve("web/"+oldName+".java"),service=BASE.resolve(relative.replace('.','/')+".java");
            if(Files.exists(service))throw new IllegalStateException("Refuse to overwrite "+service);
            String source=Files.readString(controller,StandardCharsets.UTF_8);
            Files.copy(controller,backup.resolve(controller.getFileName()));
            var compiler=ToolProvider.getSystemJavaCompiler();
            try(var manager=compiler.getStandardFileManager(null,null,StandardCharsets.UTF_8)){
                var task=(JavacTask)compiler.getTask(null,manager,null,List.of("-proc:none"),null,manager.getJavaFileObjects(controller));
                var unit=task.parse().iterator().next();var positions=Trees.instance(task).getSourcePositions();
                var type=(ClassTree)unit.getTypeDecls().stream().filter(t->t instanceof ClassTree c&&c.getSimpleName().contentEquals(oldName)).findFirst().orElseThrow();
                int classStart=(int)positions.getStartPosition(unit,type);
                int nameStart=source.indexOf("class "+oldName,classStart)+6;
                if(nameStart<6)throw new IllegalStateException("Class declaration not found");
                int opening=source.indexOf('{',nameStart);
                var edits=new ArrayList<Edit>();
                edits.add(new Edit(nameStart,nameStart+oldName.length(),newName));
                edits.add(new Edit((int)positions.getStartPosition(unit,unit.getPackageName()),(int)positions.getEndPosition(unit,unit.getPackageName()),pkg));
                edits.add(new Edit(classStart,classStart,"@org.springframework.stereotype.Service\n"));
                int importEnd=unit.getImports().isEmpty()?source.indexOf(';')+1:(int)positions.getEndPosition(unit,unit.getImports().getLast());
                edits.add(new Edit(importEnd,importEnd,"\nimport com.example.freightaudit.web.*;\n"));
                for(var annotation:type.getModifiers().getAnnotations())if(IO.contains(simple(annotation)))remove(edits,unit,positions,annotation);
                String prefix=source.substring(0,classStart)+"\nimport "+pkg+"."+newName+";\n";
                boolean nested=type.getMembers().stream().anyMatch(t->t instanceof ClassTree);
                if(nested)prefix+="import "+pkg+"."+newName+".*;\n";
                var wrapper=new StringBuilder(prefix).append(source,classStart,opening+1)
                    .append("\n    private final ").append(newName).append(" service;\n    public ").append(oldName).append('(').append(newName).append(" service){this.service=service;}\n");
                int delegated=0;
                for(var member:type.getMembers())if(member instanceof MethodTree method&&method.getBody()!=null){
                    int start=(int)positions.getStartPosition(unit,method),body=(int)positions.getStartPosition(unit,method.getBody());
                    if(method.getReturnType()==null){
                        int constructor=source.indexOf(oldName+"(",start);
                        if(constructor<start||constructor>body)throw new IllegalStateException("Constructor not found");
                        edits.add(new Edit(constructor,constructor+oldName.length(),newName));continue;
                    }
                    boolean mapped=method.getModifiers().getAnnotations().stream().anyMatch(a->ROUTES.contains(simple(a)));
                    boolean helper=method.getModifiers().getFlags().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC));
                    for(var annotation:method.getModifiers().getAnnotations())if(IO.contains(simple(annotation)))remove(edits,unit,positions,annotation);
                    for(var parameter:method.getParameters())for(var annotation:parameter.getModifiers().getAnnotations())if(IO.contains(simple(annotation)))remove(edits,unit,positions,annotation);
                    if(!mapped&&!helper)continue;
                    if(mapped&&!method.getModifiers().getFlags().contains(Modifier.PUBLIC)){
                        int at=(int)positions.getStartPosition(unit,method.getReturnType());edits.add(new Edit(at,at,"public "));
                    }
                    String signature=source.substring(start,body).replaceAll("@Transactional(?:\\([^)]*\\))?\\s*","");
                    wrapper.append("\n    ").append(signature.strip()).append("{ ");
                    if(!method.getReturnType().toString().equals("void"))wrapper.append("return ");
                    wrapper.append(helper?newName:"service").append('.').append(method.getName()).append('(')
                        .append(String.join(",",method.getParameters().stream().map(p->p.getName().toString()).toList())).append("); }\n");delegated++;
                }
                wrapper.append("}\n");
                edits.sort(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end).reversed());
                var serviceSource=new StringBuilder(source);
                for(var edit:edits)serviceSource.replace(edit.start(),edit.end(),edit.text());
                writes.put(service,serviceSource.toString());writes.put(controller,wrapper.toString());
                System.out.println(oldName+" -> "+pkg+"."+newName+" ("+delegated+" delegations)");
            }
        }
        for(var output:writes.entrySet()){Files.createDirectories(output.getKey().getParent());Files.writeString(output.getKey(),output.getValue(),StandardCharsets.UTF_8);}
        System.out.println("Backup: "+backup);
    }
    static String simple(AnnotationTree annotation){String name=annotation.getAnnotationType().toString();return name.substring(name.lastIndexOf('.')+1);}
    static void remove(List<Edit> edits,CompilationUnitTree unit,SourcePositions positions,Tree tree){edits.add(new Edit((int)positions.getStartPosition(unit,tree),(int)positions.getEndPosition(unit,tree),""));}
}
