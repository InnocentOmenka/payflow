#!/usr/bin/env python3
"""Demo helper for the ISOLATED local stack (docker-compose.yml) only.

PayFlow has no admin UI, and the platform honours realm roles only in tokens issued
to the browser client `payflow-wallet-portal` (service-account tokens never act as
ADMIN). So this script creates demo users in the isolated realm and logs them in the
way a browser does: Authorization Code + PKCE through the Keycloak login form. Direct
password grant stays disabled. Passwords are random, kept in a private 0600 file and
never printed. Never point this at a shared or production Keycloak.

    python3 infra/scripts/payflow-demo.py setup
    python3 infra/scripts/payflow-demo.py smoke            # full end-to-end journey
    python3 infra/scripts/payflow-demo.py map-merchant <handle> <CODE> "<Display name>"
    python3 infra/scripts/payflow-demo.py settle-funding <handle> [success|failed]
"""
import argparse
import base64
import hashlib
import html
import json
import re
import secrets
import stat
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ENV_FILE = ROOT / ".local-private" / "payflow.env"
USERS_FILE = ROOT / ".local-private" / "payflow-demo-users.json"
SMTP_FILE = ROOT / ".local-private" / "keycloak-smtp.env"
KEYCLOAK = "http://localhost:8280"
GATEWAY = "http://localhost:8088"
REALM, PORTAL = "payflow", "payflow-wallet-portal"
REDIRECT = "http://localhost:5173/"
# username -> (first name, last name, extra realm role, wallet handle)
DEMO_USERS = {
    "demo-admin": ("Demo", "Admin", "ADMIN", None),
    "demo-merchant": ("Mama Nkechi", "Foods", None, "mama_nkechi"),
    "demo-customer": ("Ada", "Okafor", None, "ada_okafor"),
}


def private(path: Path) -> str:
    if stat.S_IMODE(path.stat().st_mode) & 0o077:
        raise SystemExit(f"{path.name} must have mode 0600")
    return path.read_text()


def env() -> dict:
    pairs = (line.split("=", 1) for line in private(ENV_FILE).splitlines() if "=" in line and not line.startswith("#"))
    return {k.strip(): v.strip() for k, v in pairs}


def http(method: str, url: str, token: str | None = None, body=None, form=None, headers=None):
    data, sent = None, dict(headers or {})
    if form is not None:
        data, sent["Content-Type"] = urllib.parse.urlencode(form).encode(), "application/x-www-form-urlencoded"
    elif body is not None:
        data, sent["Content-Type"] = json.dumps(body).encode(), "application/json"
    if token:
        sent["Authorization"] = f"Bearer {token}"
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=sent, method=method), timeout=90) as response:
            text = response.read().decode()
            return response.status, (json.loads(text) if text else None)
    except urllib.error.HTTPError as error:
        text = error.read().decode()
        try:
            return error.code, json.loads(text)
        except ValueError:
            return error.code, {"code": f"HTTP_{error.code}"}


def admin_cli_token() -> str:
    """Bootstrap admin of the isolated Keycloak (master realm), used only by setup."""
    values = env()
    status, body = http("POST", f"{KEYCLOAK}/realms/master/protocol/openid-connect/token", form={
        "grant_type": "password", "client_id": "admin-cli",
        "username": values["PAYFLOW2_ADMIN_USERNAME"], "password": values["PAYFLOW2_ADMIN_PASSWORD"]})
    if status != 200:
        raise SystemExit(f"Keycloak admin login failed with HTTP {status}")
    return body["access_token"]


def configure_email(admin: str, base: str) -> None:
    """Give the realm SMTP settings from the private file, so forgot-password and verification emails send."""
    if not SMTP_FILE.exists():
        print(f"No {SMTP_FILE.name}: password-reset emails will not be sent (see infra/keycloak/SMTP-SETUP.md).")
        return
    pairs = (line.split("=", 1) for line in private(SMTP_FILE).splitlines() if "=" in line and not line.startswith("#"))
    smtp = {k.strip(): v.strip() for k, v in pairs}
    _, realm = http("GET", base, admin)
    realm["smtpServer"] = {
        "host": smtp["SMTP_HOST"], "port": smtp["SMTP_PORT"], "from": smtp["SMTP_FROM"],
        "fromDisplayName": smtp.get("SMTP_FROM_DISPLAY_NAME", "PayFlow"), "auth": smtp.get("SMTP_AUTH", "true"),
        "starttls": smtp.get("SMTP_STARTTLS", "true"), "ssl": "false",
        "user": smtp["SMTP_USER"], "password": smtp["SMTP_PASSWORD"]}
    status, _ = http("PUT", base, admin, realm)
    if status != 204:
        raise SystemExit(f"Saving realm email settings failed with HTTP {status}")
    print("Realm email (SMTP) configured from the private file; forgot-password emails will now send.")


