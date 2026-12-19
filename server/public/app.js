const $ = id => document.getElementById(id);
let user = null, registerMode = false, socket = null, roomCode = '', selfId = '';
let localStream = new MediaStream(), screenTrack = null, iceServers = [];
const peers = new Map(), names = new Map();
let tool = 'pen', drawing = false, lastPoint = null;
const canvas = $('board'), ctx = canvas.getContext('2d');
const show = view => { for (const id of ['authView','lobby','roomView']) $(id).hidden = id !== view; };
async function api(path, body) {
  const response = await fetch('/api/' + path, body === undefined ? {} : {
    method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)
  });
  const data = await response.json();
  if (!response.ok) throw new Error(data.error || 'Request failed.');
  return data;
}
function authMode(register) {
  registerMode = register;
  $('nameLabel').hidden = !register; $('displayName').required = register;
  $('loginTab').classList.toggle('active', !register); $('registerTab').classList.toggle('active', register);
  $('authTitle').textContent = register ? 'Create your account' : 'Welcome back';
  $('authDesc').textContent = register ? 'Set up your workspace profile.' : 'Sign in to enter your workspace.';
  $('authSubmit').textContent = register ? 'Create account →' : 'Sign in →';
  $('password').autocomplete = register ? 'new-password' : 'current-password';
  $('authError').textContent = '';
}
function signedIn(profile) {
  user = profile; $('accountName').textContent = profile.name; $('logout').hidden = false;
  $('password').value = ''; show('lobby');
}
function signedOut() {
  user = null; $('accountName').textContent = ''; $('logout').hidden = true;
  show('authView'); authMode(false);
}
$('loginTab').onclick = () => authMode(false);
$('registerTab').onclick = () => authMode(true);
$('authForm').onsubmit = async event => {
  event.preventDefault(); $('authError').textContent = ''; $('authSubmit').disabled = true;
  try {
    const data = await api(registerMode ? 'register' : 'login', {
      name:$('displayName').value, email:$('email').value, password:$('password').value
    });
    signedIn(data.user);
  } catch (err) { $('authError').textContent = err.message; }
  finally { $('authSubmit').disabled = false; }
};
$('logout').onclick = async () => {
  try { await api('logout', {}); resetRoom(); if (socket) socket.disconnect(); socket = null; signedOut(); }
  catch (err) { $('roomMessage').textContent = err.message; $('lobbyError').textContent = err.message; }
};
api('me').then(data => data.user ? signedIn(data.user) : signedOut()).catch(() => signedOut());

