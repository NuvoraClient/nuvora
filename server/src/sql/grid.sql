SELECT starts+c.delta AS start,ends+c.delta AS stop,title,description,nullif(artwork IS NOT NULL,false) AS "hasArtwork",c.archive_days AS "archiveDays" FROM programmes
      WHERE playlist=c.playlist AND channel=c.provider
AND starts>c.instant-604800 AND starts<c.instant+10800 AND ends>c.instant
      ORDER BY starts LIMIT 48
