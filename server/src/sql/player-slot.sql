SELECT p.paused,p.connection,p.provider_key,p.connections FROM playbacks p
           WHERE p.id=$1 AND p.device=$2 AND p.expires>statement_timestamp() AND NOT p.capture
           AND (p.media IS NULL OR EXISTS (SELECT 1 FROM current_media m WHERE m.owner=$3 AND m.id=p.media AND m.visible))
           FOR UPDATE
