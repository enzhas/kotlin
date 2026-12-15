"""Integration tests use random temporary accounts and an isolated database."""
import json
import secrets
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
import uuid
from pathlib import Path
from server import make_server, connect


class AccountApiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.path = str(Path(cls.temp.name) / 'test.sqlite3')
        cls.server = make_server(port=0, database=cls.path)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = f'http://127.0.0.1:{cls.server.server_port}'

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()
        cls.temp.cleanup()

    def request(self, path, data=None, token=None):
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        request = urllib.request.Request(self.url + path, json.dumps(data).encode() if data is not None else None, headers)
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                return response.status, json.load(response)
        except urllib.error.HTTPError as error:
            with error:
                return error.code, json.load(error)

    def register(self):
        credentials = {'email': secrets.token_hex(8) + '@example.org',
                       'password': secrets.token_urlsafe(16), 'name': secrets.token_hex(4)}
        status, result = self.request('/auth/register', credentials)
        self.assertEqual(200, status)
        return credentials, result

    def test_registration_profile_login_expiration_and_logout(self):
        credentials, account = self.register()
        status, user = self.request('/me', token=account['token'])
        self.assertEqual(200, status)
        self.assertEqual(credentials['email'], user['email'])
        self.assertNotIn('password_hash', user)
        self.assertEqual(409, self.request('/auth/register', credentials)[0])
        invalid = dict(credentials, password=secrets.token_urlsafe(16))
        self.assertEqual(401, self.request('/auth/login', invalid)[0])
        status, login = self.request('/auth/login', credentials)
        self.assertEqual(200, status)
        self.assertEqual(account['user']['id'], login['user']['id'])
        self.assertEqual(200, self.request('/auth/logout', {}, login['token'])[0])
        self.assertEqual(401, self.request('/me', token=login['token'])[0])
        with connect(self.path) as db:
            row = db.execute('SELECT * FROM users WHERE id=?', (user['id'],)).fetchone()
            self.assertNotEqual(credentials['password'], row['password_hash'])
            db.execute('UPDATE sessions SET expires=0 WHERE user_id=?', (user['id'],))
        self.assertEqual(401, self.request('/me', token=account['token'])[0])

    def test_orders_require_auth_validate_owner_and_are_idempotent(self):
        _, first = self.register()
        _, second = self.register()
        order = {'id': str(uuid.uuid4()), 'name': secrets.token_hex(4),
                 'phone': ''.join(str(secrets.randbelow(10)) for _ in range(11)),
                 'address': secrets.token_hex(12),
                 'lines': [{'productId': 42, 'name': 'Test item', 'price': 1999, 'quantity': 2}]}
        self.assertEqual(401, self.request('/orders', order)[0])
        self.assertEqual(200, self.request('/orders', order, first['token'])[0])
        self.assertEqual(200, self.request('/orders', order, first['token'])[0])
        self.assertEqual(409, self.request('/orders', order, second['token'])[0])
        invalid = dict(order, id=str(uuid.uuid4()), lines=[])
        self.assertEqual(422, self.request('/orders', invalid, first['token'])[0])
        with connect(self.path) as db:
            self.assertEqual(1, db.execute('SELECT COUNT(*) FROM orders').fetchone()[0])

    def test_invalid_registration_and_guest_profile(self):
        self.assertEqual(401, self.request('/me')[0])
        self.assertEqual(422, self.request('/auth/register', {'email': 'invalid', 'password': 'short'})[0])


if __name__ == '__main__':
    unittest.main()
