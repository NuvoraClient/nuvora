UPDATE playbacks SET paused=$2,expires=statement_timestamp() + interval '45 seconds'
            WHERE id=$1 AND expires>statement_timestamp() RETURNING id
