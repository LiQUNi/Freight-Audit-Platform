package com.example.freightaudit.security;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import com.example.freightaudit.web.*;


@org.springframework.stereotype.Service

public class RegistrationApplicationService {
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder encoder;

    public RegistrationApplicationService(JdbcTemplate jdbc, BCryptPasswordEncoder encoder) {
        this.jdbc=jdbc;
        this.encoder=encoder;
    }

    
    public String form() { return "register"; }

    
    public String register( String username,
                     String password,
                     String confirmPassword,
                    Model model, RedirectAttributes redirect) {
        String name=username.strip();
        String error;
        if(!name.matches("[\\p{IsHan}a-zA-Z0-9_]{3,32}")) {
            error="用户名需为 3 至 32 个汉字、英文字母、数字或下划线。";
        } else if(password.isBlank() || password.codePointCount(0,password.length())<8) {
            error="密码至少需要 8 个字符，不能全为空格。";
        } else if(password.getBytes(StandardCharsets.UTF_8).length>72) {
            error="密码过长，请将密码缩短至 72 个字节以内。";
        } else if(!password.equals(confirmPassword)) {
            error="两次输入的密码不一致，请重新输入。";
        } else if(Set.of("admin","reviewer","viewer").contains(name.toLowerCase(Locale.ROOT)) ||
                jdbc.queryForObject("select audit_register_account(?,?)",Integer.class,name,encoder.encode(password))==0) {
            error="该用户名已被使用，请更换用户名或直接登录。";
        } else {
            redirect.addFlashAttribute("registeredName",name);
            return "redirect:/login";
        }
        model.addAttribute("username",name);
        model.addAttribute("error",error);
        return "register";
    }
}
