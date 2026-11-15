# 01 — Development environment and service map

## What we built and why

PayFlow is a Java backend learning project modeling merchant-authorized payment initiation, asynchronous processing, accounting, and webhook delivery. Separate processes expose independent failure boundaries; this is not evidence of a real payment-provider integration or production certification. The first recorded commit already contains the Maven reactor, Payment persistence, and PostgreSQL Compose. Exact pre-Git setup steps and original selection discussions are unknown.

Current baseline: Java 21, Spring Boot 4.1.2, Maven multi-module reactor, PostgreSQL 17, Liquibase, Kafka 4.1.2, Keycloak, and Spring Security. IntelliJ runs/debugs Java processes; Postman exercises HTTP; Docker Desktop hosts Linux containers inside a Linux VM on macOS. See [chronology](00-development-history-and-audit.md) for implementation dates, not this current-state snapshot.

## Actual modules and responsibilities

| Application | Default port | Own database / responsibility |
| --- | --- | --- |
| API Gateway | 8080 | No business database; two authenticated Payment routes |
| Payment | 8081 | `payflow_payment`; payments, request idempotency, initiated outbox, result receipt |
| Transaction Processor | 8082 configured, **no HTTP server** | `payflow_processor`; simulator, processed payments, result outbox |
| Ledger | 8083 | `payflow_ledger`; balanced journals and result receipts |
| Notification | 8084 | `payflow_notification`; durable webhook ingestion/delivery/config projection; **local runtime deferred** |
| Merchant | 8086 | `payflow_merchant`; profiles, lifecycle, human memberships, audit, webhook config |

The local infrastructure also exposes PostgreSQL 5432, Kafka 9092, Kafka UI 8085, and Keycloak 8180. These are defaults/configuration, not claims that every process is currently running. Configuration is in each service's `src/main/resources/application.yml`; the Processor POM lacks a web starter despite `server.port`.

## Local infrastructure and boundaries

[docker-compose.yml](../../docker-compose.yml) defines PostgreSQL, Kafka, and Kafka UI. [docker-compose.keycloak.yml](../../docker-compose.keycloak.yml) defines an isolated Keycloak stack and separate identity database. Do not combine/recreate these stacks casually. Individual service databases are not all automatically created by Compose's `POSTGRES_DB` setting.

At the preceding live audit, application PostgreSQL used `payflow_payflow-postgres-data`, Keycloak DB used `payflow-identity_keycloak-postgres-data`. Kafka's named volume mounts `/var/lib/kafka/data`, but its **active logs were `/tmp/kafka-logs`**. Container recreation can lose that writable-layer data. These are dated operational observations, not a fresh probe in this documentation recovery.

## Inspect safely

```sh
java -version
mvn -version
git status --short
docker ps
docker image ls
kubectl config get-contexts
kubectl --context docker-desktop get nodes -o wide
```

These are read-only inspection commands. Kubernetes context/node inspection requires a configured cluster. The user confirms Docker Desktop Kubernetes v1.36.1 Ready and namespace `payflow` exists; no PayFlow application Deployments have been created. No environment commands above were rerun during this documentation-only recovery.

## Lessons and current limitations

A JDK compiles and runs code; a JRE runs compiled code; Maven coordinates builds and dependencies. A healthy local process is not a deployed Kubernetes workload. Keep secrets in private runtime configuration, never screenshots, logs, exports, or notes. The application does not automatically load `.env.keycloak.local`.

Do not run blanket Git staging, container stop/reset/recreation, volume deletion, or database cleanup as a learning exercise. The previous setup notes included destructive Compose commands; those have been removed from this operational guide. Payment and Processor must have exactly one active publisher each, counting host processes and future Pods together.

Continue with [Java](02-java-fundamentals.md), [Spring](03-spring-boot-fundamentals.md), and [Maven](04-maven-and-dependency-management.md).
