"""Pod-only metrics token refresh: Secret environment input, no credential output."""
import json, os, tempfile, time, urllib.parse, urllib.request
while True:
    try:
        body=urllib.parse.urlencode({'grant_type':'client_credentials','client_id':'payflow-observability','client_secret':os.environ['METRICS_CLIENT_SECRET']}).encode()
        with urllib.request.urlopen(urllib.request.Request('http://host.docker.internal:8180/realms/payflow2/protocol/openid-connect/token',data=body),timeout=5) as response:
            token=json.load(response)
        with tempfile.NamedTemporaryFile(mode='w',dir='/tokens',delete=False) as target:
            target.write(token['access_token']);name=target.name
        os.replace(name,'/tokens/token')
        time.sleep(max(5,int(token['expires_in'])-30))
    except Exception:
        print('Protected metrics token temporarily unavailable',flush=True);time.sleep(5)
