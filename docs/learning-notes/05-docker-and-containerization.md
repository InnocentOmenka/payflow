# 05 — Docker, Compose, and the completed five-image milestone

## What and why

Maven compiles/packages Java against the host toolchain. A Docker image packages the executable artifact with a defined runtime filesystem, Java version, user and entrypoint. A container is an instance of that image with runtime state/networking. Building an image neither starts an application nor deploys it to Kubernetes.

The root reactor builds ordinary shared libraries and executable service JARs. The milestone packages Gateway, Merchant, Payment, Processor and Ledger only. Local infrastructure remains in its existing Compose containers. This is development containerization, not production readiness or a deployment proof.

## Actual Dockerfile and line-by-line interpretation

The full Gateway file below is actual repository content; the other four use the same design with service-specific sources, module, JAR and port.

Source: [services/api-gateway/Dockerfile](../../services/api-gateway/Dockerfile) (lines 1–38).

<!-- excerpt: services/api-gateway/Dockerfile:1:38 -->
```dockerfile
# syntax=docker/dockerfile:1

# Tests run separately on the host; never expose the Docker socket to this build.
FROM maven:3.9.16-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS build
WORKDIR /workspace

# Maven reads every default reactor module POM, but builds only -pl and -am.
COPY pom.xml pom.xml
COPY shared/event-contracts/pom.xml shared/event-contracts/pom.xml
COPY shared/webhook-support/pom.xml shared/webhook-support/pom.xml
COPY shared/security-support/pom.xml shared/security-support/pom.xml
COPY services/api-gateway/pom.xml services/api-gateway/pom.xml
COPY services/merchant-service/pom.xml services/merchant-service/pom.xml
COPY services/payment-service/pom.xml services/payment-service/pom.xml
COPY services/transaction-processor/pom.xml services/transaction-processor/pom.xml
COPY services/ledger-service/pom.xml services/ledger-service/pom.xml
COPY services/notification-service/pom.xml services/notification-service/pom.xml

COPY shared/security-support/src/main/ shared/security-support/src/main/
COPY services/api-gateway/src/main/ services/api-gateway/src/main/

RUN --mount=type=cache,id=payflow-maven,target=/root/.m2,sharing=locked \
    mvn -B -ntp -pl services/api-gateway -am -Dmaven.test.skip=true clean package

FROM eclipse-temurin:21-jre-jammy@sha256:dff6eb46527bd293a3c06bbbe9e64e8c9f91f01905b5abbdad31761c03059d2c AS runtime
WORKDIR /app

RUN groupadd --gid 10001 payflow \
    && useradd --uid 10001 --gid payflow \
       --no-create-home --shell /usr/sbin/nologin payflow

COPY --from=build --chmod=0444 \
    /workspace/services/api-gateway/target/api-gateway-1.0.0-SNAPSHOT.jar \
    /app/app.jar

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```


| Instruction | Why it exists |
| --- | --- |
| syntax directive | BuildKit Dockerfile frontend; supports cache mounts |
| first FROM | Maven 3.9.16 + Java 21 JDK; digest pins exact multi-platform base content |
| WORKDIR /workspace | Stable repository-relative Maven build directory |
| root and child POM COPY lines | Maven collects the default module graph before selected compilation; preserving paths preserves parent references |
| shared/service source COPY | Only the selected service and its actual dependencies need source |
| RUN cache mount | Reuses downloaded artifacts outside image layers; locked sharing serializes writers using this cache |
| Maven -pl/-am | Selects the service plus required reactor dependencies; it does not build every listed POM |
| maven.test.skip=true | Tests run separately on host; builder receives neither test sources nor Docker socket |
| second FROM | Clean JRE runtime without Maven, compiler toolchain, or build sources |
| WORKDIR /app | Runtime working directory |
| groupadd/useradd | Fixed unprivileged UID/GID 10001, no login/home |
| COPY --from=build --chmod=0444 | Only executable JAR enters final stage; root-owned/read-only JAR cannot be rewritten by runtime user |
| USER | Drops privileges for application process |
| EXPOSE | Documents a port; does not bind a host socket or create Kubernetes Service |
| exec-form ENTRYPOINT | Java runs directly, receives container signals; shell expansion is not used |

The cache's `.m2` is build-time state, not bundled runtime dependencies; actual dependencies are inside the executable JAR. Changing source reruns packaging but cached downloads remain reusable. Digest pinning requires deliberate future update/security review.

## All five actual variants

| Dockerfile | Shared source dependencies | JAR under its target/ | EXPOSE |
| --- | --- | --- | --- |
| [services/api-gateway/Dockerfile](../../services/api-gateway/Dockerfile) | security-support | api-gateway-1.0.0-SNAPSHOT.jar | 8080 |
| [services/merchant-service/Dockerfile](../../services/merchant-service/Dockerfile) | contracts, webhook-support, security-support | merchant-service-1.0.0-SNAPSHOT.jar | 8086 |
| [services/payment-service/Dockerfile](../../services/payment-service/Dockerfile) | contracts, security-support | payment-service-1.0.0-SNAPSHOT.jar | 8081 |
| [services/transaction-processor/Dockerfile](../../services/transaction-processor/Dockerfile) | contracts | transaction-processor-1.0.0-SNAPSHOT.jar | none: worker has no HTTP server |
| [services/ledger-service/Dockerfile](../../services/ledger-service/Dockerfile) | contracts, security-support | ledger-service-1.0.0-SNAPSHOT.jar | 8083 |

