ALTER TABLE merchant_wallets ADD COLUMN code varchar(32) UNIQUE CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{2,31}$');
ALTER TABLE merchant_wallets ADD COLUMN display_name varchar(100);
