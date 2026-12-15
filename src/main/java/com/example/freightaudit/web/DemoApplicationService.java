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
import com.example.freightaudit.web.*;


@org.springframework.stereotype.Service

public class DemoApplicationService {
    private final UpsAuditEngine engine;
    private final Clock clock;
    public DemoApplicationService(UpsAuditEngine engine,Clock clock) {this.engine=engine;this.clock=clock;}
    
    public String demo(HttpSession session,Model model,jakarta.servlet.http.HttpServletRequest request) throws Exception {
        model.addAttribute("demoOnly",request.isUserInRole("DEMO"));
        var input=parse(Files.readString(Path.of("fixtures/upstream/dataset.json")));
        var results=engine.audit(input);
        LocalDate latest=results.stream().map(r->LocalDate.parse(r.scanDate())).max(Comparator.naturalOrder()).orElseThrow();
        long shift=ChronoUnit.DAYS.between(latest,LocalDate.now(clock).minusDays(3));
        Set<String> sent=sent(session);
        List<Object> rows=new ArrayList<>();
        for(var result:results) {
            var row=object(result);
            row.put("scanDate",LocalDate.parse(result.scanDate()).plusDays(shift).toString());
            row.put("disputeStatus",sent.contains(result.trackingId())?"DISPUTE_SENT":"PENDING_REVIEW");rows.add(row);
        }
        model.addAttribute("rows",rows);return "demo";
    }
    @SuppressWarnings("unchecked")
    private Set<String> sent(HttpSession session) {
        synchronized(session) {
            if(session.getAttribute("demoSent")==null) session.setAttribute("demoSent",java.util.concurrent.ConcurrentHashMap.<String>newKeySet());
            return (Set<String>)session.getAttribute("demoSent");
        }
    }
    
    public String register( String tracking,HttpSession session) throws Exception {
        var input=parse(Files.readString(Path.of("fixtures/upstream/dataset.json")));
        if(engine.audit(input).stream().noneMatch(r->r.trackingId().equals(tracking)&&r.recoverable().signum()>0)) throw new IllegalArgumentException("找不到可登记的演示运单");
        sent(session).add(tracking);return "redirect:/demo";
    }
}
