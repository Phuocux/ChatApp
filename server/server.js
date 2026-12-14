// Server chat HelloHAU chạy trên máy tính trong mạng LAN.
// Lưu tài khoản, bạn bè và tin nhắn vào file SQLite server/chat.db.
// Chạy:  cd server ; npm install ; npm start

const http = require("http");
const os = require("os");
const path = require("path");
const crypto = require("crypto");
const { DatabaseSync } = require("node:sqlite");
const fs = require("fs");
const { Server } = require("socket.io");

const PORT = process.env.PORT || 3000;
const DB_FILE = process.env.CHAT_DB || path.join(__dirname, "chat.db");
const AVATAR_DIR = process.env.AVATAR_DIR || path.join(__dirname, "avatars");
const MAX_AVATAR_BYTES = 2 * 1024 * 1024;
fs.mkdirSync(AVATAR_DIR, { recursive: true });
// Ảnh và GIF gửi trong tin nhắn
const UPLOAD_DIR = process.env.UPLOAD_DIR || path.join(__dirname, "uploads");
const MAX_UPLOAD_BYTES = 10 * 1024 * 1024;
const UPLOAD_NAME = /^[a-f0-9]{32}\.(jpg|png|gif|webp)$/;
fs.mkdirSync(UPLOAD_DIR, { recursive: true });

// ================= DATABASE =================

const db = new DatabaseSync(DB_FILE);
db.exec(`
  PRAGMA journal_mode = WAL;
  CREATE TABLE IF NOT EXISTS users (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL UNIQUE COLLATE NOCASE,
    password_hash TEXT NOT NULL,
    salt TEXT NOT NULL,
    created_at INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS sessions (
    token TEXT PRIMARY KEY,
    username TEXT NOT NULL,
    created_at INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    room_type TEXT NOT NULL,          -- 'public' hoặc 'dm'
    sender TEXT NOT NULL,
    target TEXT NOT NULL DEFAULT '',  -- người nhận khi room_type = 'dm'
    content TEXT NOT NULL,
    created_at INTEGER NOT NULL       -- mili giây
  );
  CREATE INDEX IF NOT EXISTS idx_messages_target ON messages(target);
  CREATE TABLE IF NOT EXISTS friendships (
    requester TEXT NOT NULL,
    addressee TEXT NOT NULL,
    status TEXT NOT NULL,             -- 'pending' hoặc 'accepted'
    created_at INTEGER NOT NULL,
    PRIMARY KEY (requester, addressee)
  );
`);

// Thêm cột mới cho file chat.db tạo từ bản cũ
function addColumnIfMissing(table, column, definition) {
  const cols = db.prepare(`PRAGMA table_info(${table})`).all().map((c) => c.name);
  if (!cols.includes(column)) db.exec(`ALTER TABLE ${table} ADD COLUMN ${column} ${definition}`);
}
addColumnIfMissing("users", "avatar_version", "INTEGER NOT NULL DEFAULT 0");
// client_id: mã do app tạo cho mỗi tin, để tin gửi lại từ hàng chờ không bị lưu 2 lần
addColumnIfMissing("messages", "client_id", "TEXT");
// message_type: 'text' hoặc 'image' (ảnh/GIF); file_name: tên file trong server/uploads
addColumnIfMissing("messages", "message_type", "TEXT NOT NULL DEFAULT 'text'");
addColumnIfMissing("messages", "file_name", "TEXT");
db.exec(
  "CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_client ON messages(sender, client_id) WHERE client_id IS NOT NULL"
);
// Nhóm chat: room_type = 'group', group_id = id nhóm
addColumnIfMissing("messages", "group_id", "INTEGER");
db.exec(`
  CREATE TABLE IF NOT EXISTS chat_groups (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    owner TEXT NOT NULL,
    created_at INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS group_members (
    group_id INTEGER NOT NULL,
    username TEXT NOT NULL,
    joined_at INTEGER NOT NULL,
    PRIMARY KEY (group_id, username)
  );
  -- Lời mời vào nhóm, hết hạn sau 3 ngày. status: pending | accepted | declined
  CREATE TABLE IF NOT EXISTS group_invites (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    group_id INTEGER NOT NULL,
    inviter TEXT NOT NULL,
    invitee TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending'
  );
  CREATE INDEX IF NOT EXISTS idx_messages_group ON messages(group_id);
  CREATE INDEX IF NOT EXISTS idx_invites_invitee ON group_invites(invitee);
`);

