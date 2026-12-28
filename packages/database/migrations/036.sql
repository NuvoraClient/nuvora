ALTER TABLE profile_access ADD COLUMN can_record boolean NOT NULL DEFAULT false;
UPDATE profile_access x SET can_record=a.admin OR a.can_record FROM accounts a WHERE a.id=x.account;
ALTER TABLE audit ADD COLUMN resource integer;
