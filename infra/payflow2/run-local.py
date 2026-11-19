#!/usr/bin/env python3
"""Start one reviewed local application with private file-based configuration."""
import argparse
import os
from pathlib import Path
import re
import stat

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('service', choices=('wallet', 'gateway'))
parser.add_argument('--env-file', required=True, help='Private 0600 file; credentials never go in arguments')
args = parser.parse_args()
private = Path(args.env_file).resolve()
if stat.S_IMODE(private.stat().st_mode) & 0o077:
    raise SystemExit('Configuration file must have mode 0600')
settings = {}
for number, line in enumerate(private.read_text().splitlines(), 1):
    if not line.strip() or line.lstrip().startswith('#'):
        continue
    key, separator, value = line.partition('=')
    key = key.strip()
    if not separator or not re.fullmatch(r'[A-Z][A-Z0-9_]*', key):
        raise SystemExit(f'Invalid environment key on line {number}')
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in ('\"', "'"):
        value = value[1:-1]
    settings[key] = value
common = {'REDIS_HOST', 'REDIS_PORT', 'REDIS_COMMAND_TIMEOUT', 'REDIS_CONNECT_TIMEOUT', 'PAYFLOW_RATE_LIMIT_ENABLED', 'PAYFLOW_CORS_ORIGINS',
          'OTEL_EXPORTER_OTLP_ENDPOINT', 'OTEL_SERVICE_NAME', 'JAVA_TOOL_OPTIONS'}
wallet = {'WALLET_DATABASE_URL', 'WALLET_DATABASE_USERNAME', 'WALLET_DATABASE_PASSWORD',
          'WALLET_JWT_ISSUER', 'WALLET_JWT_JWKS', 'WALLET_SERVER_PORT',
          'PAYFLOW_PROVIDER_MODE', 'PAYSTACK_TEST_SECRET_KEY', 'PAYSTACK_WEBHOOK_SIGNING_SECRET',
          'PAYSTACK_INTEGRATION_ID', 'PAYSTACK_TRANSFERS_ENABLED', 'WALLET_OUTBOX_ENABLED', 'KAFKA_BOOTSTRAP_SERVERS'}
gateway = {'PAYFLOW_PLATFORM_ISSUER', 'PAYFLOW_PLATFORM_JWKS', 'PAYFLOW_WALLET_SERVICE_URL',
           'PAYFLOW_JWT_ISSUER', 'PAYFLOW_JWT_JWK_SET_URI', 'PAYFLOW_PAYMENT_SERVICE_URL',
           'GATEWAY_SERVER_PORT'}
allowed = common | (wallet if args.service == 'wallet' else gateway)
required = ('WALLET_DATABASE_USERNAME', 'WALLET_DATABASE_PASSWORD', 'WALLET_JWT_ISSUER', 'WALLET_JWT_JWKS') if args.service == 'wallet' else ('PAYFLOW_PLATFORM_ISSUER', 'PAYFLOW_PLATFORM_JWKS')
for key in required:
    if not settings.get(key):
        raise SystemExit('Missing required configuration: ' + key)
# Do not pass identity admin/database credentials to application processes.
environment = {k: v for k, v in os.environ.items() if k in {'PATH', 'JAVA_HOME', 'TMPDIR', 'LANG', 'LC_ALL', 'TZ'}}
environment.update({k: v for k, v in settings.items() if k in allowed})
if args.service == 'gateway':
    environment.setdefault('GATEWAY_SERVER_PORT', '8088')
root = Path(__file__).resolve().parents[2]
module = 'wallet-service' if args.service == 'wallet' else 'api-gateway'
jar = root / 'services' / module / 'target' / (module + '-1.0.0-SNAPSHOT-exec.jar')
if not jar.is_file():
    raise SystemExit('Executable artifact missing; run Maven verify first')
os.chdir(root)
os.execvpe('java', ['java', '-jar', str(jar)], environment)
