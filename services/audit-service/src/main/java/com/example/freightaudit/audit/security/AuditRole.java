package com.example.freightaudit.audit.security;

/** Same JAR deployment role: all (single process), web (HTTP/document tasks/publisher) or worker (reconciliation consumer/recovery). */
public final class AuditRole {
    public static final String ALL="all",WEB="web",WORKER="worker";
    private AuditRole(){}
    public static String validate(String role){
        String value=role==null||role.isBlank()?ALL:role.trim().toLowerCase(java.util.Locale.ROOT);
        if(!java.util.Set.of(ALL,WEB,WORKER).contains(value))
            throw new IllegalArgumentException("audit.role 必须为 all、web 或 worker");
        return value;
    }
    public static boolean isWorker(String role){return WORKER.equals(validate(role));}
    public static boolean isWeb(String role){return WEB.equals(validate(role));}
    /** HTTP entry, original document tasks, batch recovery/schedule and user seed only run outside worker-only processes. */
    public static boolean runsWebComponents(String role){return !isWorker(role);}
    /** Reconciliation execution (DB poll or Rabbit consumer) is disabled on web-only processes. */
    public static boolean runsReconciliationExecution(String role){return !isWeb(role);}
    /** Outbox publishing belongs to web/all; worker-only processes consume and recover. */
    public static boolean runsOutboxPublisher(String role){return !isWorker(role);}
}
