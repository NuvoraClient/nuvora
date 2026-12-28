INSERT INTO playbacks(device,expires,media,provider_key,connections,capture,addon)
         VALUES($1,statement_timestamp() + interval '45 seconds',$2,$3,$4,$5,$6) RETURNING id