Here contracts means `shared/event-contracts`. Every Dockerfile reads all default reactor POMs, including Notification's descriptor, but no Notification source is allowed/copied and no Notification image is built.

## Restricted root build context

The final dot in `docker build -f services/api-gateway/Dockerfile ... .` is repository-root context. `-f` selects the recipe; it does not change the context. A service-directory context cannot supply parent/shared paths. `.gitignore` is not Docker's exclusion policy.

[.dockerignore](../../.dockerignore) begins with `**` (exclude everything), then re-includes the root/module POMs, the three shared `src/main` trees, five active service `src/main` trees and Dockerfiles. Explicit final exclusions protect `.git`, `.env` variants, private local artifacts, targets and frontend. Tests, docs, IDE settings and unrelated root files are not inputs. Do not replace this with `COPY . .`.

Private credentials were not exported/copied. Existing development defaults already present in application YAML remain unchanged; deployment must override database credentials using private runtime configuration, not assume the image contains production-safe defaults.

## Processor packaging fix


Source: [services/transaction-processor/pom.xml](../../services/transaction-processor/pom.xml) (lines 82–89).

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


Before the fix Processor's plain JAR had no Boot launcher. Boot's parent already supplies repackage execution; adding this plugin declaration produces `JarLauncher`, the Processor Start-Class and bundled libraries. No HTTP starter, business change, migration or new scheduler was added. See [Maven](04-maven-and-dependency-management.md).

## Verified build results — 2026-11-15

| Image tag | Size (decimal MB) | Runtime user | Port |
| --- | --- | --- | --- |
| payflow-api-gateway:local | 132.1 | 10001:10001 | 8080 |
| payflow-merchant-service:local | 177.5 | 10001:10001 | 8086 |
| payflow-payment-service:local | 179.1 | 10001:10001 | 8081 |
| payflow-transaction-processor:local | 164.0 | 10001:10001 | none |
| payflow-ledger-service:local | 177.5 | 10001:10001 | 8083 |

Architecture was native ARM64. Sizes come from Docker `.Size`; shared layers overlap and sizes are not additive disk usage. All entrypoints are `["java", "-jar", "/app/app.jar"]`. Image archives were inspected without creating/running containers: all five contain Boot launcher, correct Start-Class, bundled libraries and JAR mode 0444. Base tags were available, verified before digest pinning; no substitution occurred.

An initial zsh interpolation error tagged three batch builds incorrectly; cached builds applied the exact requested tags and the session's accidental tags were removed. Compilation/builds themselves succeeded. Use `${svc}:local` in shell loops, not ambiguous `$svc:local`.

The focused host reactor passed **357 tests, zero failures/errors/skips**: webhook support 2, security 59, Gateway 48, Merchant 154, Payment 13, Ledger 81. Processor/event contracts have no dedicated tests. Evidence remains in Surefire XML and the preceding build log; tests were not rerun for this documentation recovery.

## Commands (already exercised in the milestone; not executed by this recovery)

```sh
mvn -B -ntp -pl services/api-gateway,services/merchant-service,services/payment-service,services/transaction-processor,services/ledger-service -am clean verify
docker build --progress=plain -f services/api-gateway/Dockerfile -t payflow-api-gateway:local .
docker build --progress=plain -f services/merchant-service/Dockerfile -t payflow-merchant-service:local .
docker build --progress=plain -f services/payment-service/Dockerfile -t payflow-payment-service:local .
docker build --progress=plain -f services/transaction-processor/Dockerfile -t payflow-transaction-processor:local .
docker build --progress=plain -f services/ledger-service/Dockerfile -t payflow-ledger-service:local .
docker image inspect payflow-api-gateway:local --format 'User={{.Config.User}} Entry={{json .Config.Entrypoint}} Ports={{json .Config.ExposedPorts}} Size={{.Size}}'
```

The seven packaging files are `.dockerignore`, these five Dockerfiles and Processor POM. They and the recovered notes were committed/pushed as b32244f after approved removal of only the learning-note Git exclusion. The subsequent [node image import](15-kubernetes-image-import-and-network-diagnostics.md) copied these existing images without rebuilding or starting applications.

## Compose preservation and current limitations

Compose supplies dependencies; these Dockerfiles package applications. No new application image was started, no Kubernetes application deployed, and no dependency container recreated. Kafka active data at `/tmp/kafka-logs` lies outside its named mount at `/var/lib/kafka/data`; preserve it. Do not stop/recreate it to fix advertised listeners as an incidental Docker exercise.

Images do not fix `localhost` networking, Keycloak issuer reachability, missing probe routes, horizontal outbox claiming, or production secret management. Do not run Payment/Processor beside their existing host instances without a controlled single-publisher handover. See [Kubernetes preparation](13-kubernetes-preparation.md).
