-- Source cluster (darp-source-pg): databases core and ipd, roles darp_reader and darp_writer_test.
-- Idempotent. Passwords come from the container environment via \getenv; they are never echoed.
-- Keep the ALTER ROLE statements (which carry the password) out of pg_stat_statements.
SET pg_stat_statements.track_utility = off;
\getenv reader_pw LOCAL_SOURCE_PG_PASSWORD
\getenv writer_pw LOCAL_WRITER_TEST_PG_PASSWORD

SELECT 'CREATE ROLE darp_reader LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE'
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'darp_reader') \gexec
SELECT format('ALTER ROLE darp_reader PASSWORD %L', :'reader_pw') \gexec

SELECT 'CREATE ROLE darp_writer_test LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE'
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'darp_writer_test') \gexec
SELECT format('ALTER ROLE darp_writer_test PASSWORD %L', :'writer_pw') \gexec

SELECT 'CREATE DATABASE core' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'core') \gexec
SELECT 'CREATE DATABASE ipd'  WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'ipd') \gexec

REVOKE ALL ON DATABASE postgres FROM PUBLIC;
REVOKE ALL ON DATABASE core FROM PUBLIC;
REVOKE ALL ON DATABASE ipd FROM PUBLIC;
GRANT CONNECT ON DATABASE core TO darp_reader;
GRANT CONNECT ON DATABASE ipd TO darp_reader, darp_writer_test;