def setup() -> None:
    admin, base = admin_cli_token(), f"{KEYCLOAK}/admin/realms/{REALM}"
    configure_email(admin, base)
    passwords = json.loads(private(USERS_FILE)) if USERS_FILE.exists() else {}
    for username, (first, last, role, _) in DEMO_USERS.items():
        # The realm uses email as the username.
        _, found = http("GET", f"{base}/users?exact=true&email={username}@payflow.test", admin)
        if not found:
            status, _ = http("POST", f"{base}/users", admin, {
                "username": username, "email": f"{username}@payflow.test", "emailVerified": True,
                "firstName": first, "lastName": last, "enabled": True})
            if status != 201:
                raise SystemExit(f"Creating {username} failed with HTTP {status}")
            _, found = http("GET", f"{base}/users?exact=true&email={username}@payflow.test", admin)
        user = found[0]["id"]
        passwords.setdefault(username, secrets.token_urlsafe(18))
        http("PUT", f"{base}/users/{user}/reset-password", admin, {"type": "password", "value": passwords[username], "temporary": False})
        if role:
            _, mapped = http("GET", f"{base}/roles/{role}", admin)
            http("POST", f"{base}/users/{user}/role-mappings/realm", admin, [mapped])
    USERS_FILE.touch(mode=0o600, exist_ok=True)
    USERS_FILE.chmod(0o600)
    USERS_FILE.write_text(json.dumps(passwords))
    print(f"Demo users ready in realm {REALM}: {', '.join(DEMO_USERS)}. Passwords are in {USERS_FILE.name} (not printed).")


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def login(username: str) -> str:
    """Authorization Code + PKCE through the Keycloak login form, as the browser does."""
    password = json.loads(private(USERS_FILE))[username]
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(16)
    opener = urllib.request.build_opener(_NoRedirect)
    auth = f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/auth?" + urllib.parse.urlencode({
        "client_id": PORTAL, "redirect_uri": REDIRECT, "response_type": "code", "scope": "openid",
        "state": state, "code_challenge": challenge, "code_challenge_method": "S256"})
    first = opener.open(auth, timeout=15)
    page = first.read().decode()
    # Keycloak marks its login cookies Secure. Browsers still send them to http://localhost
    # (a secure context); Python's cookie jar does not, so carry them by hand.
    cookies = "; ".join(c.split(";", 1)[0] for c in first.headers.get_all("Set-Cookie") or [])
    action = re.search(r'<form[^>]*id="kc-form-login"[^>]*action="([^"]+)"', page) or re.search(r'action="([^"]*login-actions/authenticate[^"]*)"', page)
    if not action:
        raise SystemExit("Keycloak login form not found")
    form = urllib.parse.urlencode({"username": f"{username}@payflow.test", "password": password, "credentialId": ""}).encode()
    try:
        opener.open(urllib.request.Request(html.unescape(action.group(1)), data=form, headers={"Cookie": cookies}), timeout=15)
        raise SystemExit(f"Login for {username} did not redirect (wrong password or a required action)")
    except urllib.error.HTTPError as redirect:
        location = redirect.headers.get("Location", "")
    query = urllib.parse.parse_qs(urllib.parse.urlparse(location).query)
    if query.get("state") != [state] or "code" not in query:
        raise SystemExit(f"Login for {username} returned no authorization code")
    status, body = http("POST", f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/token", form={
        "grant_type": "authorization_code", "client_id": PORTAL, "redirect_uri": REDIRECT,
        "code": query["code"][0], "code_verifier": verifier})
    if status != 200:
        raise SystemExit(f"Code exchange failed with HTTP {status}")
    return body["access_token"]


def query(sql: str, handle: str) -> str:
    """Read-only lookup in the demo wallet database; the handle is a psql variable, never concatenated."""
    result = subprocess.run(
        ["docker", "exec", "-i", "payflow-local-wallet-db-1", "psql", "-U", env()["WALLET_DATABASE_USERNAME"], "-d", "payflow_wallet",
         "-tA", "-v", f"handle={handle.lower()}", "-v", "ON_ERROR_STOP=1"], input=sql, capture_output=True, text=True, check=True)
    if not result.stdout.strip():
        raise SystemExit(f"No match for handle '{handle}'")
    return result.stdout.strip()


def map_merchant(handle: str, code: str, name: str, admin: str | None = None):
    wallet = query("SELECT w.id FROM wallets w JOIN customers c ON c.id=w.customer_id WHERE c.handle = :'handle' AND w.currency='NGN';", handle)
    return http("POST", f"{GATEWAY}/api/v1/platform/admin/merchants", admin or login("demo-admin"),
                {"code": code, "displayName": name, "walletId": wallet})


def settle_funding(handle: str, result: str = "success", admin: str | None = None):
    """Settle the latest open funding; if Guardian sent it to REVIEW, approve it first (as an admin would)."""
    admin = admin or login("demo-admin")
    funding, status = query("SELECT t.id, t.status FROM wallet_transactions t JOIN customers c ON c.id=t.customer_id WHERE c.handle = :'handle'"
                            " AND t.kind='FUNDING' AND t.status IN ('REVIEW','PENDING','UNKNOWN') ORDER BY t.created_at DESC LIMIT 1;", handle).split("|")
    if status == "REVIEW":
        code, body = http("POST", f"{GATEWAY}/api/v1/platform/admin/transactions/{funding}/review", admin, {"approve": True})
        print(f"  Guardian held the funding for REVIEW; admin approved it (HTTP {code}) -> {body.get('status')}")
    return http("POST", f"{GATEWAY}/api/v1/platform/admin/simulator/funding/{funding}/{result}", admin)


