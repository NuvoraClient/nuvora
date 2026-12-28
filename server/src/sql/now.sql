(SELECT starts+c.delta AS start,ends+c.delta AS stop,title,description,nullif(artwork IS NOT NULL,false) AS "hasArtwork",c.archive_days AS "archiveDays" FROM programmes
WHERE playlist=c.playlist AND channel=c.provider AND starts BETWEEN c.instant-604800 AND c.instant AND ends>c.instant
ORDER BY starts DESC LIMIT 1)
      UNION ALL
      (SELECT starts+c.delta,ends+c.delta,title,description,nullif(artwork IS NOT NULL,false),c.archive_days FROM programmes
WHERE playlist=c.playlist AND channel=c.provider AND starts>c.instant
ORDER BY starts LIMIT 1)
