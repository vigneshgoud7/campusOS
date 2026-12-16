-- Works for new clusters and already-initialized Phase 2 volumes.
\getenv migration_password CAMPUSOS_MIGRATION_PASSWORD
SELECT format('CREATE ROLE campusos_migrator LOGIN PASSWORD %L', :'migration_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'campusos_migrator')
\gexec
GRANT CREATE ON DATABASE campusos TO campusos_migrator;
CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;
