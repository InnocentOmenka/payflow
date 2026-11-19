# syntax=docker/dockerfile:1

# Tests run separately on the host; never expose the Docker socket to this build.
FROM maven:3.9.16-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS build
WORKDIR /workspace

# Maven reads every default reactor module POM, but builds only -pl and -am.
COPY pom.xml pom.xml
COPY shared/event-contracts/pom.xml shared/event-contracts/pom.xml
COPY shared/webhook-support/pom.xml shared/webhook-support/pom.xml
COPY shared/security-support/pom.xml shared/security-support/pom.xml
COPY shared/traffic-support/pom.xml shared/traffic-support/pom.xml
COPY services/wallet-service/pom.xml services/wallet-service/pom.xml
COPY services/api-gateway/pom.xml services/api-gateway/pom.xml
COPY services/merchant-service/pom.xml services/merchant-service/pom.xml
COPY services/payment-service/pom.xml services/payment-service/pom.xml
COPY services/transaction-processor/pom.xml services/transaction-processor/pom.xml
COPY services/ledger-service/pom.xml services/ledger-service/pom.xml
COPY services/notification-service/pom.xml services/notification-service/pom.xml

COPY shared/security-support/src/main/ shared/security-support/src/main/
COPY shared/traffic-support/src/main/ shared/traffic-support/src/main/
COPY services/wallet-service/src/main/ services/wallet-service/src/main/

RUN --mount=type=cache,id=payflow-maven,target=/root/.m2,sharing=locked \
    mvn -B -ntp -pl services/wallet-service -am -Dmaven.test.skip=true clean package

FROM eclipse-temurin:21-jre-jammy@sha256:dff6eb46527bd293a3c06bbbe9e64e8c9f91f01905b5abbdad31761c03059d2c AS runtime
WORKDIR /app

RUN groupadd --gid 10001 payflow \
    && useradd --uid 10001 --gid payflow \
       --no-create-home --shell /usr/sbin/nologin payflow

COPY --from=build --chmod=0444 \
    /workspace/services/wallet-service/target/wallet-service-1.0.0-SNAPSHOT-exec.jar \
    /app/app.jar

USER 10001:10001
EXPOSE 8087
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s CMD curl -fsS http://localhost:8087/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
