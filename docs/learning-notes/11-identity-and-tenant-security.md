# 11 — Keycloak, JWT validation, memberships, and tenant authorization

## What and why

Keycloak authenticates identities and issues signed access tokens. PayFlow decides whether that identity may act on a specific merchant/payment **now**. A valid signature, username, client role, UUID or body merchantId alone cannot establish database ownership. Authentication and business authorization are separate boundaries.

History: Keycloak `854d496`; fail-closed JWT `948cdbc`; membership persistence `bc93ee5`; platform administration/audit `85445ae`; tenant Payment ownership `c3d8099`. The earlier all-business-denied stage was intentional and is no longer the final Payment policy.

## Identity configuration, OAuth and OIDC

[infra/keycloak/payflow-realm.json](../../infra/keycloak/payflow-realm.json) defines public `payflow-portal` and `payflow-platform-console` Authorization Code clients requiring PKCE S256. Portal callback is `http://localhost:8181/callback`, console callback `http://localhost:8182/callback`. Password/direct grants are disabled. The committed realm has `registrationAllowed: false`: no open self-registration flow is configured. Live state can diverge from import JSON; do not reimport/reset a live realm to synchronize notes.

OAuth2 delegates API access; OIDC adds identity/login semantics. The ID token is for the client login; API calls use an access token. PKCE binds authorization-code redemption to a generated verifier, mitigating intercepted codes for public clients without a secret. `state` binds the browser response to the initiating request. JWKS publishes public verification keys; it does not expose signing private keys. JWT claims are readable data; signatures establish integrity, not confidentiality.

API audience clients: `payflow-payment-api`, `payflow-merchant-api`; machine client `payflow-payment-service` uses client credentials and the resolver scope. No new authentication system was added by Gateway.

## Framework verification and application policy


Source: [shared/security-support/src/main/java/com/innocodes/payflow/security/KeycloakAccessTokens.java](../../shared/security-support/src/main/java/com/innocodes/payflow/security/KeycloakAccessTokens.java) (lines 36–52; excerpt).

<!-- excerpt: shared/security-support/src/main/java/com/innocodes/payflow/security/KeycloakAccessTokens.java:36:52 -->
```java
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(new RestTemplate(factory)).build();
        OAuth2TokenValidator<Jwt> contract = jwt -> {
            if (jwt.getAudience() == null || !jwt.getAudience().contains(audience) || !"Bearer".equals(jwt.getClaimAsString("typ"))
                    || jwt.getIssuedAt() == null || jwt.getExpiresAt() == null
                    || jwt.getIssuedAt().isAfter(Instant.now().plusSeconds(30))
                    || !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid access-token claims", null));
            }
            return OAuth2TokenValidatorResult.success();
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ofSeconds(30)), new JwtIssuerValidator(issuer), contract));
        return token -> {
            Jwt verified = decoder.decode(token);
            // Nimbus normalizes some primitive claims (for example numeric sub -> text).
```


`ResourceServerJwtConfiguration.payflowJwtDecoder()` injects issuer, JWKS and audience. `KeycloakAccessTokens.decoder()` restricts RS256, checks signature, issuer, expiration/not-before, issued-at shape/time, audience and Bearer type, then strict raw claim shape. The configured JWKS URL may differ from the canonical issuer transport address. Do not disable issuer validation to fix networking.

`ResourceServerHttpSecurity.configure()` creates stateless bearer security: no form login, HTTP Basic, session/request cache or broad CORS approval. CSRF is disabled for this bearer API design; it is not a blanket rule for cookie-authenticated browser apps. `BearerTokenAuthenticationFilter` validates bearer credentials before authorization/MVC. Shared converters expose only approved audience-specific client roles and scopes. Wrong-audience realm roles are not substitutes.

`MerchantPaymentAuthorization.allowed()/require()` additionally enforces portal azp, Payment audience, nonblank subject, Bearer type, operation scope and `merchant-admin`/`merchant-operator`. Both corresponding database membership roles may create/read within lifecycle policy.

## Merchant lifecycle and administrative memberships

Merchant registration/profile/list/lifecycle controllers and application services exist. Their business endpoints remain denied by current `SecurityConfig`; a controller route is not automatically an accessible onboarding API. Trusted test/application fixtures can call MerchantService.register/activate; user self-service onboarding is not implemented.


Source: [services/merchant-service/src/main/java/com/innocodes/payflow/merchant/enums/MerchantStatus.java](../../services/merchant-service/src/main/java/com/innocodes/payflow/merchant/enums/MerchantStatus.java) (lines 3–14; excerpt).

<!-- excerpt: services/merchant-service/src/main/java/com/innocodes/payflow/merchant/enums/MerchantStatus.java:3:14 -->
```java
public enum MerchantStatus {
    PENDING, ACTIVE, SUSPENDED, CLOSED;

    public boolean canTransitionTo(MerchantStatus target) {
        return switch (this) {
            case PENDING -> target == ACTIVE || target == CLOSED;
            case ACTIVE -> target == SUSPENDED || target == CLOSED;
            case SUSPENDED -> target == ACTIVE || target == CLOSED;
            case CLOSED -> false;
        };
    }
}
```


