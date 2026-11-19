#!/usr/bin/env python3
"""Obtain a local verification-user token through real PKCE; never print the token."""
from pathlib import Path
import base64, hashlib, html, http.cookiejar, json, os, re, secrets, urllib.parse, urllib.request, urllib.error
root=Path(__file__).resolve().parents[2];private=root/'.local-private'
cfg=json.loads((private/'kubernetes-integration.json').read_text())
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs): return None
http=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()),NoRedirect())
def request(url,data=None,headers=None):
    try:return http.open(urllib.request.Request(url,data=urllib.parse.urlencode(data).encode() if data else None,headers=headers or {}),timeout=15)
    except urllib.error.HTTPError as error:
        if error.code==302:return error
        body=error.read().decode(errors='replace')
        reason=re.search(r'<p[^>]*class="instruction"[^>]*>(.*?)</p>',body,re.S)
        public=re.sub('<[^>]*>','',reason.group(1)).strip() if reason else 'no public HTML reason'
        try:public=json.loads(body).get('error','unknown')
        except ValueError:pass
        raise SystemExit('Local PKCE '+urllib.parse.urlsplit(url).path+' failed: '+str(error.code)+' '+public)
base='http://localhost:8180/realms/payflow2/protocol/openid-connect';redirect='http://localhost:5173/callback';verifier=secrets.token_urlsafe(48)
challenge=base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip('=')
state=secrets.token_urlsafe(24)
query=urllib.parse.urlencode({'client_id':'payflow-wallet-portal','redirect_uri':redirect,'response_type':'code','scope':'openid profile email','code_challenge_method':'S256','code_challenge':challenge,'state':state})
with request(base+'/auth?'+query) as page:
    cookies='; '.join(c.split(';',1)[0] for c in page.headers.get_all('Set-Cookie',[]))
    body=page.read().decode()
tag=re.search(r'<form[^>]*id="kc-form-login"[^>]*>',body)
if not tag:raise SystemExit('Expected local Keycloak login form')
action=html.unescape(re.search(r'action="([^"]+)"',tag.group()).group(1))
with request(action,{'username':'payflow-verification@example.test','password':cfg['verification-password']},{'Cookie':cookies}) as response:
    if response.code!=302:raise SystemExit('Local PKCE login did not complete')
    result=urllib.parse.parse_qs(urllib.parse.urlsplit(response.headers['Location']).query)
if result.get('state')!=[state] or 'code' not in result:raise SystemExit('PKCE state mismatch')
with request(base+'/token',{'client_id':'payflow-wallet-portal','grant_type':'authorization_code','code':result['code'][0],'redirect_uri':redirect,'code_verifier':verifier}) as response:token=json.load(response)['access_token']
path=private/'verification-token';fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
with os.fdopen(fd,'w') as target:target.write(token)
print('Real PKCE verification token stored privately; token not displayed')
