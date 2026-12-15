-- Target cluster (darp-target-pg): database ipd_restore and role darp_restorer. Idempotent.
\getenv restorer_pw LOCAL_TARGET_PG_PASSWORD

SELECT 'CREATE ROLE darp_restorer LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE'
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'darp_restorer') \gexec
SELECT format('ALTER ROLE darp_restorer PASSWORD %L', :'restorer_pw') \gexec

SELECT 'CREATE DATABASE ipd_restore' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'ipd_restore') \gexec

REVOKE ALL ON DATABASE postgres FROM PUBLIC;
REVOKE ALL ON DATABASE ipd_restore FROM PUBLIC;
GRANT CONNECT ON DATABASE ipd_restore TO darp_restorer;
