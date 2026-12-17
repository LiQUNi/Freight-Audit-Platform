-- JVM/database session time zones must not change a frozen dependency digest.
-- This only canonicalizes timestamptz serialization inside the identity query;
-- shipment business dates and pricing continue using their existing semantics.
alter function audit_reconciliation_manifest(text,uuid) set timezone='UTC';
