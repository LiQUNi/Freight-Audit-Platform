package com.example.freightaudit.web;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.reconciliation.UpsAuditEngine;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.ui.Model;
import jakarta.servlet.http.HttpSession;
import java.nio.file.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;


import com.example.freightaudit.web.DemoApplicationService;
@Controller
public class DemoController {
    private final DemoApplicationService service;
    public DemoController(DemoApplicationService service){this.service=service;}

    @GetMapping("/demo")
    String demo(HttpSession session,Model model,jakarta.servlet.http.HttpServletRequest request) throws Exception{ return service.demo(session,model,request); }

    @PostMapping("/demo/register")
    String register(@RequestParam String tracking,HttpSession session) throws Exception{ return service.register(tracking,session); }
}