const q = {
  userByName: db.prepare("SELECT * FROM users WHERE username = ?"),
  insertUser: db.prepare(
    "INSERT INTO users (username, password_hash, salt, created_at) VALUES (?, ?, ?, ?)"
  ),
  allUsers: db.prepare("SELECT username, avatar_version FROM users ORDER BY id"),
  setAvatarVersion: db.prepare("UPDATE users SET avatar_version = ? WHERE username = ?"),
  insertSession: db.prepare("INSERT INTO sessions (token, username, created_at) VALUES (?, ?, ?)"),
  sessionByToken: db.prepare("SELECT username FROM sessions WHERE token = ?"),
  insertMessage: db.prepare(
    "INSERT INTO messages (room_type, sender, target, content, created_at, client_id, message_type, file_name) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
  ),
  messageByClientId: db.prepare("SELECT * FROM messages WHERE sender = ? AND client_id = ?"),
  missedMessages: db.prepare(`
    SELECT * FROM messages
    WHERE id > ? AND (
      room_type = 'public'
      OR (room_type = 'dm' AND (sender = ? OR target = ?))
      OR (room_type = 'group' AND group_id IN (SELECT group_id FROM group_members WHERE username = ?))
    )
    ORDER BY id LIMIT 5000`),
  insertGroupMessage: db.prepare(
    "INSERT INTO messages (room_type, sender, target, content, created_at, client_id, message_type, file_name, group_id) VALUES ('group', ?, '', ?, ?, ?, ?, ?, ?)"
  ),
  groupHistory: db.prepare("SELECT * FROM messages WHERE room_type = 'group' AND group_id = ? ORDER BY id"),
  groupFiles: db.prepare("SELECT file_name FROM messages WHERE room_type = 'group' AND group_id = ? AND message_type = 'image'"),
  deleteGroupMessages: db.prepare("DELETE FROM messages WHERE room_type = 'group' AND group_id = ?"),
  insertGroup: db.prepare("INSERT INTO chat_groups (name, owner, created_at) VALUES (?, ?, ?)"),
  groupById: db.prepare("SELECT * FROM chat_groups WHERE id = ?"),
  deleteGroup: db.prepare("DELETE FROM chat_groups WHERE id = ?"),
  groupsOf: db.prepare(`
    SELECT g.* FROM chat_groups g JOIN group_members m ON m.group_id = g.id
    WHERE m.username = ? ORDER BY g.id`),
  membersOf: db.prepare("SELECT username FROM group_members WHERE group_id = ? ORDER BY joined_at"),
  isMember: db.prepare("SELECT 1 FROM group_members WHERE group_id = ? AND username = ?"),
  addMember: db.prepare("INSERT OR IGNORE INTO group_members (group_id, username, joined_at) VALUES (?, ?, ?)"),
  removeMember: db.prepare("DELETE FROM group_members WHERE group_id = ? AND username = ?"),
  deleteMembers: db.prepare("DELETE FROM group_members WHERE group_id = ?"),
  insertInvite: db.prepare(
    "INSERT INTO group_invites (group_id, inviter, invitee, created_at, expires_at) VALUES (?, ?, ?, ?, ?)"
  ),
  inviteById: db.prepare("SELECT * FROM group_invites WHERE id = ?"),
  pendingInvite: db.prepare(
    "SELECT * FROM group_invites WHERE group_id = ? AND invitee = ? AND status = 'pending' AND expires_at > ?"
  ),
  pendingInvitesOf: db.prepare(`
    SELECT i.*, g.name AS group_name FROM group_invites i JOIN chat_groups g ON g.id = i.group_id
    WHERE i.invitee = ? AND i.status = 'pending' AND i.expires_at > ? ORDER BY i.id DESC`),
  setInviteStatus: db.prepare("UPDATE group_invites SET status = ? WHERE id = ?"),
  inviteesOfGroup: db.prepare("SELECT DISTINCT invitee FROM group_invites WHERE group_id = ? AND status = 'pending'"),
  deleteInvites: db.prepare("DELETE FROM group_invites WHERE group_id = ?"),
  friendshipsOf: db.prepare("SELECT * FROM friendships WHERE requester = ? OR addressee = ?"),
  getFriendship: db.prepare("SELECT * FROM friendships WHERE requester = ? AND addressee = ?"),
  upsertFriendship: db.prepare(`
    INSERT INTO friendships (requester, addressee, status, created_at) VALUES (?, ?, ?, ?)
    ON CONFLICT(requester, addressee) DO UPDATE SET status = excluded.status`),
  deleteFriendship: db.prepare(`
    DELETE FROM friendships
    WHERE (requester = ? AND addressee = ?) OR (requester = ? AND addressee = ?)`),
};

function hashPassword(password, salt) {
  return crypto.scryptSync(password, salt, 64).toString("hex");
}

function newSession(username) {
  const token = crypto.randomBytes(32).toString("hex");
  q.insertSession.run(token, username, Date.now());
  return token;
}

function toClientMessage(row) {
  return {
    id: row.id,
    roomType: row.room_type,
    senderName: row.sender,
    target: row.target,
    message: row.content,
    timestamp: row.created_at,
    clientId: row.client_id || "",
    messageType: row.message_type || "text",
    fileName: row.file_name || "",
    groupId: row.group_id || 0,
  };
}

