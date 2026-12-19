const express = require('express');
const http = require('node:http');
const https = require('node:https');
const path = require('node:path');
const fs = require('node:fs');
const crypto = require('node:crypto');
const { promisify } = require('node:util');
const { DatabaseSync } = require('node:sqlite');
const { Server } = require('socket.io');

const scrypt = promisify(crypto.scrypt);
const app = express();
const tls = process.env.TLS_CERT && process.env.TLS_KEY;
const server = tls ? https.createServer({ cert: fs.readFileSync(process.env.TLS_CERT), key: fs.readFileSync(process.env.TLS_KEY) }, app) : http.createServer(app);
const port = Number(process.env.PORT || 3000);
const dataDir = path.join(__dirname, 'data');
fs.mkdirSync(dataDir, { recursive: true });
const db = new DatabaseSync(path.join(dataDir, 'syncroom.sqlite'));
db.exec(`PRAGMA journal_mode=WAL;
  CREATE TABLE IF NOT EXISTS users (id INTEGER PRIMARY KEY, name TEXT NOT NULL, email TEXT UNIQUE NOT NULL, password TEXT NOT NULL);
  CREATE TABLE IF NOT EXISTS sessions (token TEXT PRIMARY KEY, user_id INTEGER NOT NULL, expires INTEGER NOT NULL);`);
