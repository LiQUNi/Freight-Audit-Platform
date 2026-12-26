package com.example.freightaudit.web;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;


import com.example.freightaudit.security.RegistrationApplicationService;
@Controller
public class RegistrationController {
    private final RegistrationApplicationService service;
    public RegistrationController(RegistrationApplicationService service){this.service=service;}

    @GetMapping("/register")
    String form(){ return service.form(); }

    @PostMapping("/register")
    String register(@RequestParam(defaultValue="") String username,
                    @RequestParam(defaultValue="") String password,
                    @RequestParam(defaultValue="") String confirmPassword,
                    Model model, RedirectAttributes redirect){ return service.register(username,password,confirmPassword,model,redirect); }
}
