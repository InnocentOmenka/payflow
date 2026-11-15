# 04 — Maven reactor, dependencies, tests, and executable packaging

## What and why

The original Maven note was empty. The root POM is both a parent (shared build policy) and an aggregator (module list). Maven resolves external artifacts and builds selected inter-module dependencies in order. Sharing contracts in Java avoids independently drifting event shapes, but couples services to coordinated contract releases.


Source: [pom.xml](../../pom.xml) (lines 24–46; excerpt).

<!-- excerpt: pom.xml:24:46 -->
```xml
    <modules>
        <module>shared/event-contracts</module>
        <module>shared/webhook-support</module>
        <module>shared/security-support</module>
        <module>services/api-gateway</module>
        <module>services/merchant-service</module>
        <module>services/payment-service</module>
        <module>services/transaction-processor</module>
        <module>services/ledger-service</module>
        <module>services/notification-service</module>
    </modules>

    <profiles>
        <profile>
            <id>payment-lifecycle</id>
            <modules>
                <module>integration-tests/payment-lifecycle</module>
            </modules>
        </profile>
    </profiles>

    <properties>
        <java.version>21</java.version>
```


Current baseline is Java 21 and Boot 4.1.2. Gateway imports Spring Cloud 2025.1.4 locally in its POM; this is not a global framework change for the other services. Jackson imports use `tools.jackson` (Jackson 3); older `com.fasterxml.jackson` mapper examples are not the current mapper configuration. Some annotation imports still use `com.fasterxml.jackson.annotation` (for example membership DTO unknown-field handling); mapper package and annotation package are separate concerns.

## Reactor selection

```sh
mvn -B -ntp -pl services/api-gateway -am clean verify
```

Run at repository root. `-pl` selects the project; `-am` also builds projects it depends on. Gateway needs `security-support`, Merchant needs all three shared modules, Payment and Ledger need security/contracts, Processor needs contracts. An aggregator listing a module does not make that module a dependency of every service.

`validate → compile → test → package → verify` are lifecycle phases; invoking a later phase runs earlier phases. `clean` removes generated outputs, not database state. `install` places artifacts into the local Maven repository; it is not application deployment. `-B` is batch mode; `-ntp` removes transfer progress. Test dependencies are not runtime dependencies; Servlet API is provided to security support by the actual web application.

## Libraries versus executable applications

Shared modules are ordinary JARs. Services declare Boot's packaging plugin:

Source: [services/transaction-processor/pom.xml](../../services/transaction-processor/pom.xml) (lines 82–89; excerpt).

<!-- excerpt: services/transaction-processor/pom.xml:82:89 -->
```xml
    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
```


This is the only production build change in the uncommitted containerization milestone. Processor previously produced a plain JAR without a Boot launcher. The parent supplies `repackage`; declaring the plugin creates the nested dependency layout and executable manifest. No new HTTP server or business feature was added.

Expected artifacts: `services/<service>/target/<service>-1.0.0-SNAPSHOT.jar`. Verified manifests use `Main-Class: org.springframework.boot.loader.launch.JarLauncher` and each actual `*Application` as Start-Class. A filename alone does not prove executability; inspect `META-INF/MANIFEST.MF`.

## Test commands and evidence boundaries

```sh
mvn -B -ntp -pl services/api-gateway,services/merchant-service,services/payment-service,services/transaction-processor,services/ledger-service -am clean verify
mvn -Ppayment-lifecycle -pl integration-tests/payment-lifecycle -am \
  -Dtest=PaymentLifecycleTest,MerchantAccessClientTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

The first command passed 357 tests on 2026-11-15. Processor and event contracts contributed no dedicated tests. The second command uses the opt-in integration module; use `test`, not packaging the service dependencies first into Boot archives. Its detailed historical 102/124 counts belong to earlier revisions and different selections; they are not additive totals or the current full suite. See [test evidence](12-gateway-testing-and-postman.md).

Docker builds use `-Dmaven.test.skip=true clean package`, omitting test compilation/execution. This is explicit separation: host tests run against disposable infrastructure; image builders never receive the Docker socket. The image build itself is not test evidence.

## Lessons and limits

All default module POMs must remain visible while Maven collects the reactor, even when only selected sources compile. This explains Dockerfile POM copies. Notification's POM is present for parsing; its source/image is deferred. Do not activate `payment-lifecycle` in the restricted production-only Docker context. No Maven wrapper is present; builds use an installed/pinned Maven image or local Maven. Base images and external Maven downloads still need network access on a cold cache.