const hashToken = token => crypto.createHash('sha256').update(token).digest('hex');
const cookieToken = headers => (headers.cookie || '').split(';').map(s => s.trim()).find(s => s.startsWith('syncroom='))?.slice(9) || '';
function currentUser(headers) {
  const token = cookieToken(headers);
  if (!/^[a-f0-9]{64}$/.test(token)) return null;
  return db.prepare('SELECT users.id, users.name, users.email FROM sessions JOIN users ON users.id=sessions.user_id WHERE sessions.token=? AND sessions.expires>?').get(hashToken(token), Date.now()) || null;
}
function sameOrigin(req) {
  if (!req.headers.origin) return req.headers['sec-fetch-site'] !== 'cross-site';
  try { return new URL(req.headers.origin).host === req.headers.host; } catch { return false; }
}
if (process.env.TRUST_PROXY === '1') app.set('trust proxy', 1);
app.disable('x-powered-by');
app.use((req, res, next) => {
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('Referrer-Policy', 'same-origin');
  res.setHeader('Permissions-Policy', 'camera=(self), microphone=(self), display-capture=(self)');
  res.setHeader('Content-Security-Policy', "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; connect-src 'self' ws: wss:; media-src 'self' blob:; img-src 'self' data: blob:; object-src 'none'; base-uri 'self'; frame-ancestors 'none'");
  if (req.path.startsWith('/api/')) res.setHeader('Cache-Control', 'no-store');
  if (req.method === 'POST' && !sameOrigin(req)) return res.status(403).json({ error: 'Invalid origin.' });
  next();
});
app.use(express.json({ limit: '8kb' }));
const attempts = new Map();
function rateLimited(req, res, next) {
  const key = req.ip; const now = Date.now();
  const entry = attempts.get(key);
  if (!entry || entry.until < now) attempts.set(key, { count: 1, until: now + 15 * 60_000 });
  else if (++entry.count > 30) return res.status(429).json({ error: 'Too many attempts. Try again later.' });
  next();
}
setInterval(() => {
  for (const [key, val] of attempts) if (val.until < Date.now()) attempts.delete(key);
  db.prepare('DELETE FROM sessions WHERE expires <= ?').run(Date.now());
}, 60_000).unref();
function setSession(res, userId, req) {
  const token = crypto.randomBytes(32).toString('hex');
  db.prepare('INSERT INTO sessions(token,user_id,expires) VALUES(?,?,?)').run(hashToken(token), userId, Date.now() + 7 * 86400_000);
  res.cookie('syncroom', token, { httpOnly: true, sameSite: 'strict', secure: req.secure || process.env.COOKIE_SECURE === '1', maxAge: 7 * 86400_000, path: '/' });
}
app.get('/api/me', (req, res) => res.json({ user: currentUser(req.headers) }));
app.post('/api/register', rateLimited, async (req, res) => {
  const name = String(req.body.name || '').trim();
  const email = String(req.body.email || '').trim().toLowerCase();
  const password = String(req.body.password || '');
  if (name.length < 2 || name.length > 40 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 254 || password.length < 8 || password.length > 128)
    return res.status(400).json({ error: 'Use a name of 2–40 characters, a valid email and a password of 8–128 characters.' });
  const salt = crypto.randomBytes(16).toString('hex');
  const digest = (await scrypt(password, salt, 64)).toString('hex');
  try {
    const result = db.prepare('INSERT INTO users(name,email,password) VALUES(?,?,?)').run(name, email, `${salt}:${digest}`);
    const user = { id: Number(result.lastInsertRowid), name, email };
    setSession(res, user.id, req); res.status(201).json({ user });
  } catch (err) {
    if (String(err.message).includes('UNIQUE')) return res.status(409).json({ error: 'An account with that email already exists.' });
    throw err;
  }
});
app.post('/api/login', rateLimited, async (req, res) => {
  const email = String(req.body.email || '').trim().toLowerCase();
  const password = String(req.body.password || '');
  if (password.length > 128) return res.status(401).json({ error: 'Invalid email or password.' });
  const row = db.prepare('SELECT * FROM users WHERE email=?').get(email);
  const [salt, saved] = row ? row.password.split(':') : ['00000000000000000000000000000000', '00'.repeat(64)];
  const digest = await scrypt(password, salt, 64);
  if (!row || !crypto.timingSafeEqual(digest, Buffer.from(saved, 'hex'))) return res.status(401).json({ error: 'Invalid email or password.' });
  setSession(res, row.id, req);
  res.json({ user: { id: row.id, name: row.name, email: row.email } });
});
app.post('/api/logout', (req, res) => {
  const token = cookieToken(req.headers);
  if (token) db.prepare('DELETE FROM sessions WHERE token=?').run(hashToken(token));
  res.clearCookie('syncroom', { path: '/' });
  for (const socket of io.sockets.sockets.values()) if (socket.handshake.headers.cookie === req.headers.cookie) socket.disconnect(true);
  res.json({ ok: true });
});
app.get('/api/ice', (req, res) => {
  if (!currentUser(req.headers)) return res.sendStatus(401);
  const iceServers = [{ urls: process.env.STUN_URL || 'stun:stun.l.google.com:19302' }];
  if (process.env.TURN_URL && process.env.TURN_USERNAME && process.env.TURN_PASSWORD)
    iceServers.push({ urls: process.env.TURN_URL, username: process.env.TURN_USERNAME, credential: process.env.TURN_PASSWORD });
  res.json({ iceServers });
});
app.use(express.static(path.join(__dirname, 'public')));
const io = new Server(server, { maxHttpBufferSize: 3 * 1024 * 1024, allowRequest: (req, cb) => cb(null, sameOrigin(req)) });
io.use((socket, next) => {
  const user = currentUser(socket.request.headers);
  if (!user) return next(new Error('Please sign in again.'));
  socket.data.user = user; next();
});
const rooms = new Map();
function leave(socket) {
  const code = socket.data.room;
  const room = rooms.get(code);
  if (!room) return;
  room.members.delete(socket.id);
  socket.to(code).emit('peer:left', socket.id);
  socket.leave(code); socket.data.room = null;
  if (!room.members.size) rooms.delete(code);
}
function active(socket) { return rooms.get(socket.data.room); }
io.on('connection', socket => {
  let joinAttempts = 0, joinWindow = Date.now();
  socket.on('room:join', (raw, ack) => {
    if (typeof ack !== 'function') return;
    if (Date.now() - joinWindow > 60_000) { joinWindow = Date.now(); joinAttempts = 0; }
    if (++joinAttempts > 20) return ack({ error: 'Too many attempts. Try again in a minute.' });
    if (!currentUser(socket.request.headers)) return ack({ error: 'Please sign in again.' });
    let code = String(raw || '').trim().toUpperCase();
    const creating = !code;
    if (creating) {
      do { code = crypto.randomBytes(5).toString('hex').toUpperCase(); } while (rooms.has(code));
    }
    if (!/^[A-Z0-9]{10}$/.test(code)) return ack({ error: 'Enter a 10 character room code.' });
    if (!creating && !rooms.has(code)) return ack({ error: 'Room not found. Ask the host for a current code.' });
    if (socket.data.room) leave(socket);
    let room = rooms.get(code);
    if (!room) { room = { members: new Map(), strokes: [] }; rooms.set(code, room); }
    if (room.members.size >= 4) return ack({ error: 'This room is full (4 people).' });
    const peers = Array.from(room.members, ([id, user]) => ({ id, name: user.name }));
    room.members.set(socket.id, socket.data.user); socket.data.room = code; socket.join(code);
    ack({ code, peers, strokes: room.strokes, selfId: socket.id });
    socket.to(code).emit('peer:joined', { id: socket.id, name: socket.data.user.name });
  });
  socket.on('signal', ({ to, data } = {}) => {
    const room = active(socket);
    if (!room?.members.has(to) || !data || JSON.stringify(data).length > 65536) return;
    if (!['offer', 'answer', 'ice'].includes(data.type)) return;
    io.to(to).emit('signal', { from: socket.id, data });
  });
  socket.on('board:stroke', stroke => {
    const room = active(socket);
    if (!room || !stroke || !['pen', 'erase'].includes(stroke.tool)) return;
    const point = p => Array.isArray(p) && p.length === 2 && p.every(n => Number.isFinite(n) && n >= 0 && n <= 1);
    if (!point(stroke.from) || !point(stroke.to) || !/^#[0-9a-f]{6}$/i.test(stroke.color)) return;
    const clean = { tool: stroke.tool, color: stroke.color, from: stroke.from, to: stroke.to };
    room.strokes.push(clean); if (room.strokes.length > 5000) room.strokes.shift();
    socket.to(socket.data.room).emit('board:stroke', clean);
  });
  socket.on('board:clear', () => {
    const room = active(socket); if (!room) return;
    room.strokes = []; socket.to(socket.data.room).emit('board:clear');
  });
  socket.on('file:share', (file, ack) => {
    const room = active(socket);
    if (!room || !file || !Buffer.isBuffer(file.data) || file.data.length > 2 * 1024 * 1024 || typeof file.name !== 'string') {
      if (typeof ack === 'function') ack({ error: 'File must be 2 MB or smaller.' }); return;
    }
    const name = path.basename(file.name).replace(/[^\w.() -]/g, '_').slice(0, 120) || 'file';
    socket.to(socket.data.room).emit('file:share', { name, data: file.data, sender: socket.data.user.name });
    if (typeof ack === 'function') ack({ ok: true });
  });
  socket.on('room:leave', () => leave(socket));
  socket.on('disconnect', () => leave(socket));
});
server.listen(port, () => console.log(`SyncRoom is running at ${tls ? 'https' : 'http'}://localhost:${port}`));
