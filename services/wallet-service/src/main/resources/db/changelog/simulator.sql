-- This table represents the explicitly simulated provider, never real settlement evidence.
CREATE TABLE fake_provider_transactions (
 reference varchar(100) PRIMARY KEY,
 amount bigint NOT NULL CHECK(amount>0),
 email varchar(254) NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('pending','success','failed')),
 created_at timestamptz NOT NULL DEFAULT now()
);