// ================= HTTP: ĐĂNG KÝ / ĐĂNG NHẬP =================

function sendJson(res, status, body) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify(body));
}

function readJson(req) {
  return new Promise((resolve) => {
    let data = "";
    req.on("data", (chunk) => {
      data += chunk;
      if (data.length > 10000) req.destroy();
    });
    req.on("end", () => {
      try {
        resolve(JSON.parse(data || "{}"));
      } catch {
        resolve({});
      }
    });
  });
}

async function handleAuth(req, res, mode) {
  const body = await readJson(req);
  const username = String(body.username || "").trim();
  const password = String(body.password || "");

  if (!username || !password) {
    return sendJson(res, 400, { ok: false, error: "Vui lòng nhập đầy đủ thông tin" });
  }
  if (mode === "register" && username.startsWith("#")) {
    return sendJson(res, 400, { ok: false, error: "Tên đăng nhập không được bắt đầu bằng #" });
  }
  if (username.length > 30) {
    return sendJson(res, 400, { ok: false, error: "Tên đăng nhập tối đa 30 ký tự" });
  }

  const existing = q.userByName.get(username);

  if (mode === "register") {
    if (existing) return sendJson(res, 409, { ok: false, error: "Tên tài khoản đã tồn tại!" });
    const salt = crypto.randomBytes(16).toString("hex");
    q.insertUser.run(username, hashPassword(password, salt), salt, Date.now());
    console.log(`[đăng ký] ${username}`);
    pushUsersToAll();
    return sendJson(res, 200, { ok: true, username });
  }

  // Đăng nhập
  const valid =
    existing &&
    crypto.timingSafeEqual(
      Buffer.from(hashPassword(password, existing.salt), "hex"),
      Buffer.from(existing.password_hash, "hex")
    );
  if (!valid) return sendJson(res, 401, { ok: false, error: "Sai tên đăng nhập hoặc mật khẩu!" });

  console.log(`[đăng nhập] ${existing.username}`);
  return sendJson(res, 200, {
    ok: true,
    username: existing.username, // tên đúng như lúc đăng ký (không phân biệt hoa thường)
    token: newSession(existing.username),
  });
}

// ================= HTTP: ẢNH ĐẠI DIỆN =================

function userFromAuthHeader(req) {
  const m = /^Bearer (.+)$/.exec(req.headers["authorization"] || "");
  const session = m && q.sessionByToken.get(m[1]);
  return session ? q.userByName.get(session.username) : null;
}

function avatarFile(user) {
  return path.join(AVATAR_DIR, user.id + ".jpg");
}

// POST /api/avatar  (header Authorization: Bearer <token>, body: ảnh JPEG/PNG)
function handleAvatarUpload(req, res) {
  const user = userFromAuthHeader(req);
  if (!user) return sendJson(res, 401, { ok: false, error: "Vui lòng đăng nhập lại" });

  const chunks = [];
  let size = 0;
  req.on("data", (chunk) => {
    size += chunk.length;
    if (size > MAX_AVATAR_BYTES) {
      sendJson(res, 413, { ok: false, error: "Ảnh quá lớn (tối đa 2 MB)" });
      req.destroy();
    } else {
      chunks.push(chunk);
    }
  });
  req.on("end", () => {
    if (res.writableEnded) return;
    const data = Buffer.concat(chunks);
    const isJpeg = data[0] === 0xff && data[1] === 0xd8;
    const isPng = data.subarray(0, 4).toString("hex") === "89504e47";
    if (!isJpeg && !isPng) return sendJson(res, 400, { ok: false, error: "File không phải ảnh JPEG/PNG" });

    fs.writeFileSync(avatarFile(user), data);
    const version = Date.now();
    q.setAvatarVersion.run(version, user.username);
    console.log(`[ảnh đại diện] ${user.username} (${Math.round(data.length / 1024)} KB)`);
    sendJson(res, 200, { ok: true, avatarVersion: version });
    pushUsersToAll();
    pushMe(user.username);
  });
}

// Nhận diện loại ảnh theo vài byte đầu file
function imageExtension(data) {
  if (data[0] === 0xff && data[1] === 0xd8) return "jpg";
  if (data.subarray(0, 4).toString("hex") === "89504e47") return "png";
  if (data.subarray(0, 4).toString("ascii") === "GIF8") return "gif";
  if (data.subarray(0, 4).toString("ascii") === "RIFF" && data.subarray(8, 12).toString("ascii") === "WEBP") return "webp";
  return null;
}

