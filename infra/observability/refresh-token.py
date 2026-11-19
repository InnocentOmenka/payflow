#!/usr/bin/env python3
"""Refresh a local metrics-only service token using private files, never CLI secrets."""
import argparse
import json
import os
from pathlib import Path
import stat
import tempfile
import time
import urllib.parse
import urllib.request

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--secret-file', required=True)
parser.add_argument('--output', required=True)
parser.add_argument('--token-uri', default='http://localhost:8280/realms/payflow2/protocol/openid-connect/token')
args = parser.parse_args()
uri = urllib.parse.urlsplit(args.token_uri)
if uri.hostname not in ('localhost', '127.0.0.1') or uri.scheme not in ('http', 'https'):
    raise SystemExit('Local HTTP identity endpoint required')
secret = Path(args.secret_file)
output = Path(args.output)
output.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
if stat.S_IMODE(secret.stat().st_mode) & 0o077 or stat.S_IMODE(output.parent.stat().st_mode) & 0o077:
    raise SystemExit('Secret file and output directory must be private (0600/0700)')
while True:
    temporary = None
    try:
        body = urllib.parse.urlencode({
            'grant_type': 'client_credentials', 'client_id': 'payflow-observability',
            'client_secret': secret.read_text().strip(),
        }).encode()
        with urllib.request.urlopen(urllib.request.Request(args.token_uri, data=body), timeout=5) as response:
            data = json.load(response)
        with tempfile.NamedTemporaryFile(mode='w', dir=output.parent, prefix='.metrics-', delete=False) as target:
            temporary = Path(target.name)
            os.chmod(temporary, 0o600)
            target.write(data['access_token'])
        os.replace(temporary, output)
        temporary = None
        time.sleep(max(5, int(data['expires_in']) - 30))
    except Exception:
        print('Metrics token unavailable; protected scrape remains unauthorized', flush=True)
        time.sleep(10)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
