package com.example.freightaudit;

import com.example.freightaudit.analytics.CarrierStatistics;
import com.example.freightaudit.reconciliation.UpsAuditEngine;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StatisticsParityTest {
    @Test void frozenPythonStatisticsMatchAllScoresFlagsAndChannelFields() throws Exception {
        var input=Json.parse(Files.readString(Path.of("fixtures/upstream/dataset.json")));
        var expected=Json.parse(Files.readString(Path.of("fixtures/upstream/statistics.json")));
        var actual=Json.object(new CarrierStatistics().analyze(new UpsAuditEngine().audit(input)));
        expected.path("zScores").fields().forEachRemaining(entry->assertEquals(entry.getValue().asDouble(),actual.path("zScores").path(entry.getKey()).asDouble(),0.0000001,entry.getKey()));
        Set<String> before=new TreeSet<>(),after=new TreeSet<>();expected.path("flagged").forEach(r->before.add(r.asText()));actual.path("flagged").forEach(r->after.add(r.asText()));
        assertEquals(before,after);
        Map<String,String> names=Map.of("count","total_shipments","mean","avg_dollar_variance","standardDeviation","std_dollar_variance","outliers","outlier_count","outlierRatePct","outlier_rate_pct","maxOvercharge","max_overcharge");
        expected.path("channels").fields().forEachRemaining(entry->{
            var channel=actual.path("channels").path(entry.getKey()+":USD");assertFalse(channel.isMissingNode());
            names.forEach((javaName,pythonName)->assertEquals(entry.getValue().path(pythonName).asDouble(),channel.path(javaName).asDouble(),0.0000001,entry.getKey()+":"+pythonName));
            assertEquals(Json.s(entry.getValue(),"diagnosis"),Json.s(channel,"diagnosis"));
        });
        Files.createDirectories(Path.of("reports/parity"));
        Files.writeString(Path.of("reports/parity/statistics.json"),Json.write(Map.of("zScoresChecked",expected.path("zScores").size(),"flaggedCount",before.size(),"channelGroupsChecked",expected.path("channels").size(),"predictions",actual)));
    }
}
