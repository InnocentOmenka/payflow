# 03 — Spring Boot, dependency injection, MVC, and filters

## What and why

Spring manages object construction, configuration, HTTP dispatch, persistence proxies, and background scheduling. Boot adds auto-configuration based on dependencies and properties. This avoids hand-wiring an HTTP server or connection pool, but the engineer still defines authorization, transaction boundaries, and business rules.

## Startup and dependency injection


Source: [services/api-gateway/src/main/java/com/innocodes/payflow/gateway/ApiGatewayApplication.java](../../services/api-gateway/src/main/java/com/innocodes/payflow/gateway/ApiGatewayApplication.java) (lines 6–11; excerpt).

<!-- excerpt: services/api-gateway/src/main/java/com/innocodes/payflow/gateway/ApiGatewayApplication.java:6:11 -->
```java
@SpringBootApplication
public class ApiGatewayApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
```


`@SpringBootApplication` combines configuration, auto-configuration, and component scanning below its package. Each service has its own entry point. Shared security is explicitly imported; arbitrary sibling packages are not automatically scanned. Spring creates `@Service`, `@Component`, and configuration `@Bean` objects, resolving constructor arguments from the application context. Constructor injection makes required dependencies visible and supports focused tests.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/controller/PaymentController.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/controller/PaymentController.java) (lines 22–25; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/controller/PaymentController.java:22:25 -->
```java
    public PaymentController(MerchantPaymentService paymentService) {
        this.paymentService = paymentService;
    }

```


The field is a `MerchantPaymentService`: public HTTP entry must pass the ownership boundary before core `PaymentService`. Early versions injected core PaymentService directly; see chronology. Processor's `@EnableScheduling` enables polling, but without a web starter Boot does not expose HTTP solely because a port is configured.

## Actual HTTP request path

Bearer filter → security authorization → MVC dispatcher → controller mapping → JSON DTO binding/Bean Validation → application service → repository → DTO response. Invalid tokens are rejected before business controllers. Validation (`@Valid`, `@NotBlank`, `@DecimalMin`, `@Pattern`) does not establish tenant ownership.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/controller/PaymentController.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/controller/PaymentController.java) (lines 26–38; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/controller/PaymentController.java:26:38 -->
```java
    @PostMapping
    public ResponseEntity<PaymentResponse> initiatePayment(
            @Valid @RequestBody CreatePaymentRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        PaymentResponse response =
                paymentService.initiatePayment(request, idempotencyKey);

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping("/{paymentId}")
    public ResponseEntity<PaymentResponse> getPaymentById(
```


`@RestController` returns response bodies; `@RequestMapping` supplies the path prefix; `@RequestHeader` binds Idempotency-Key; `ResponseEntity` chooses 202. `@RestControllerAdvice` in Payment's `GlobalExceptionHandler` maps validation/conflict/not-found/dependency failures. Shared `SecurityErrors` produces sanitized 401/403, including errors raised inside application services.

## Configuration is injected, not compiled into the business decision


Source: [services/api-gateway/src/main/resources/application.yml](../../services/api-gateway/src/main/resources/application.yml) (lines 6–7; excerpt).

<!-- excerpt: services/api-gateway/src/main/resources/application.yml:6:7 -->
```yaml
      server:
        webmvc:
```


The placeholder reads `GATEWAY_SERVER_PORT`, falling back to 8080. Spring relaxed binding also supports overrides such as `SPRING_DATASOURCE_URL`. No production secret should be baked into an image or committed environment file. The `dev` profile enables narrowly scoped development adapters; it is not blanket permission to bypass security.

## Proxies, transactions, and scheduling

`@Transactional` applies through a Spring proxy. Calling a transactional method on another injected bean establishes a boundary; ordinary self-invocation does not create a new proxy transaction. This explains the separate `PaymentCreationService`: creation can roll back before the outer service handles a uniqueness race. Runtime exceptions normally roll the transaction back; catching an integrity failure and querying inside an aborted PostgreSQL transaction is unsafe.

`@Scheduled(fixedDelay = 1000)` polls after the prior invocation finishes in that process. It is **not** a cluster-wide singleton. Two application replicas still run two schedulers. See [outbox safety](09-kafka-outbox-and-processing.md).

## Health, tests, and limits

`/actuator/health` is the approved anonymous GET. The prior live audit saw 200 health but 401 on `/actuator/health/readiness` and `/liveness`; security permits the root health path only. Health UP is not evidence that an authenticated Payment/Merchant round trip works. Processor currently has no HTTP probes.

`@SpringBootTest` loads an application context; mock MVC, real HTTP tests, and Testcontainers prove different boundaries. Gateway tests run real security with an ephemeral JWKS/mock upstream. The recorded Gateway/security total is 107 tests within the 357-test reactor, not a new run in this recovery.

Current limitations: no approved browser CORS origins, no deployed probe policy, and no general authenticated access to unknown routes. See [security](11-identity-and-tenant-security.md) and [Gateway](12-gateway-testing-and-postman.md).
