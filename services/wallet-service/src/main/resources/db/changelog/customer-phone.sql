ALTER TABLE customers ADD COLUMN phone varchar(14);
ALTER TABLE customers ADD CONSTRAINT customer_phone_format CHECK (phone IS NULL OR phone ~ '^\+234[789][01][0-9]{8}$');
CREATE UNIQUE INDEX customer_phone_unique ON customers (phone) WHERE phone IS NOT NULL;