// POST /api/upload  (header Authorization: Bearer <token>, body: ảnh JPEG/PNG/GIF/WebP)
function handleUpload(req, res) {
  const user = userFromAuthHeader(req);
  if (!user) return sendJson(res, 401, { ok: false, error: "Vui lòng đăng nhập lại" });

  const chunks = [];
  let size = 0;
  req.on("data", (chunk) => {
    size += chunk.length;
    if (size > MAX_UPLOAD_BYTES) {
      sendJson(res, 413, { ok: false, error: "Ảnh quá lớn (tối đa 10 MB)" });
      req.destroy();
    } else {
      chunks.push(chunk);
    }
  });
  req.on("end", () => {
    if (res.writableEnded) return;
    const data = Buffer.concat(chunks);
    const ext = imageExtension(data);
    if (!ext) return sendJson(res, 400, { ok: false, error: "Chỉ gửi được ảnh JPEG, PNG, GIF hoặc WebP" });
    const fileName = crypto.randomBytes(16).toString("hex") + "." + ext;
    fs.writeFileSync(path.join(UPLOAD_DIR, fileName), data);
    console.log(`[tải ảnh] ${user.username}: ${fileName} (${Math.round(data.length / 1024)} KB)`);
    sendJson(res, 200, { ok: true, fileName });
  });
}

const MIME = { jpg: "image/jpeg", png: "image/png", gif: "image/gif", webp: "image/webp" };

// GET /uploads/<file>
function handleUploadGet(req, res, name) {
  name = name.split("?")[0];
  const file = UPLOAD_NAME.test(name) && path.join(UPLOAD_DIR, name);
  if (!file || !fs.existsSync(file)) {
    res.writeHead(404);
    return res.end();
  }
  res.writeHead(200, {
    "Content-Type": MIME[name.split(".").pop()],
    "Cache-Control": "public, max-age=31536000, immutable",
  });
  fs.createReadStream(file).pipe(res);
}

// GET /avatars/<username>
function handleAvatarGet(req, res, encodedName) {
  let name;
  try {
    name = decodeURIComponent(encodedName.split("?")[0]);
  } catch {
    name = "";
  }
  const user = name && q.userByName.get(name);
  const file = user && avatarFile(user);
  if (!file || !fs.existsSync(file)) {
    res.writeHead(404);
    return res.end();
  }
  res.writeHead(200, { "Content-Type": "image/jpeg", "Cache-Control": "no-cache" });
  fs.createReadStream(file).pipe(res);
}

const httpServer = http.createServer((req, res) => {
  if (req.method === "POST" && req.url === "/api/register") return handleAuth(req, res, "register");
  if (req.method === "POST" && req.url === "/api/login") return handleAuth(req, res, "login");
  if (req.method === "POST" && req.url === "/api/avatar") return handleAvatarUpload(req, res);
  if (req.method === "POST" && req.url === "/api/upload") return handleUpload(req, res);
  if (req.method === "GET" && req.url.startsWith("/uploads/")) {
    return handleUploadGet(req, res, req.url.slice("/uploads/".length));
  }
  if (req.method === "GET" && req.url.startsWith("/avatars/")) {
    return handleAvatarGet(req, res, req.url.slice("/avatars/".length));
  }
  res.writeHead(200, { "Content-Type": "text/plain; charset=utf-8" });
  res.end("HelloHAU chat server đang chạy");
});

// ================= SOCKET.IO: TIN NHẮN, BẠN BÈ =================

const io = new Server(httpServer, { cors: { origin: "*" } });
const onlineCount = new Map();

function isOnline(name) {
  return (onlineCount.get(name) || 0) > 0;
}

/** Danh sách người dùng khác kèm trạng thái kết bạn, nhìn từ phía `me`. */
function usersFor(me) {
  const relation = new Map();
  for (const f of q.friendshipsOf.all(me, me)) {
    const other = f.requester === me ? f.addressee : f.requester;
    let status = "accepted";
    if (f.status === "pending") status = f.requester === me ? "sent_pending" : "received_pending";
    relation.set(other, status);
  }
  return q.allUsers
    .all()
    .filter((u) => u.username !== me)
    .map((u) => ({
      username: u.username,
      online: isOnline(u.username),
      friendship: relation.get(u.username) || "none",
      avatarVersion: u.avatar_version,
    }));
}

/** Thông tin của chính mình (vd. ảnh đại diện) cho mọi máy đang đăng nhập tài khoản này. */
function pushMe(username) {
  const u = q.userByName.get(username);
  if (u) io.to("user:" + username).emit("me", { username: u.username, avatarVersion: u.avatar_version });
}

function pushUsersTo(username) {
  io.to("user:" + username).emit("users", usersFor(username));
}

function pushUsersToAll() {
  const names = new Set();
  for (const s of io.sockets.sockets.values()) if (s.data.username) names.add(s.data.username);
  for (const name of names) pushUsersTo(name);
}

// ===== Gọi thoại / gọi video =====
// Server chỉ chuyển tín hiệu (offer/answer/ICE) giữa 2 máy; âm thanh và hình đi thẳng giữa 2 máy (WebRTC).
// Cuộc gọi đang đổ chuông được giữ lại tới khi người gọi tắt hoặc hết giờ, nên người nhận
// mở app lúc đó vẫn thấy màn hình cuộc gọi đến để bấm nghe.
const RING_TIMEOUT_MS = 45 * 1000;
const calls = new Map(); // callId -> { id, caller, target, video, state, callerSocket, calleeSocket, timer, answeredAt }