function notice(message) { $('roomMessage').textContent = message; }
function emitAck(event, value) {
  return new Promise((resolve, reject) => socket.timeout(10000).emit(event, value, (err, result) => {
    if (err || result?.error) reject(new Error(result?.error || 'Connection timed out.'));
    else resolve(result);
  }));
}
async function connectSocket() {
  if (socket?.connected) return;
  if (socket) socket.disconnect();
  socket = io({ autoConnect:false, reconnection:false });
  socket.on('signal', receiveSignal);
  socket.on('peer:joined', peer => { names.set(peer.id, peer.name); });
  socket.on('peer:left', id => { closePeer(id); names.delete(id); updateCount(); });
  socket.on('board:stroke', drawStroke);
  socket.on('board:clear', clearCanvas);
  socket.on('file:share', receiveFile);
  socket.on('disconnect', () => {
    if (roomCode) { resetRoom(); show('lobby'); $('lobbyError').textContent = 'Disconnected. Join the room again.'; }
  });
  await new Promise((resolve, reject) => {
    socket.once('connect', resolve); socket.once('connect_error', err => reject(new Error(err.message)));
    socket.connect();
  });
}
function stopMedia() {
  localStream.getTracks().forEach(t => t.stop()); localStream = new MediaStream();
  if (screenTrack) { screenTrack.onended = null; screenTrack.stop(); screenTrack = null; }
}
function resetRoom() {
  roomCode = ''; selfId = ''; for (const id of [...peers.keys()]) closePeer(id);
  names.clear(); stopMedia(); $('videos').replaceChildren(); clearCanvas();
  $('fileList').replaceChildren(); const empty = document.createElement('li');
  empty.className = 'empty'; empty.textContent = 'No files shared yet.'; $('fileList').append(empty);
  notice('');
}
async function enterRoom(code) {
  $('lobbyError').textContent = ''; $('createRoom').disabled = true;
  try {
    await connectSocket();
    iceServers = (await api('ice')).iceServers;
    try { localStream = await navigator.mediaDevices.getUserMedia({ video:true, audio:true }); }
    catch { localStream = new MediaStream(); }
    const result = await emitAck('room:join', code);
    roomCode = result.code; selfId = result.selfId; $('roomCode').textContent = roomCode;
    show('roomView'); addTile(selfId, user.name + ' (you)', localStream, true);
    for (const stroke of result.strokes) drawStroke(stroke);
    updateControls();
    for (const peer of result.peers) { names.set(peer.id, peer.name); await createPeer(peer.id, true); }
    updateCount();
    if (!localStream.getTracks().length) notice('Camera and microphone are off. Use the controls to enable them.');
  } catch (err) {
    if (roomCode && socket?.connected) socket.emit('room:leave');
    resetRoom(); show('lobby'); $('lobbyError').textContent = err.message;
  } finally { $('createRoom').disabled = false; }
}
$('createRoom').onclick = () => enterRoom('');
$('joinForm').onsubmit = event => { event.preventDefault(); enterRoom($('roomInput').value.trim().toUpperCase()); };
$('leaveRoom').onclick = () => { if (socket?.connected) socket.emit('room:leave'); resetRoom(); show('lobby'); };
$('copyCode').onclick = async () => {
  try { await navigator.clipboard.writeText(roomCode); notice('Room code copied.'); }
  catch { notice('Room code: ' + roomCode); }
};
function addTile(id, name, stream, muted = false) {
  const tile = document.createElement('div'); tile.className = 'video-tile'; tile.id = 'tile-' + id;
  const video = document.createElement('video'); video.autoplay = true; video.playsInline = true;
  video.muted = muted; video.srcObject = stream;
  const label = document.createElement('span'); label.textContent = name;
  tile.append(video, label); $('videos').append(tile); video.play().catch(() => {});
  updateCount(); return video;
}
function updateCount() {
  const n = $('videos').children.length; $('participantCount').textContent = n + (n === 1 ? ' participant' : ' participants');
}
function closePeer(id) {
  const peer = peers.get(id); if (peer) { peer.pc.onicecandidate = null; peer.pc.close(); peers.delete(id); }
  $('tile-' + id)?.remove();
}
function currentTrack(kind) {
  if (kind === 'video' && screenTrack) return screenTrack;
  return localStream.getTracks().find(t => t.kind === kind) || null;
}
async function attachTracks(pc) {
  for (const tr of pc.getTransceivers()) {
    const kind = tr.receiver.track.kind;
    if (kind === 'audio' || kind === 'video') {
      tr.direction = 'sendrecv'; await tr.sender.replaceTrack(currentTrack(kind));
    }
  }
}
async function createPeer(id, initiator) {
  if (peers.has(id)) return peers.get(id);
  const pc = new RTCPeerConnection({ iceServers });
  const peer = { pc, stream:new MediaStream(), candidates:[] }; peers.set(id, peer);
  pc.onicecandidate = event => { if (event.candidate) socket.emit('signal', { to:id, data:{ type:'ice', candidate:event.candidate } }); };
  pc.ontrack = event => {
    if (!peer.stream.getTracks().some(t => t.id === event.track.id)) peer.stream.addTrack(event.track);
    if (!$('tile-' + id)) addTile(id, names.get(id) || 'Participant', peer.stream);
    const video = $('tile-' + id)?.querySelector('video'); if (video) video.play().catch(() => {});
  };
  pc.onconnectionstatechange = () => {
    if (pc.connectionState === 'failed') notice('A call connection failed. Check your network or TURN configuration.');
  };
  if (initiator) {
    pc.addTransceiver('audio', { direction:'sendrecv' }); pc.addTransceiver('video', { direction:'sendrecv' });
    await attachTracks(pc);
    await pc.setLocalDescription(await pc.createOffer());
    socket.emit('signal', { to:id, data:{ type:'offer', description:pc.localDescription } });
  }
  return peer;
}
async function receiveSignal({from, data}) {
  try {
    const peer = await createPeer(from, false), pc = peer.pc;
    if (data.type === 'ice') {
      if (pc.remoteDescription) await pc.addIceCandidate(data.candidate);
      else peer.candidates.push(data.candidate);
    } else if (data.type === 'offer' || data.type === 'answer') {
      await pc.setRemoteDescription(data.description);
      if (data.type === 'offer') {
        await attachTracks(pc); await pc.setLocalDescription(await pc.createAnswer());
        socket.emit('signal', { to:from, data:{ type:'answer', description:pc.localDescription } });
      }
      for (const candidate of peer.candidates.splice(0)) await pc.addIceCandidate(candidate);
    }
  } catch (err) { notice('Call connection error: ' + err.message); }
}
async function replaceKind(kind) {
  for (const {pc} of peers.values()) {
    const tr = pc.getTransceivers().find(t => t.receiver.track.kind === kind);
    if (tr) await tr.sender.replaceTrack(currentTrack(kind));
  }
  const video = $('tile-' + selfId)?.querySelector('video');
  if (video) video.srcObject = new MediaStream([...(localStream.getAudioTracks()), ...(currentTrack('video') ? [currentTrack('video')] : [])]);
}
function updateControls() {
  const mic = localStream.getAudioTracks()[0], cam = localStream.getVideoTracks()[0];
  $('micBtn').textContent = 'Mic ' + (mic?.enabled ? 'on' : 'off');
  $('camBtn').textContent = 'Camera ' + (cam?.enabled ? 'on' : 'off');
  $('shareScreen').textContent = screenTrack ? 'Stop sharing' : 'Share screen';
}
async function toggleMedia(kind) {
  try {
    let track = localStream.getTracks().find(t => t.kind === kind);
    if (!track || track.readyState === 'ended') {
      const stream = await navigator.mediaDevices.getUserMedia({ audio:kind === 'audio', video:kind === 'video' });
      track = stream.getTracks()[0]; localStream.addTrack(track); await replaceKind(kind);
    } else track.enabled = !track.enabled;
    updateControls();
  } catch { notice('Permission denied or device unavailable. Check browser permissions.'); }
}
$('micBtn').onclick = () => toggleMedia('audio');
$('camBtn').onclick = () => toggleMedia('video');
$('shareScreen').onclick = async () => {
  try {
    if (screenTrack) { await stopScreen(); return; }
    const stream = await navigator.mediaDevices.getDisplayMedia({ video:true });
    screenTrack = stream.getVideoTracks()[0]; screenTrack.onended = stopScreen;
    await replaceKind('video'); updateControls();
  } catch { notice('Screen sharing was cancelled or unavailable.'); }
};
async function stopScreen() {
  if (screenTrack) { screenTrack.onended = null; screenTrack.stop(); screenTrack = null; }
  await replaceKind('video'); updateControls();
}
function clearCanvas() { ctx.clearRect(0, 0, canvas.width, canvas.height); }
function drawStroke(stroke) {
  ctx.save(); ctx.globalCompositeOperation = stroke.tool === 'erase' ? 'destination-out' : 'source-over';
  ctx.strokeStyle = stroke.color; ctx.lineWidth = stroke.tool === 'erase' ? 30 : 4;
  ctx.lineCap = 'round'; ctx.beginPath(); ctx.moveTo(stroke.from[0]*canvas.width,stroke.from[1]*canvas.height);
  ctx.lineTo(stroke.to[0]*canvas.width,stroke.to[1]*canvas.height); ctx.stroke(); ctx.restore();
}
function point(event) {
  const r = canvas.getBoundingClientRect();
  return [Math.max(0,Math.min(1,(event.clientX-r.left)/r.width)), Math.max(0,Math.min(1,(event.clientY-r.top)/r.height))];
}
canvas.onpointerdown = event => { drawing = true; lastPoint = point(event); canvas.setPointerCapture(event.pointerId); };
canvas.onpointermove = event => {
  if (!drawing) return;
  const next = point(event), stroke = {tool, color:$('ink').value, from:lastPoint, to:next};
  drawStroke(stroke); if (socket?.connected) socket.emit('board:stroke', stroke); lastPoint = next;
};
canvas.onpointerup = canvas.onpointercancel = () => { drawing = false; lastPoint = null; };
function selectTool(value) {
  tool = value; $('penBtn').classList.toggle('active', tool === 'pen'); $('eraseBtn').classList.toggle('active', tool === 'erase');
}
$('penBtn').onclick = () => selectTool('pen'); $('eraseBtn').onclick = () => selectTool('erase');
$('clearBoard').onclick = () => { clearCanvas(); if (socket?.connected) socket.emit('board:clear'); };
function receiveFile({name, data, sender}) {
  const list = $('fileList'); list.querySelector('.empty')?.remove();
  const item = document.createElement('li'), link = document.createElement('a');
  const url = URL.createObjectURL(new Blob([data], {type:'application/octet-stream'}));
  link.href = url; link.download = name; link.textContent = 'Download ' + name;
  item.append(link, document.createTextNode(' · ' + sender)); list.append(item);
  link.onclick = () => setTimeout(() => URL.revokeObjectURL(url), 60000);
}
$('fileInput').onchange = async event => {
  const file = event.target.files[0]; if (!file) return;
  try {
    if (file.size > 2*1024*1024) throw new Error('Choose a file of 2 MB or smaller.');
    const data = await file.arrayBuffer();
    await emitAck('file:share', {name:file.name, data}); notice('File sent to room participants.');
  } catch (err) { notice(err.message); }
  finally { event.target.value = ''; }
};
