CREATE TABLE sync_writers(
    owner integer REFERENCES profiles ON DELETE CASCADE,
    epoch uuid NOT NULL, writer uuid NOT NULL, sequence integer NOT NULL CHECK (sequence>0),
    fingerprint text NOT NULL, results jsonb NOT NULL,
    PRIMARY KEY(owner,epoch,writer)
  );