function userInCall(name) {
  for (const c of calls.values()) if (c.caller === name || c.target === name) return true;
  return false;
}

// Lưu một dòng ghi chú cuộc gọi vào cuộc trò chuyện riêng của 2 người (hiện như tin nhắn của người gọi)
function saveCallNote(call, text) {
  const now = Date.now();
  const info = q.insertMessage.run("dm", call.caller, call.target, text, now, null, "text", null);
  const msg = toClientMessage({
    id: Number(info.lastInsertRowid), room_type: "dm", sender: call.caller, target: call.target,
    content: text, created_at: now, client_id: null, message_type: "text", file_name: null,
  });
  io.to("user:" + call.target).to("user:" + call.caller).emit("receive_message", msg);
}

function formatDuration(ms) {
  const sec = Math.max(0, Math.round(ms / 1000));
  return Math.floor(sec / 60) + ":" + String(sec % 60).padStart(2, "0");
}

// reason: rejected | no_answer | cancelled | ended | disconnected
function endCall(call, reason) {
  if (!calls.has(call.id)) return;
  calls.delete(call.id);
  clearTimeout(call.timer);
  const payload = { callId: call.id, reason };
  io.to(call.callerSocket).emit("call_ended", payload);
  io.to("user:" + call.target).emit("call_ended", payload);

  const kind = call.video ? "Cuộc gọi video" : "Cuộc gọi thoại";
  if (call.state === "active") {
    saveCallNote(call, `📞 ${kind} · ${formatDuration(Date.now() - call.answeredAt)}`);
  } else if (reason === "rejected") {
    saveCallNote(call, `📞 ${kind} bị từ chối`);
  } else {
    saveCallNote(call, `📞 ${kind} nhỡ`);
  }
  console.log(`[gọi] ${call.caller} -> ${call.target}: kết thúc (${reason})`);
}

// ===== Nhóm chat =====
const INVITE_TTL_MS = 3 * 24 * 60 * 60 * 1000; // lời mời hết hạn sau 3 ngày
const MAX_GROUP_NAME = 50;

/** Danh sách nhóm mình đang ở, kèm thành viên. */
function groupsFor(username) {
  return q.groupsOf.all(username).map((g) => ({
    id: g.id,
    name: g.name,
    owner: g.owner,
    members: q.membersOf.all(g.id).map((m) => m.username),
  }));
}

/** Lời mời vào nhóm còn hạn của mình. */
function invitesFor(username) {
  return q.pendingInvitesOf.all(username, Date.now()).map((i) => ({
    id: i.id,
    groupId: i.group_id,
    groupName: i.group_name,
    from: i.inviter,
    createdAt: i.created_at,
    expiresAt: i.expires_at,
  }));
}

function pushGroupsTo(username) {
  io.to("user:" + username).emit("groups", groupsFor(username));
}

function pushInvitesTo(username) {
  io.to("user:" + username).emit("invites", invitesFor(username));
}

function pushGroupToMembers(groupId) {
  for (const m of q.membersOf.all(groupId)) pushGroupsTo(m.username);
}

/** Lưu và gửi một tin vào nhóm cho mọi thành viên. */
function sendGroupMessage(groupId, sender, content, { clientId = null, messageType = "text", fileName = null } = {}) {
  const now = Date.now();
  const info = q.insertGroupMessage.run(sender, content, now, clientId, messageType, fileName, groupId);
  const msg = toClientMessage({
    id: Number(info.lastInsertRowid), room_type: "group", sender, target: "", content,
    created_at: now, client_id: clientId, message_type: messageType, file_name: fileName, group_id: groupId,
  });
  for (const m of q.membersOf.all(groupId)) io.to("user:" + m.username).emit("receive_message", msg);
  return msg;
}

/** Tin nhắn riêng từ người mời tới người được mời, kèm nút Tham gia / Từ chối trong app. */
function sendInviteMessage(inviter, invitee, inviteId, groupName) {
  const now = Date.now();
  const info = q.insertMessage.run(
    "dm", inviter, invitee, `📨 Mời bạn tham gia nhóm "${groupName}"`, now, null, "group_invite", String(inviteId)
  );
  const msg = toClientMessage({
    id: Number(info.lastInsertRowid), room_type: "dm", sender: inviter, target: invitee,
    content: `📨 Mời bạn tham gia nhóm "${groupName}"`, created_at: now, client_id: null,
    message_type: "group_invite", file_name: String(inviteId),
  });
  io.to("user:" + invitee).to("user:" + inviter).emit("receive_message", msg);
}

