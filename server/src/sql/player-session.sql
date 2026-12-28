SELECT id FROM sessions WHERE profile=$1 AND digest=$2
         AND expires>statement_timestamp() AND access_expires>statement_timestamp() FOR SHARE
