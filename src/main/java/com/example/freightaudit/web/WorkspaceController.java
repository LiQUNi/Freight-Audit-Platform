package com.example.freightaudit.web;

import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.http.*;

@Controller
public class WorkspaceController {
    private final WorkspaceApplicationService service;
    public WorkspaceController(WorkspaceApplicationService service){this.service=service;}

    @GetMapping({"/","/carriers","/rates","/warehouse","/bills","/upload","/tasks","/results","/claims","/history","/analysis","/admin","/organizations","/tariffs","/recovery","/relations","/cases","/alerts","/traces"})
    String home(HttpServletRequest req,Model model,@RequestParam(required=false) UUID run){ var home=service.home(req.getRequestURI(),run);
        model.addAttribute("modelAvailable",home.modelAvailable());model.addAttribute("nerAvailable",home.nerAvailable());
        model.addAttribute("datasets",home.datasets());return "index"; }

    @GetMapping("/api/workspace") @ResponseBody
    Map<String,Object> info(@RequestParam(required=false) UUID dataset){ return service.info(dataset); }

    @PostMapping("/admin/user") @PreAuthorize("hasRole('ADMIN')")
    String user(@RequestParam String username,@RequestParam boolean enabled,@RequestParam String role){ service.user(username,enabled,role); return "redirect:/admin"; }

    @PostMapping("/schedule") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    String schedule(@RequestParam UUID datasetId,@RequestParam boolean enabled){ service.schedule(datasetId,enabled); return "redirect:/tasks"; }

    @PostMapping("/carriers") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    String carrier(@RequestParam String code,@RequestParam String name){ service.carrier(code,name); return "redirect:/carriers"; }

    @GetMapping("/api/queue/{run}/page") @ResponseBody
    Map<String,Object> queuePage(@PathVariable UUID run,@RequestParam Map<String,String> filters,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="20") int limit){ return service.queuePage(run,filters,offset,limit); }

    @GetMapping("/api/queue/{run}/summary") @ResponseBody
    Map<String,Object> queueSummary(@PathVariable UUID run,@RequestParam Map<String,String> filters,
            @RequestParam(defaultValue="false") boolean charts){ return service.queueSummary(run,filters,charts); }

    @GetMapping("/api/queue/{run}") @ResponseBody
    Map<String,Object> queue(@PathVariable UUID run,@RequestParam Map<String,String> filters){ return service.queue(run,filters); }

    @GetMapping("/export/{run}") @ResponseBody
    ResponseEntity<String> export(@PathVariable UUID run,@RequestParam Map<String,String> filters)throws Exception{ var export=service.export(run,filters);
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename="+export.filename())
            .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8")).body(export.content()); }

    @PostMapping("/bulk/{run}") @ResponseBody @PreAuthorize("hasAnyRole('ADMIN','OWNER','REVIEWER')")
    Map<String,String> bulk(@PathVariable UUID run,@RequestBody Map<String,String> selected,@RequestParam Map<String,String> filters){ return service.bulk(run,selected,filters); }
}