/** Mời danh sách người vào nhóm; bỏ qua người đã ở trong nhóm hoặc đang có lời mời. */
function inviteToGroup(groupId, inviter, names) {
  const group = q.groupById.get(groupId);
  if (!group) return 0;
  let count = 0;
  const now = Date.now();
  for (const raw of new Set((names || []).map(String))) {
    const user = q.userByName.get(raw);
    if (!user || user.username === inviter) continue;
    const name = user.username;
    if (q.isMember.get(groupId, name) || q.pendingInvite.get(groupId, name, now)) continue;
    const info = q.insertInvite.run(groupId, inviter, name, now, now + INVITE_TTL_MS);
    sendInviteMessage(inviter, name, Number(info.lastInsertRowid), group.name);
    pushInvitesTo(name);
    count++;
  }
  if (count) console.log(`[nhóm] ${inviter} mời ${count} người vào "${group.name}"`);
  return count;
}

/** Nhóm không còn ai: xoá nhóm, tin nhắn, ảnh và lời mời. */
function deleteGroupIfEmpty(groupId) {
  if (q.membersOf.all(groupId).length > 0) return false;
  const group = q.groupById.get(groupId);
  const invitees = q.inviteesOfGroup.all(groupId).map((r) => r.invitee);
  for (const row of q.groupFiles.all(groupId)) {
    if (row.file_name && UPLOAD_NAME.test(row.file_name)) {
      fs.rm(path.join(UPLOAD_DIR, row.file_name), { force: true }, () => {});
    }
  }
  q.deleteGroupMessages.run(groupId);
  q.deleteInvites.run(groupId);
  q.deleteMembers.run(groupId);
  q.deleteGroup.run(groupId);
  for (const name of invitees) pushInvitesTo(name);
  console.log(`[nhóm] "${group ? group.name : groupId}" không còn ai, đã xoá nhóm và dữ liệu`);
  return true;
}

// Lời mời quá hạn tự biến mất khỏi danh sách (truy vấn đã lọc theo hạn);
// mỗi giờ báo lại cho người đang online để danh sách thông báo cập nhật
setInterval(() => {
  for (const s of io.sockets.sockets.values()) if (s.data.username) pushInvitesTo(s.data.username);
}, 60 * 60 * 1000).unref();

