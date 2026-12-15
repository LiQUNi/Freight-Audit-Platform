package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.AuditStore;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;


import com.example.freightaudit.security.OrganizationApplicationService;
@RestController
@RequestMapping("/api/organizations")
public class OrganizationController {
    private final OrganizationApplicationService service;
    public OrganizationController(OrganizationApplicationService service){this.service=service;}

    @GetMapping
    public Map<String,Object> list(Principal user,HttpServletRequest req){ return service.list(user,req); }

    @PostMapping("/create") public Map<String,String> create(@RequestParam String name,Principal user){ return service.create(name,user); }

    @PostMapping("/switch")
    public Map<String,Boolean> change(@RequestParam String space,Principal user,HttpServletRequest req){ return service.change(space,user,req); }

    @PostMapping("/invite") @PreAuthorize("hasRole('MANAGER')")
    public Map<String,String> invite(@RequestParam String username,@RequestParam String role,Principal actor){ return service.invite(username,role,actor); }

    @PostMapping("/join") public Map<String,String> join(@RequestParam String code,Principal actor){ return service.join(code,actor); }

    @PostMapping("/remove") @PreAuthorize("hasRole('MANAGER')")
    public Map<String,Boolean> remove(@RequestParam String username,Principal actor){ return service.remove(username,actor); }
}
