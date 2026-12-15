-- DB ipd only: darp_writer_test may INSERT (proves writable-account detection, FR-03).
-- No SELECT. Sequence USAGE is needed so INSERTs into bigserial tables can draw ids.
GRANT USAGE ON SCHEMA public TO darp_writer_test;
GRANT INSERT ON ALL TABLES IN SCHEMA public TO darp_writer_test;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO darp_writer_test;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT INSERT ON TABLES TO darp_writer_test;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE ON SEQUENCES TO darp_writer_test;