Merchant UUID (`id`) identifies its profile row; readable merchantId (`MER-...`) is the Payment identifier. Membership ties exact opaque `(issuer, subject)` to merchant_uuid; it is globally unique even after revocation. No email/username inference or current multi-merchant binding model exists.

| Membership API on Merchant port 8086 | Success | Boundary |
| --- | --- | --- |
| POST `/api/v1/merchants/{merchantId}/memberships` | 201 | merchantId here is **UUID**; platform only |
| GET same collection | 200 | bounded page/size |
| PUT `.../{membershipId}` | 200 | expected version + new role |
| POST `.../{membershipId}/revoke` | 200 | expected version; logical revocation |

Only exact `payflow-platform-console` client + Merchant audience + `platform-admin` client role + `merchant.bindings.manage` scope can manage memberships. `PlatformAuthorization.require()` repeats policy at the application boundary before existence lookups. A merchant admin is not a platform admin. The first MERCHANT_ADMIN is established through trusted platform administration, not self-assignment by an arbitrary authenticated user. No self-service first-owner bootstrap, approval UI, transfer, hard delete, or reactivation API is implemented.


Source: [services/merchant-service/src/main/java/com/innocodes/payflow/merchant/membership/MembershipAdministrationService.java](../../services/merchant-service/src/main/java/com/innocodes/payflow/merchant/membership/MembershipAdministrationService.java) (lines 32–43; excerpt).

<!-- excerpt: services/merchant-service/src/main/java/com/innocodes/payflow/merchant/membership/MembershipAdministrationService.java:32:43 -->
```java
    public MembershipResponse create(UUID merchantId, CreateMembershipRequest request) {
        var actor = authorization.require(); // Before lookup, including missing-target checks.
        if (!actor.issuer().equals(request.issuer())) throw new MembershipRequestException();
        lockMerchant(merchantId);
        var membership = new MerchantMembership(UUID.randomUUID(), merchantId, request.issuer(), request.subject(),
                request.role(), actor.issuer(), actor.subject(), Instant.now());
        memberships.saveAndFlush(membership);
        audit.append("GRANTED", membership, null, actor);
        // A uniqueness violation escapes this transaction; never query in an aborted transaction.
        return MembershipResponse.from(membership);
    }

```


Updates/revocation lock Merchant first, parent-scope membership, check expected @Version, flush, and append audit atomically. Unknown/immutable request fields are rejected. `merchant_membership_audit` records GRANTED/ROLE_CHANGED/REVOKED with actor and versions; triggers reject ordinary update/delete/truncate, not privileged tampering. Idempotent no-op mutations with current version add no false audit event. Revoked bindings remain reserved.

## Merchant controller catalog: implemented does not mean permitted

The following routes exist in `MerchantController`, but current Merchant security denies all of them, including valid platform callers. The described DTO/domain behavior remains usable through trusted application fixtures and covered by tests; it is not a currently available self-service API.

| Method and controller path | Implemented responsibility |
| --- | --- |
| POST `/api/v1/merchants` | Register profile; controller returns 201; new merchant starts PENDING |
| GET `/api/v1/merchants/{id}` | Retrieve by UUID |
| GET `/api/v1/merchants/by-identifier/{merchantId}` | Retrieve by readable ID |
| GET `/api/v1/merchants` | Bounded pagination, status/search filtering and stable ordering |
| PUT `/api/v1/merchants/{id}/profile` | Profile edit with expected version |
| POST `/api/v1/merchants/{id}/activate` | Allowed domain transition with expected version |
| POST `/api/v1/merchants/{id}/suspend` | ACTIVE to SUSPENDED |
| POST `/api/v1/merchants/{id}/close` | Terminal lifecycle transition |


Source: [services/merchant-service/src/main/java/com/innocodes/payflow/merchant/controller/MerchantController.java](../../services/merchant-service/src/main/java/com/innocodes/payflow/merchant/controller/MerchantController.java) (lines 27–33; excerpt).

<!-- excerpt: services/merchant-service/src/main/java/com/innocodes/payflow/merchant/controller/MerchantController.java:27:33 -->
```java
    @PostMapping
    public ResponseEntity<MerchantResponse> register(@Valid @RequestBody RegisterMerchantRequest request) {
        MerchantResponse response = service.register(request);
        return ResponseEntity.created(ServletUriComponentsBuilder.fromCurrentRequest().path("/{id}")
                .buildAndExpand(response.id()).toUri()).body(response);
    }

```

Source: [services/merchant-service/src/main/java/com/innocodes/payflow/merchant/dto/request/RegisterMerchantRequest.java](../../services/merchant-service/src/main/java/com/innocodes/payflow/merchant/dto/request/RegisterMerchantRequest.java) (lines 6–18; excerpt).

