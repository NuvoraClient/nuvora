SELECT count(*)::int AS total, min(p.connections) AS cap
         FROM playbacks p JOIN sessions s ON p.device=s.id
         WHERE s.profile=$1 AND s.expires>statement_timestamp() AND p.expires>statement_timestamp()
         AND NOT p.paused AND p.provider_key=$2
