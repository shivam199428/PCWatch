-- PCWatch PostgreSQL 18.x Production Role & Database Initialization
-- Run as PostgreSQL superuser (postgres) prior to running Flyway migrations.

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_migrator') THEN
        CREATE ROLE pcwatch_migrator LOGIN PASSWORD 'REPLACE_WITH_STRONG_MIGRATOR_PASSWORD';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        CREATE ROLE pcwatch_app LOGIN PASSWORD 'REPLACE_WITH_STRONG_APP_PASSWORD';
    END IF;
END $$;

-- Create database owned by pcwatch_migrator (execute outside transaction block if running via psql)
-- CREATE DATABASE pcwatch OWNER pcwatch_migrator ENCODING 'UTF8';

\connect pcwatch
ALTER SCHEMA public OWNER TO pcwatch_migrator;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO pcwatch_app;
