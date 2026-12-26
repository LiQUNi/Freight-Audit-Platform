-- The immutable dependency query assembles JSON and hashes fixed source facts;
-- it performs no monetary arithmetic. PostgreSQL JIT startup dominated this
-- short query in the isolated ordinary-account workflow (see S02-A evidence).
-- Limit the setting to this function, preserving global PostgreSQL settings.
-- V35 has already been exercised in the isolated database; apply a forward
-- migration rather than rewriting its recorded checksum.
alter function audit_reconciliation_manifest(text,uuid) set jit=off;