io.on("connection", (socket) => {
  // data: { token, lastId } — lastId là id tin nhắn lớn nhất máy khách đã có
  socket.on("hello", (data) => {
    const session = q.sessionByToken.get(String((data && data.token) || ""));
    if (!session) {
      socket.emit("auth_error", { error: "Phiên đăng nhập không hợp lệ, vui lòng đăng nhập lại" });
      return;
    }
    const username = session.username;
    if (!socket.data.username) {
      socket.data.username = username;
      socket.join("public");
      socket.join("user:" + username);
      onlineCount.set(username, (onlineCount.get(username) || 0) + 1);
      console.log(`[+] ${username} đã kết nối (${socket.handshake.address})`);
    }

    // Gửi bù các tin nhắn máy này chưa nhận được
    const lastId = Number((data && data.lastId) || 0);
    const missed = q.missedMessages.all(lastId, username, username, username).map(toClientMessage);
    socket.emit("sync_messages", missed);
    if (missed.length) console.log(`    gửi bù ${missed.length} tin cho ${username}`);

    pushMe(username);
    socket.emit("groups", groupsFor(username));
    socket.emit("invites", invitesFor(username));

    pushUsersToAll();

    // Có người đang gọi tới mà máy này vừa mở app: báo luôn để bấm nghe
    for (const c of calls.values()) {
      if (c.target === username && c.state === "ringing") {
        socket.emit("incoming_call", { callId: c.id, from: c.caller, video: c.video });
      }
    }
  });

  // data: { name, members: [username] }; ack({ ok, groupId, error })
  socket.on("group_create", (data, ack) => {
    const me = socket.data.username;
    const reply = typeof ack === "function" ? ack : () => {};
    if (!me) return reply({ ok: false, error: "Chưa đăng nhập" });
    const name = String((data && data.name) || "").trim().slice(0, MAX_GROUP_NAME);
    if (!name) return reply({ ok: false, error: "Vui lòng đặt tên nhóm" });
    const now = Date.now();
    const groupId = Number(q.insertGroup.run(name, me, now).lastInsertRowid);
    q.addMember.run(groupId, me, now);
    sendGroupMessage(groupId, me, `${me} đã tạo nhóm "${name}"`, { messageType: "system" });
    pushGroupsTo(me);
    const invited = inviteToGroup(groupId, me, data && data.members);
    console.log(`[nhóm] ${me} tạo nhóm "${name}"`);
    reply({ ok: true, groupId, invited });
  });

  // data: { groupId, members: [username] }; ack({ ok, invited })
  socket.on("group_invite", (data, ack) => {
    const me = socket.data.username;
    const reply = typeof ack === "function" ? ack : () => {};
    const groupId = Number(data && data.groupId);
    if (!me || !q.isMember.get(groupId, me)) return reply({ ok: false, error: "Bạn không ở trong nhóm này" });
    reply({ ok: true, invited: inviteToGroup(groupId, me, data.members) });
  });

  // data: { inviteId, accept }; ack({ ok, groupId, error })
  socket.on("group_invite_respond", (data, ack) => {
    const me = socket.data.username;
    const reply = typeof ack === "function" ? ack : () => {};
    const invite = q.inviteById.get(Number(data && data.inviteId));
    if (!me || !invite || invite.invitee !== me) return reply({ ok: false, error: "Không tìm thấy lời mời" });
    if (invite.status !== "pending" || invite.expires_at <= Date.now() || !q.groupById.get(invite.group_id)) {
      pushInvitesTo(me);
      return reply({ ok: false, error: "Lời mời đã hết hạn hoặc nhóm không còn" });
    }
    if (data.accept) {
      q.setInviteStatus.run("accepted", invite.id);
      q.addMember.run(invite.group_id, me, Date.now());
      // Gửi lịch sử nhóm cho thành viên mới
      socket.emit("sync_messages", q.groupHistory.all(invite.group_id).map(toClientMessage));
      sendGroupMessage(invite.group_id, me, `${me} đã tham gia nhóm`, { messageType: "system" });
      pushGroupToMembers(invite.group_id);
      console.log(`[nhóm] ${me} tham gia nhóm ${invite.group_id}`);
    } else {
      q.setInviteStatus.run("declined", invite.id);
    }
    pushInvitesTo(me);
    reply({ ok: true, groupId: invite.group_id });
  });

  // data: { groupId }
  socket.on("group_leave", (data, ack) => {
    const me = socket.data.username;
    const reply = typeof ack === "function" ? ack : () => {};
    const groupId = Number(data && data.groupId);
    if (!me || !q.isMember.get(groupId, me)) return reply({ ok: false });
    q.removeMember.run(groupId, me);
    pushGroupsTo(me);
    if (!deleteGroupIfEmpty(groupId)) {
      sendGroupMessage(groupId, me, `${me} đã rời nhóm`, { messageType: "system" });
      pushGroupToMembers(groupId);
    }
    console.log(`[nhóm] ${me} rời nhóm ${groupId}`);
    reply({ ok: true });
  });

  // data: { callId, target, video }
  socket.on("call_invite", (data) => {
    const caller = socket.data.username;
    if (!caller || !data || !data.callId) return;
    const callId = String(data.callId);
    const target = String(data.target || "");
    if (!q.userByName.get(target) || target === caller || calls.has(callId)) {
      return socket.emit("call_ended", { callId, reason: "invalid" });
    }
    if (userInCall(target) || userInCall(caller)) {
      return socket.emit("call_ended", { callId, reason: "busy" });
    }
    const call = {
      id: callId, caller, target, video: !!data.video, state: "ringing",
      callerSocket: socket.id, calleeSocket: null, answeredAt: 0,
    };
    call.timer = setTimeout(() => endCall(call, "no_answer"), RING_TIMEOUT_MS);
    calls.set(callId, call);
    io.to("user:" + target).emit("incoming_call", { callId, from: caller, video: call.video });
    socket.emit("call_ringing", { callId, online: isOnline(target) });
    console.log(`[gọi] ${caller} -> ${target} (${call.video ? "video" : "thoại"})`);
  });

  socket.on("call_accept", (data) => {
    const call = calls.get(String((data && data.callId) || ""));
    if (!call || call.state !== "ringing" || call.target !== socket.data.username) return;
    call.state = "active";
    call.calleeSocket = socket.id;
    call.answeredAt = Date.now();
    clearTimeout(call.timer);
    io.to(call.callerSocket).emit("call_accepted", { callId: call.id });
    // Các máy khác cùng tài khoản thôi đổ chuông
    socket.to("user:" + call.target).emit("call_taken", { callId: call.id });
    console.log(`[gọi] ${call.target} đã nghe máy`);
  });

  socket.on("call_reject", (data) => {
    const call = calls.get(String((data && data.callId) || ""));
    if (!call || call.state !== "ringing" || call.target !== socket.data.username) return;
    endCall(call, "rejected");
  });

  socket.on("call_end", (data) => {
    const call = calls.get(String((data && data.callId) || ""));
    if (!call) return;
    if (socket.id !== call.callerSocket && socket.id !== call.calleeSocket) return;
    endCall(call, call.state === "ringing" ? "cancelled" : "ended");
  });

  // data: { callId, data: { type: offer | answer | candidate, ... } } — chuyển nguyên cho máy bên kia
  socket.on("call_signal", (data) => {
    const call = calls.get(String((data && data.callId) || ""));
    if (!call || call.state !== "active") return;
    const to = socket.id === call.callerSocket ? call.calleeSocket
      : socket.id === call.calleeSocket ? call.callerSocket : null;
    if (to) io.to(to).emit("call_signal", { callId: call.id, data: data.data });
  });

  // data: { roomType: "public" | "dm", target, message, clientId, messageType, fileName }
  socket.on("send_message", (data) => {
    const sender = socket.data.username;
    if (!sender || !data || !data.message) return;
    const messageType = data.messageType === "image" ? "image" : "text";
    const fileName = messageType === "image" ? String(data.fileName || "") : null;
    // Tin ảnh phải trỏ tới file đã tải lên qua /api/upload
    if (messageType === "image" && (!UPLOAD_NAME.test(fileName) || !fs.existsSync(path.join(UPLOAD_DIR, fileName)))) {
      return;
    }
    const roomType = data.roomType === "dm" ? "dm" : data.roomType === "group" ? "group" : "public";
    const target = roomType === "dm" ? String(data.target || "") : "";
    if (roomType === "dm" && !q.userByName.get(target)) return;
    const groupId = roomType === "group" ? Number(data.groupId) : 0;
    const clientId = data.clientId ? String(data.clientId) : null;

    // Tin này đã lưu rồi (app gửi lại từ hàng chờ): chỉ báo lại cho người gửi
    if (clientId) {
      const existing = q.messageByClientId.get(sender, clientId);
      if (existing) {
        socket.emit("receive_message", toClientMessage(existing));
        return;
      }
    }

    if (roomType === "group") {
      // Không còn trong nhóm (đã rời, nhóm đã xoá): bỏ tin, máy gửi sẽ tự dọn
      if (!q.isMember.get(groupId, sender)) return;
      const msg = sendGroupMessage(groupId, sender, String(data.message), { clientId, messageType, fileName });
      console.log(`[nhóm ${groupId}] ${sender}: ${msg.message}`);
      return;
    }

    const now = Date.now();
    const info = q.insertMessage.run(
      roomType, sender, target, String(data.message), now, clientId, messageType, fileName
    );
    const msg = toClientMessage({
      id: Number(info.lastInsertRowid),
      room_type: roomType,
      sender,
      target,
      content: String(data.message),
      created_at: now,
      client_id: clientId,
      message_type: messageType,
      file_name: fileName,
    });

    // Gửi cho cả người gửi: máy gửi chỉ hiện tin khi server đã lưu xong
    if (roomType === "dm") {
      io.to("user:" + target).to("user:" + sender).emit("receive_message", msg);
      console.log(`[dm] ${sender} -> ${target}: ${msg.message}${fileName ? " " + fileName : ""}`);
    } else {
      io.to("public").emit("receive_message", msg);
      console.log(`[public] ${sender}: ${msg.message}${fileName ? " " + fileName : ""}`);
    }
  });

  // data: { target, action: "request" | "cancel" | "accept" }
  socket.on("friend_action", (data) => {
    const me = socket.data.username;
    const target = String((data && data.target) || "");
    if (!me || !target || target === me || !q.userByName.get(target)) return;
    const now = Date.now();

    switch (data.action) {
      case "request": {
        const reverse = q.getFriendship.get(target, me);
        if (reverse) q.upsertFriendship.run(target, me, "accepted", now);
        else q.upsertFriendship.run(me, target, "pending", now);
        break;
      }
      case "accept":
        if (q.getFriendship.get(target, me)) q.upsertFriendship.run(target, me, "accepted", now);
        break;
      case "cancel":
        q.deleteFriendship.run(me, target, target, me);
        break;
      default:
        return;
    }
    pushUsersTo(me);
    pushUsersTo(target);
  });

  socket.on("disconnect", () => {
    const username = socket.data.username;
    if (!username) return;
    for (const c of [...calls.values()]) {
      if (c.callerSocket === socket.id || c.calleeSocket === socket.id) endCall(c, "disconnected");
    }
    onlineCount.set(username, Math.max(0, (onlineCount.get(username) || 1) - 1));
    console.log(`[-] ${username} đã ngắt kết nối`);
    pushUsersToAll();
  });
});

// Trạm chuyển tiếp tiếng/hình cho cuộc gọi (xem turn.js). App dùng đúng tài khoản này.
const TURN_PORT = Number(process.env.TURN_PORT) || 3478;
require("./turn").startTurnServer({
  port: TURN_PORT,
  username: "hellohau",
  password: "hellohau-lan",
  log: (line) => console.log(line),
});

httpServer.listen(PORT, "0.0.0.0", () => {
  console.log(`Chat server đang chạy ở cổng ${PORT}, dữ liệu lưu tại ${DB_FILE}`);
  console.log("Địa chỉ cho app:");
  for (const list of Object.values(os.networkInterfaces())) {
    for (const ni of list || []) {
      if (ni.family === "IPv4" && !ni.internal) console.log(`  http://${ni.address}:${PORT}`);
    }
  }
});
