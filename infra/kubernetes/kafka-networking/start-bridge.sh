#!/bin/sh
set -eu

# Add only a forwarding helper; never replace the broker or change Compose.
if [ "$(docker context show)" != "desktop-linux" ]; then
    printf '%s\n' 'Expected Docker context desktop-linux; no changes made.' >&2
    exit 1
fi
docker network inspect payflow_default >/dev/null
if docker container inspect payflow-kafka-bridge >/dev/null 2>&1; then
    printf '%s\n' 'payflow-kafka-bridge already exists; inspect it rather than replacing it.' >&2
    exit 1
fi

docker run --detach --rm --name payflow-kafka-bridge \
    --network payflow_default --publish 127.0.0.1:29092:29092 \
    --user 65532:65532 --read-only --cap-drop ALL \
    --security-opt no-new-privileges:true \
    --pids-limit 64 --memory 32m --cpus 0.25 \
    --label com.innocodes.payflow.scope=kafka-networking \
    --entrypoint socat \
    alpine/socat@sha256:71131702f671a88b3808a70b7330f9679cd9b9933adcafadc191508edfe55bba \
    TCP-LISTEN:29092,fork,reuseaddr TCP:kafka:29092
