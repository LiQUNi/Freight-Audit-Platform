package com.example.freightaudit.security;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.ui.Model;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;


@org.springframework.stereotype.Service

public class RegistrationApplicationService {
    private final IdentityDirectory identity;

    public RegistrationApplicationService(IdentityDirectory identity) {
        this.identity=identity;
    }

    
    public String form() { return "register"; }

    /** 注册：保留原用户名/密码校验文案与重复用户名的“不覆盖”语义；账号由 identity 创建。 */
    public String register( String username,
                     String password,
                     String confirmPassword,
                    Model model, RedirectAttributes redirect) {
        String name=username.strip();
        String error=null;
        if(!name.matches("[a-zA-Z0-9_]{3,32}")) {
            error="用户名需为 3 至 32 个英文字母、数字或下划线。";
        } else if(password.isBlank() || password.codePointCount(0,password.length())<8) {
            error="密码至少需要 8 个字符，不能全为空格。";
        } else if(password.getBytes(StandardCharsets.UTF_8).length>72) {
            error="密码过长，请将密码缩短至 72 个字节以内。";
        } else if(!password.equals(confirmPassword)) {
            error="两次输入的密码不一致，请重新输入。";
        } else if(Set.of("admin","reviewer","viewer").contains(name.toLowerCase(Locale.ROOT))) {
            error="该用户名已被使用，请更换用户名或直接登录。";
        } else {
            try{
                identity.register(name,name,password,UUID.randomUUID().toString());
            }catch(IdentityDeniedException denied){
                error=denied.getMessage();
            }
            if(error==null){
                redirect.addFlashAttribute("registeredName",name);
                return "redirect:/login";
            }
        }
        model.addAttribute("username",name);
        model.addAttribute("error",error);
        return "register";
    }
}
