ALTER TABLE profiles ADD COLUMN identity uuid UNIQUE NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE profiles ADD COLUMN created_for integer UNIQUE REFERENCES accounts ON DELETE SET NULL;
UPDATE profiles p SET created_for=x.account FROM profile_access x WHERE x.profile=p.id AND x.account=p.id;
