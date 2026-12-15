"""Small local teaching backend. Python 3 standard library; no packages or seeded accounts.
Run: python3 backend/server.py
Use HTTPS via a reverse proxy before hosting this service outside your own computer.
"""
import argparse
import hashlib
import hmac
import json
import re
import secrets
import sqlite3
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class ApiError(Exception):
    def __init__(self, status, message):
        self.status, self.message = status, message


def connect(path):
    db = sqlite3.connect(path, timeout=15)
    db.row_factory = sqlite3.Row
    db.execute('PRAGMA foreign_keys=ON')
    return db


def initialize(path):
    with connect(path) as db:
        db.executescript('''
        CREATE TABLE IF NOT EXISTS users (
            id TEXT PRIMARY KEY, email TEXT UNIQUE NOT NULL, name TEXT NOT NULL,
            salt TEXT NOT NULL, password_hash TEXT NOT NULL, created_at INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS sessions (
            token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id), expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS orders (
            id TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id),
            payload TEXT NOT NULL, created_at INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS login_attempts (
            address TEXT PRIMARY KEY, window INTEGER NOT NULL, count INTEGER NOT NULL);
        ''')


def password_hash(password, salt):
    return hashlib.pbkdf2_hmac('sha256', password.encode(), bytes.fromhex(salt), 600_000).hex()


def token_hash(token):
    return hashlib.sha256(token.encode()).hexdigest()


def profile(row):
    return dict(id=row['id'], email=row['email'], name=row['name'], createdAt=row['created_at'])


def text(data, key, minimum, maximum):
    value = data.get(key)
    if not isinstance(value, str) or not minimum <= len(value.strip()) <= maximum:
        raise ApiError(422, 'Invalid ' + key)
    return value.strip()


