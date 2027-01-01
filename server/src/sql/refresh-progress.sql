-- A scheduled run may supersede the last queued attempt. Keep its actual
-- finish time and do not attribute old transfer counters to the new run.
WITH activity AS (
 SELECT c.id, c.label, c.last_error, j.state, j.phase, j.processed, j.downloaded,
   j.expected, j.started, j.finished, j.due, p.library_at, p.guide_at, p.missing_profile,
   CASE WHEN c.last_error IS NOT NULL THEN p.lease END AS backoff,
   greatest(c.refresh_finished,c.refreshed,c.guided,j.finished) AS completed,
   coalesce(p.lease>now() AND c.last_error IS NULL AND j.state IS DISTINCT FROM 'running',false) AS scheduled,
   EXISTS(SELECT FROM catalog_index_jobs i JOIN catalog_generations g ON g.id=i.generation WHERE g.connection=c.id) AS indexing
 FROM connection_refresh_plan p JOIN connections c USING(id)
 LEFT JOIN catalog_jobs j ON j.connection=c.id AND j.version=$1
), jobs AS (
 SELECT *,
   CASE WHEN scheduled THEN 'running' WHEN state IN ('queued','running','retry') THEN state
        WHEN last_error IS NOT NULL OR (state='failed' AND completed=finished) THEN 'failed'
        WHEN indexing THEN 'indexing' WHEN completed IS NULL THEN 'scheduled' ELSE 'done' END AS status,
   NOT scheduled AND (state='running' OR finished=completed) AS show_counts,
   CASE WHEN state='retry' THEN 'retry'
        WHEN missing_profile THEN 'assignment'
        WHEN library_at=guide_at THEN 'both'
        WHEN guide_at=least(library_at,guide_at) THEN 'guide'
        WHEN library_at IS NOT NULL THEN 'library' END AS next_kind,
   CASE WHEN state='retry' THEN due
        WHEN missing_profile THEN greatest('-infinity'::timestamptz,backoff)
        WHEN library_at IS NOT NULL OR guide_at IS NOT NULL
          THEN greatest(least(library_at,guide_at),backoff) END AS next_at
 FROM activity
)
SELECT jsonb_build_object('connection',id,'label',label,'state',status,
 'phase',CASE WHEN scheduled THEN 'Refreshing library' ELSE phase END,
 'processed',CASE WHEN show_counts THEN processed END,
 'downloaded',CASE WHEN show_counts THEN downloaded END,
 'expected',CASE WHEN show_counts THEN expected END,
 'elapsedMs',CASE WHEN show_counts THEN extract(epoch FROM (coalesce(finished,clock_timestamp())-started))*1000 END,
 'finishedAt',CASE WHEN status NOT IN ('queued','running') THEN completed END,
 'nextRunAt',CASE WHEN status NOT IN ('queued','running') AND isfinite(next_at) THEN next_at END,
 'nextRunKind',CASE WHEN status NOT IN ('queued','running') THEN next_kind END,
 'dueNow',coalesce(status NOT IN ('queued','running') AND next_at<=now(),false),
 'error',last_error)
FROM jobs WHERE status<>'scheduled' OR next_at IS NOT NULL
ORDER BY (status IN ('queued','running','indexing')) DESC,completed DESC NULLS LAST,id
