ALTER TABLE customers ADD COLUMN handle varchar(32);
ALTER TABLE customers ADD CONSTRAINT customer_handle_format CHECK (handle IS NULL OR handle ~ '^[a-z0-9][a-z0-9_]{5,31}$');
CREATE UNIQUE INDEX customer_handle_unique ON customers (lower(handle)) WHERE handle IS NOT NULL;
