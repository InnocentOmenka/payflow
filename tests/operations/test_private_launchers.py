"""Private configuration tests; no application, identity service or network is started."""
import contextlib
import io
import json
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]


class PrivateLauncherTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix='payflow-private-fixture-')
        self.root = Path(self.directory.name)
        self.config = self.root / 'fixture.env'
        self.config.write_text('\n'.join(f'{key}={value}' for key, value in {
            'WALLET_DATABASE_USERNAME': 'fixture-user',
            'WALLET_DATABASE_PASSWORD': 'fixture-wallet-only',
            'WALLET_JWT_ISSUER': 'http://localhost:8280/realms/payflow2',
            'WALLET_JWT_JWKS': 'http://localhost:8280/keys',
            'PAYFLOW_PLATFORM_ISSUER': 'http://localhost:8280/realms/payflow2',
            'PAYFLOW_PLATFORM_JWKS': 'http://localhost:8280/keys',
            'PAYFLOW2_ADMIN_PASSWORD': 'fixture-identity-only',
            'PAYFLOW2_IDENTITY_DB_PASSWORD': 'fixture-identity-db-only',
            'REDIS_PORT': '6380',
        }.items()))
        self.config.chmod(0o600)

    def tearDown(self):
        self.directory.cleanup()

    def launch(self, service):
        with patch('sys.argv', ['run-local.py', service, '--env-file', str(self.config)]), patch('os.execvpe') as execute, patch('os.chdir'):
            runpy.run_path(str(ROOT / 'infra/payflow2/run-local.py'), run_name='__main__')
        return execute.call_args.args

    def test_wallet_process_receives_no_identity_admin_credentials(self):
        executable, arguments, environment = self.launch('wallet')
        self.assertEqual('java', executable)
        self.assertNotIn('fixture-wallet-only', ' '.join(arguments))
        self.assertEqual('fixture-wallet-only', environment['WALLET_DATABASE_PASSWORD'])
        self.assertNotIn('PAYFLOW2_ADMIN_PASSWORD', environment)
        self.assertNotIn('PAYFLOW2_IDENTITY_DB_PASSWORD', environment)

    def test_gateway_process_receives_no_wallet_database_credentials(self):
        _, _, environment = self.launch('gateway')
        self.assertNotIn('WALLET_DATABASE_PASSWORD', environment)
        self.assertNotIn('PAYFLOW2_ADMIN_PASSWORD', environment)
        self.assertEqual('8088', environment['GATEWAY_SERVER_PORT'])

    def test_broad_permissions_and_invalid_keys_are_rejected(self):
        self.config.chmod(0o644)
        with self.assertRaisesRegex(SystemExit, '0600'):
            self.launch('wallet')
        self.config.chmod(0o600)
        self.config.write_text('invalid key=fixture\n')
        with self.assertRaisesRegex(SystemExit, 'Invalid environment key'):
            self.launch('wallet')

    def test_token_refresh_replaces_file_privately_without_printing_content(self):
        secret = self.root / 'client-secret'
        secret.write_text('fixture-metrics-secret')
        secret.chmod(0o600)
        output = self.root / 'metrics-token'
        output.write_text('expired-fixture')
        output.chmod(0o644)
        response = contextlib.closing(io.BytesIO(json.dumps({'access_token': 'fixture-new-token', 'expires_in': 300}).encode()))
        with patch('sys.argv', ['refresh-token.py', '--secret-file', str(secret), '--output', str(output)]), patch('urllib.request.urlopen', return_value=response), patch('time.sleep', side_effect=KeyboardInterrupt), contextlib.redirect_stdout(io.StringIO()) as console:
            with self.assertRaises(KeyboardInterrupt):
                runpy.run_path(str(ROOT / 'infra/observability/refresh-token.py'), run_name='__main__')
        self.assertEqual('fixture-new-token', output.read_text())
        self.assertEqual(0o600, output.stat().st_mode & 0o777)
        self.assertEqual('', console.getvalue())
        self.assertEqual([], list(self.root.glob('.metrics-*')))

    def test_token_refresh_refuses_nonlocal_endpoint_before_reading_secret(self):
        with patch('sys.argv', ['refresh-token.py', '--secret-file', '/missing', '--output', str(self.root/'token'), '--token-uri', 'https://example.test/token']):
            with self.assertRaisesRegex(SystemExit, 'Local HTTP'):
                runpy.run_path(str(ROOT / 'infra/observability/refresh-token.py'), run_name='__main__')

    def test_provider_secret_helper_refuses_live_keys_without_calling_kubernetes(self):
        self.config.write_text('PAYSTACK_TEST_SECRET_KEY=sk_live_fixture_invalid\nPAYSTACK_WEBHOOK_SIGNING_SECRET=whsec_'+'b'*24+'\nPAYSTACK_INTEGRATION_ID=123\n')
        with patch('sys.argv', ['create-paystack-secret.py','--env-file',str(self.config)]), patch('subprocess.run') as kubectl:
            with self.assertRaisesRegex(SystemExit, 'TEST key'):
                runpy.run_path(str(ROOT/'infra/payflow2/create-paystack-secret.py'),run_name='__main__')
            kubectl.assert_not_called()

    def test_provider_secret_helper_uses_only_stdin_for_test_credentials(self):
        key='sk_test_'+'a'*24;signing='whsec_'+'b'*24
        self.config.write_text('PAYSTACK_TEST_SECRET_KEY='+key+'\nPAYSTACK_WEBHOOK_SIGNING_SECRET='+signing+'\nPAYSTACK_INTEGRATION_ID=123\n')
        fake_result=type('Result',(),{'stdout':b'','returncode':0})()
        with patch('sys.argv', ['create-paystack-secret.py','--env-file',str(self.config)]), patch('subprocess.run',return_value=fake_result) as kubectl, contextlib.redirect_stdout(io.StringIO()) as console:
            runpy.run_path(str(ROOT/'infra/payflow2/create-paystack-secret.py'),run_name='__main__')
        args,kwargs=kubectl.call_args
        self.assertNotIn(key,' '.join(args[0]));self.assertNotIn(signing,' '.join(args[0]))
        self.assertEqual(key,json.loads(kwargs['input'])['stringData']['secret-key'])
        self.assertNotIn(key,console.getvalue());self.assertNotIn(signing,console.getvalue())


if __name__ == '__main__':
    unittest.main()
