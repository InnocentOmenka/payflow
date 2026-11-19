# ADR004: explicit identity and durable risk boundaries

The new customer platform uses an independent local Keycloak realm and audience;
existing merchant tokens and authorization policies remain unchanged. Both Gateway
and wallet validate signature, issuer, lifetime, audience, authorized client and role.
The portal uses PKCE, not direct password grant. A dedicated machine client may read
metrics but cannot inherit ADMIN authority from a realm-role claim. Subject identity
is `(issuer,sub)`, never email or a forwarded caller header.

Real Keycloak tests caught three import details: email-as-username affects login;
CUSTOMER must be a composite of the realm's actual default role; explicit custom
scopes need the basic subject mapper. The strict existing JWT validator was retained,
not weakened to accept a token missing sub. See [Keycloak upgrade documentation](https://www.keycloak.org/docs/latest/upgrading/index.html)
and [protocol mappers](https://www.keycloak.org/admin-api/protocol-mappers).

Guardian denials must survive rollback of the financial transaction. Initial real
concurrency testing exhausted a single ten-connection pool when every financial
transaction waited for a REQUIRES_NEW audit connection. A separate bounded
2-connection audit pool now commits risk decisions and their outbox atomically;
financial postings remain on the primary10-connection transaction. Per-replica
capacity planning must include both pools. No distributed transaction is introduced.

Alternatives rejected: custom password tables; treating email as owner ID; extending
old merchant role claims implicitly; recording a denial in the transaction being
rolled back; silently allowing operations when Redis/audit storage is unavailable.
