-- V3-06：四域运行账号与最小权限（幂等）。
-- 由 roles-migrate 容器在四域 migrator 与 host-migrate 完成后执行；
-- 运行账号非 owner/非 superuser/非 BYPASSRLS/非 CREATEDB/非 CREATEROLE。
\set ON_ERROR_STOP on

\connect identity
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD %L', 'identity_runtime', :'identity_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'identity_runtime') \gexec
ALTER ROLE identity_runtime PASSWORD :'identity_pw';
GRANT USAGE ON SCHEMA public TO identity_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO identity_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO identity_runtime;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO identity_runtime;
REVOKE ALL ON DATABASE identity FROM PUBLIC;
GRANT CONNECT ON DATABASE identity TO identity_runtime;

\connect document
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD %L', 'document_runtime', :'document_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'document_runtime') \gexec
ALTER ROLE document_runtime PASSWORD :'document_pw';
GRANT USAGE ON SCHEMA public TO document_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO document_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO document_runtime;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO document_runtime;
REVOKE ALL ON DATABASE document FROM PUBLIC;
GRANT CONNECT ON DATABASE document TO document_runtime;

\connect audit
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD %L', 'audit_runtime', :'audit_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'audit_runtime') \gexec
ALTER ROLE audit_runtime PASSWORD :'audit_pw';
GRANT USAGE ON SCHEMA public TO audit_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO audit_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO audit_runtime;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO audit_runtime;
REVOKE ALL ON DATABASE audit FROM PUBLIC;
GRANT CONNECT ON DATABASE audit TO audit_runtime;

\connect dispute
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD %L', 'dispute_runtime', :'dispute_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'dispute_runtime') \gexec
ALTER ROLE dispute_runtime PASSWORD :'dispute_pw';
GRANT USAGE ON SCHEMA public TO dispute_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO dispute_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO dispute_runtime;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO dispute_runtime;
REVOKE ALL ON DATABASE dispute FROM PUBLIC;
GRANT CONNECT ON DATABASE dispute TO dispute_runtime;

\connect platform
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
-- host_runtime 由 host-migrate 的 RuntimeDatabaseProvisioner 创建并按白名单授权；
-- 此处只核对其存在与非特权属性（不跨库授予任何其他域权限）。
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'host_runtime') THEN
    RAISE EXCEPTION 'host_runtime 尚未由 host-migrate 创建';
  END IF;
END $$;
REVOKE ALL ON DATABASE platform FROM PUBLIC;
GRANT CONNECT ON DATABASE platform TO host_runtime;
REVOKE ALL ON DATABASE postgres FROM PUBLIC;
