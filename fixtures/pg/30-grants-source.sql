-- Run once per source database (core, ipd). Reader: SELECT only. Writer test (ipd only): INSERT.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO darp_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO darp_reader;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO darp_reader;
