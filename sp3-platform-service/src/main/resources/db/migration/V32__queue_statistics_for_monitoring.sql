-- EPIC-12: numbers for monitoring the two background queues (ingestion and indexing) across all tenants.
-- The workers already read across tenants through SECURITY DEFINER functions; this one only COUNTS and returns ages in seconds.
-- It returns no tenant id, document id, file name or any other identifier, so it is safe to call from the metrics code.

CREATE FUNCTION knowledge.queue_statistics()
RETURNS TABLE (
    ingestion_due                BIGINT,
    ingestion_oldest_due_seconds BIGINT,
    ingestion_running            BIGINT,
    ingestion_failed_last_hour   BIGINT,
    indexing_due                 BIGINT,
    indexing_oldest_due_seconds  BIGINT,
    indexing_failed_last_hour    BIGINT)
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
    SELECT
        (SELECT count(*) FROM knowledge.ingestion_jobs j WHERE j.status = 'QUEUED' AND j.next_attempt_at <= now()),
        (SELECT coalesce(max(floor(extract(epoch FROM now() - j.next_attempt_at)))::bigint, 0)
           FROM knowledge.ingestion_jobs j WHERE j.status = 'QUEUED' AND j.next_attempt_at <= now()),
        (SELECT count(*) FROM knowledge.ingestion_jobs j WHERE j.status = 'RUNNING'),
        (SELECT count(*) FROM knowledge.ingestion_jobs j WHERE j.status = 'FAILED' AND j.finished_at > now() - interval '1 hour'),
        (SELECT count(*) FROM knowledge.document_versions v
          WHERE v.processing_status = 'READY' AND coalesce(v.index_next_attempt_at, v.created_at) <= now()),
        (SELECT coalesce(max(floor(extract(epoch FROM now() - coalesce(v.index_next_attempt_at, v.created_at))))::bigint, 0)
           FROM knowledge.document_versions v
          WHERE v.processing_status = 'READY' AND coalesce(v.index_next_attempt_at, v.created_at) <= now()),
        (SELECT count(*) FROM knowledge.document_versions v
          WHERE v.processing_status = 'FAILED' AND v.index_attempts > 0 AND v.updated_at > now() - interval '1 hour');
$$;

COMMENT ON FUNCTION knowledge.queue_statistics() IS 'Counts and ages of the ingestion and indexing queues over all tenants (SECURITY DEFINER, no identifiers returned). For monitoring.';

REVOKE ALL ON FUNCTION knowledge.queue_statistics() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION knowledge.queue_statistics() TO ${app_role};
