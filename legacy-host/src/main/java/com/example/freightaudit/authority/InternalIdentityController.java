package com.example.freightaudit.authority;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 过渡 authority 内部端点：原样转发 identity（03-C 起不再由宿主裁决），document 可继续复用该路径。 */
@RestController
@RequestMapping("/internal/identity")
public class InternalIdentityController {
    private final IdentityAuthority authority;
    public InternalIdentityController(IdentityAuthority authority){this.authority=authority;}

    @PostMapping("/verify")
    public ResponseEntity<Map<String,Object>> verify(@RequestBody(required=false) String body){
        try{
            return ResponseEntity.ok(authority.verify(body));
        }catch(InternalCallException failure){
            var out=new java.util.LinkedHashMap<String,Object>();
            out.put("schemaVersion","1.0");
            out.put("decision","DENY");
            out.put("reasonCode",failure.code());
            out.put("message",failure.getMessage());
            return ResponseEntity.status(failure.status()).body(out);
        }catch(IllegalArgumentException failure){
            return ResponseEntity.status(401).body(Map.of("schemaVersion","1.0","decision","DENY",
                "reasonCode","UNAUTHENTICATED","message","复核请求不是有效 JSON"));
        }
    }
}