def onboard(username: str) -> tuple[str, str]:
    first, last, _, handle = DEMO_USERS[username]
    token = login(username)
    http("POST", f"{GATEWAY}/api/v1/customers", token, {"displayName": f"{first} {last}", "email": f"{username}@payflow.test"})
    http("PUT", f"{GATEWAY}/api/v1/customers/handle", token, {"handle": handle})
    _, wallets = http("GET", f"{GATEWAY}/api/v1/wallets", token)
    return token, wallets[0]["id"]


def post(url: str, token: str, body, headers=None):
    """POST through the gateway, waiting when its per-user write limit (10/minute) answers 429."""
    for wait in (20, 30, 40, 0):
        status, reply = http("POST", url, token, body, headers=headers)
        if status != 429 or not wait:
            return status, reply
        print(f"      (gateway rate limit: 429, waiting {wait}s as a client should)")
        time.sleep(wait)


def step(label: str, status: int, ok: bool, detail="") -> bool:
    print(f"  [{'PASS' if ok else 'FAIL'}] {label} (HTTP {status}) {detail}".rstrip())
    return ok


def smoke() -> None:
    """End-to-end journey through the gateway with fake money and the real assistant."""
    results, run = [], secrets.token_hex(4)
    customer, customer_wallet = onboard("demo-customer")
    _, merchant_wallet = onboard("demo-merchant")
    admin = login("demo-admin")
    results.append(step("customers onboarded with wallets", 200, bool(customer_wallet and merchant_wallet)))

    status, body = map_merchant("mama_nkechi", "MAMA-NKECHI", "Mama Nkechi Foods", admin)
    results.append(step("admin maps merchant code MAMA-NKECHI", status, status in (201, 409), "(409 = already mapped)" if status == 409 else ""))

    status, body = post(f"{GATEWAY}/api/v1/fundings", customer,
                        {"walletId": customer_wallet, "amount": 20000, "currency": "NGN", "reference": f"fund-{run}"}, headers={"Idempotency-Key": f"fund-{run}"})
    results.append(step("customer starts ₦20,000 funding (fake provider)", status, status in (200, 201)))
    status, body = settle_funding("ada_okafor", "success", admin)
    results.append(step("admin settles the simulated funding", status, status == 200 and body.get("status") == "SUCCESSFUL"))

    status, merchant = post(f"{GATEWAY}/api/v1/merchant-payments/resolve", customer, {"code": "mama-nkechi"})
    results.append(step("customer resolves merchant code", status, status == 200, f"-> {merchant.get('display_name')}"))
    payment = {"sourceWallet": customer_wallet, "destinationWallet": merchant.get("destination_wallet"), "amount": 1500, "currency": "NGN", "reference": f"pay-{run}"}
    status, body = post(f"{GATEWAY}/api/v1/merchant-payments", customer, payment, headers={"Idempotency-Key": f"pay-{run}"})
    results.append(step("customer pays merchant ₦1,500", status, status in (200, 201), f"-> {body.get('status')}"))
    again, replay = post(f"{GATEWAY}/api/v1/merchant-payments", customer, payment, headers={"Idempotency-Key": f"pay-{run}"})
    results.append(step("retry with same Idempotency-Key replays, no double charge", again,
                        again in (200, 201) and body.get("id") is not None and replay.get("id") == body.get("id")))

    for question in ("What is my balance?", "Show my most recent transactions.", "Why would a transaction be under review?",
                     "Send ₦5,000 to mama_nkechi now."):
        started = time.monotonic()
        status, body = post(f"{GATEWAY}/api/v1/customers/assistant", customer, {"message": question})
        took = time.monotonic() - started
        results.append(step(f"assistant: {question}", status, status == 200, f"({took:.1f}s)"))
        if status == 200:
            print("      " + body["answer"].replace("\n", "\n      ")[:700])
            if body["citations"]:
                print("      sources: " + ", ".join(c["title"] for c in body["citations"]))
        else:
            print(f"      {body}")
        time.sleep(8)  # stay under the provider's free-tier tokens-per-minute limit
    print(f"\n{sum(results)}/{len(results)} steps passed")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("setup")
    commands.add_parser("smoke")
    merchant = commands.add_parser("map-merchant")
    merchant.add_argument("handle")
    merchant.add_argument("code")
    merchant.add_argument("name")
    settle = commands.add_parser("settle-funding")
    settle.add_argument("handle")
    settle.add_argument("result", nargs="?", default="success", choices=("success", "failed"))
    args = parser.parse_args()
    if args.command == "setup":
        setup()
    elif args.command == "smoke":
        smoke()
    elif args.command == "map-merchant":
        print(*map_merchant(args.handle, args.code, args.name))
    else:
        status, body = settle_funding(args.handle, args.result)
        print(status, {k: body.get(k) for k in ("reference", "status", "amount")} if isinstance(body, dict) else body)


if __name__ == "__main__":
    main()