<!-- excerpt: services/merchant-service/src/main/java/com/innocodes/payflow/merchant/dto/request/RegisterMerchantRequest.java:6:18 -->
```java
public record RegisterMerchantRequest(
        @NotBlank @Size(max = 100) @Pattern(regexp = "MER-[A-Z0-9]+(-[A-Z0-9]+)*") String merchantId,
        @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\p{Cntrl}]*", message = "must not contain control characters") String businessName,
        @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[^\\s\\p{Cntrl}]*", message = "must not contain whitespace or control characters") String businessEmail,
        @Pattern(regexp = "\\+?[0-9]{7,15}", message = "must contain 7 to 15 digits with an optional leading +") String contactPhone
) {
    public RegisterMerchantRequest {
        merchantId = merchantId == null ? null : merchantId.strip().toUpperCase(Locale.ROOT);
        businessName = businessName == null ? null : businessName.strip();
        businessEmail = businessEmail == null ? null : businessEmail.strip().toLowerCase(Locale.ROOT);
        contactPhone = contactPhone == null ? null : contactPhone.strip();
    }
}
```

`RegisterMerchantRequest` normalizes readable ID/name/email/phone, limits lengths, checks email and phone shape, and rejects control characters. Merchant stores unique identifier/email and starts PENDING. `UpdateMerchantProfileRequest` requires a nonnegative expected version; `MerchantStatusRequest` carries that version. `MerchantService` rejects stale state, scopes pagination and updates webhook configuration when lifecycle changes.

Implemented webhook controller routes GET/PUT `/api/v1/merchants/{id}/webhook`, POST `.../webhook/replay`, and dev-only POST `.../webhook/secrets` are likewise denied by the current HTTP security chain. The dev provisioning controller also requires its explicit profile/property and loopback caller before a one-time secret response. Their existence is not permission to enable them during Kubernetes migration.

Membership grant takes issuer (max 512), subject (max 255), and one supported role. Update takes expected version and role; revoke takes expected version. Target issuer/subject/merchant and actor are not editable request fields. Unknown fields fail validation instead of silently changing identity. No existing API lets an arbitrary merchant user establish their own first administrator.

## Machine-to-machine resolver and Payment ownership

Payment's `MerchantAccessClient` uses Spring's authorized-client manager with client-credentials grant, existing private secret and scope `merchant.access.resolve`. It may reuse a machine token until expiry; it **never caches membership decisions**. Missing secret permits process startup but HTTP ownership-dependent operations fail closed with 503.

Merchant internal POST `/internal/v1/merchant-access/resolve` accepts user issuer/subject only from the validated `payflow-payment-service` machine identity with Merchant audience, `access-resolver` role and exact scope. It is not exposed by Gateway. Payment does not forward the human token as a machine credential across API audiences.


Source: [services/merchant-service/src/main/java/com/innocodes/payflow/merchant/access/MerchantAccessService.java](../../services/merchant-service/src/main/java/com/innocodes/payflow/merchant/access/MerchantAccessService.java) (lines 30–39; excerpt).

<!-- excerpt: services/merchant-service/src/main/java/com/innocodes/payflow/merchant/access/MerchantAccessService.java:30:39 -->
```java
    public Access resolve(MerchantAccessRequest request) {
        authorization.require();
        if (!issuer.equals(request.issuer())) throw denied();
        var membership = memberships.findByIssuerAndSubject(request.issuer(), request.subject())
                .filter(m -> m.isActive()).orElseThrow(MerchantAccessService::denied);
        var merchant = merchants.findById(membership.getMerchantId()).orElseThrow(MerchantAccessService::denied);
        if (merchant.getStatus() != MerchantStatus.ACTIVE && merchant.getStatus() != MerchantStatus.SUSPENDED) throw denied();
        return new Access(request.issuer(), request.subject(), merchant.getId(), merchant.getMerchantId(),
                membership.getRole(), merchant.getStatus());
    }
```


Payment checks resolved body merchant ID before creation and scopes reads by UUID+merchant. ACTIVE permits create/read; SUSPENDED read only; CLOSED/PENDING and revoked/absent membership deny. Membership is re-read for replay as well as new requests. A request authorized just before revocation may finish; no distributed cancellation guarantee is claimed.

## Fail-closed HTTP outcomes and lessons

| Condition | Response |
| --- | --- |
| Missing/invalid/expired/wrong-audience bearer | 401 |
| Wrong client/role/scope; revoked/unbound user; invalid lifecycle/body merchant | 403 |
| Missing or other-tenant payment | same generic 404 |
| Token endpoint/transport failure, absent machine secret or invalid resolver response | 503; no authorized Payment write |

Resolver client has 2s connect/3s read timeout, no redirects, strict response identity validation, sanitized errors. Security context actor fields come from validated JWT, never client headers. Tests cover unexpired-token revocation, cross-tenant access, lifecycle and dependency failure in the lifecycle/client suite. Detailed 124-test historical selection is in [services/payment-service/TENANT-AUTHORIZATION.md](../../services/payment-service/TENANT-AUTHORIZATION.md).

Live login initially encountered wrong credentials and missing token/role capabilities; the earlier session approved additive subject-mapper/role repairs after inspection. Do not record passwords or reapply repairs speculatively. These runtime changes are not all represented by a later committed realm JSON. Onboarding, production privilege separation, external audit retention and real cloud IAM are unfinished.
