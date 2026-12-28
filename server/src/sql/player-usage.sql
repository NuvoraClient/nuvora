SELECT count(*)::int AS total FROM playbacks p JOIN sessions s ON p.device=s.id
           WHERE s.account=$1 AND NOT p.paused AND s.expires>statement_timestamp() AND p.expires>statement_timestamp()