class Handler(BaseHTTPRequestHandler):
    # Do not write request bodies, emails, passwords or bearer tokens to logs.
    def log_message(self, *_):
        pass

    def respond(self, status, body):
        payload = json.dumps(body).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(payload)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        self.handle_api()

    def do_POST(self):
        self.handle_api()

    def handle_api(self):
        try:
            with connect(self.server.database) as db:
                result = self.route(db)
            self.respond(200, result)
        except ApiError as error:
            self.respond(error.status, {'error': error.message})
        except (json.JSONDecodeError, UnicodeDecodeError, ValueError, TypeError):
            self.respond(400, {'error': 'Invalid request'})
        except sqlite3.IntegrityError:
            self.respond(409, {'error': 'Account or order already exists'})
        except Exception:
            self.respond(500, {'error': 'Server error'})

    def body(self):
        size = int(self.headers.get('Content-Length', '0'))
        if not 0 < size <= 100_000:
            raise ApiError(413, 'Invalid request size')
        data = json.loads(self.rfile.read(size))
        if not isinstance(data, dict):
            raise ApiError(422, 'Expected an object')
        return data

    def current_user(self, db):
        auth = self.headers.get('Authorization', '')
        if not auth.startswith('Bearer '):
            raise ApiError(401, 'Sign in required')
        row = db.execute('''SELECT users.* FROM sessions JOIN users ON users.id=sessions.user_id
                            WHERE token_hash=? AND expires>?''',
                         (token_hash(auth[7:]), int(time.time()))).fetchone()
        if row is None:
            raise ApiError(401, 'Session expired')
        return row

    def limit_auth(self, db):
        # Persist the counter even when a login fails and the surrounding transaction rolls back.
        now = int(time.time())
        with connect(self.server.database) as counter:
            row = counter.execute('SELECT * FROM login_attempts WHERE address=?', (self.client_address[0],)).fetchone()
            start = row['window'] if row and now - row['window'] < 60 else now
            count = row['count'] + 1 if row and start == row['window'] else 1
            counter.execute('INSERT OR REPLACE INTO login_attempts VALUES (?, ?, ?)',
                            (self.client_address[0], start, count))
        if count > 20:
            raise ApiError(429, 'Please wait before trying again')

    def route(self, db):
        if self.command == 'GET' and self.path == '/health':
            return {'status': 'ok'}
        if self.command == 'POST' and self.path in ('/auth/register', '/auth/login'):
            self.limit_auth(db)
            data = self.body()
            email = text(data, 'email', 3, 254).lower()
            if not re.fullmatch(r'[^\s@]+@[^\s@]+\.[^\s@]+', email):
                raise ApiError(422, 'Invalid email')
            password = data.get('password')
            if not isinstance(password, str) or not 8 <= len(password) <= 128:
                raise ApiError(422, 'Password must contain 8 to 128 characters')
            row = db.execute('SELECT * FROM users WHERE email=?', (email,)).fetchone()
            if self.path == '/auth/register':
                if row:
                    raise ApiError(409, 'Email already registered')
                name = text(data, 'name', 2, 80)
                salt = secrets.token_hex(16)
                db.execute('INSERT INTO users VALUES (?, ?, ?, ?, ?, ?)',
                           (str(uuid.uuid4()), email, name, salt, password_hash(password, salt), int(time.time() * 1000)))
                row = db.execute('SELECT * FROM users WHERE email=?', (email,)).fetchone()
            else:
                # Perform hashing even for an unknown account.
                candidate = password_hash(password, row['salt'] if row else '00' * 16)
                if not row or not hmac.compare_digest(candidate, row['password_hash']):
                    raise ApiError(401, 'Invalid email or password')
            token = secrets.token_urlsafe(32)
            db.execute('DELETE FROM sessions WHERE expires<=?', (int(time.time()),))
            db.execute('INSERT INTO sessions VALUES (?, ?, ?)',
                       (token_hash(token), row['id'], int(time.time()) + 30 * 86400))
            return {'token': token, 'user': profile(row)}
        user = self.current_user(db)
        if self.command == 'GET' and self.path == '/me':
            return profile(user)
        if self.command == 'POST' and self.path == '/auth/logout':
            db.execute('DELETE FROM sessions WHERE token_hash=?', (token_hash(self.headers['Authorization'][7:]),))
            return {'status': 'ok'}
        if self.command == 'POST' and self.path == '/orders':
            data = self.body()
            order_id = str(uuid.UUID(text(data, 'id', 36, 36)))
            existing = db.execute('SELECT user_id FROM orders WHERE id=?', (order_id,)).fetchone()
            if existing:
                if existing['user_id'] != user['id']:
                    raise ApiError(409, 'Order conflict')
                # Idempotency: a worker retry after a lost response does not create a second order.
                return {'id': order_id, 'status': 'ACCEPTED'}
            text(data, 'name', 2, 80)
            phone = text(data, 'phone', 10, 40)
            if not 10 <= sum(c.isdigit() for c in phone) <= 15:
                raise ApiError(422, 'Invalid phone')
            text(data, 'address', 8, 300)
            lines = data.get('lines')
            if not isinstance(lines, list) or not 1 <= len(lines) <= 500:
                raise ApiError(422, 'Empty order')
            for line in lines:
                if not isinstance(line, dict):
                    raise ApiError(422, 'Invalid line')
                text(line, 'name', 1, 300)
                for key, low, high in [('productId', 1, 1_000_000), ('price', 0, 100_000_000), ('quantity', 1, 99)]:
                    if type(line.get(key)) is not int or not low <= line[key] <= high:
                        raise ApiError(422, 'Invalid ' + key)
            db.execute('INSERT INTO orders VALUES (?, ?, ?, ?)',
                       (order_id, user['id'], json.dumps(data), int(time.time() * 1000)))
            return {'id': order_id, 'status': 'ACCEPTED'}
        raise ApiError(404, 'Not found')


def make_server(host='127.0.0.1', port=8000, database=None):
    database = str(database or Path(__file__).with_name('shop.sqlite3'))
    initialize(database)
    server = ThreadingHTTPServer((host, port), Handler)
    server.database = database
    return server


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', default='127.0.0.1')
    parser.add_argument('--port', type=int, default=8000)
    args = parser.parse_args()
    server = make_server(args.host, args.port)
    print(f'Backend ready: http://{args.host}:{args.port} (Ctrl+C to stop)', flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
