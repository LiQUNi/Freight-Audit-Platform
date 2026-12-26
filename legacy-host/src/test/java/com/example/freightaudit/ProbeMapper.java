package com.example.freightaudit;

import java.util.List;
import java.util.Map;

/** Test-only read probe: proves mapper statements run inside the tenant transaction. */
public interface ProbeMapper {
    String tenant();

    String actor();

    String currentUser();

    Integer backendPid();

    Integer datasetCount();

    List<Map<String, Object>> datasets();

    String datasetName(String id);
}
