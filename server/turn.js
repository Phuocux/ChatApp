// Máy chủ TURN/STUN tối giản (UDP) chạy chung với chat server.
//
// Vì sao cần: khi gọi điện, âm thanh/hình đi thẳng giữa 2 máy (WebRTC). Máy ảo Android nằm
// sau một lớp mạng riêng (10.0.2.x) nên điện thoại không kết nối thẳng tới nó được, và điện
// thoại phát hotspot cũng thường không báo địa chỉ hotspot của nó. Cả 2 máy đều tới được máy
// tính chạy server, nên server này làm trạm chuyển tiếp: mỗi máy gửi tiếng/hình lên máy tính,
// máy tính chuyển cho máy kia. Trong LAN độ trễ thêm vào rất nhỏ.
//
// Hỗ trợ phần TURN (RFC 5766) mà WebRTC dùng: Binding, Allocate, Refresh, CreatePermission,
// ChannelBind, Send/Data indication và ChannelData; xác thực long-term (RFC 5389).

const dgram = require("node:dgram");
const crypto = require("node:crypto");
const os = require("node:os");

const MAGIC = 0x2112a442;
const METHOD = { BINDING: 0x001, ALLOCATE: 0x003, REFRESH: 0x004, SEND: 0x006, DATA: 0x007, CREATE_PERMISSION: 0x008, CHANNEL_BIND: 0x009 };
const CLASS = { REQUEST: 0x000, INDICATION: 0x010, SUCCESS: 0x100, ERROR: 0x110 };
const ATTR = {
  USERNAME: 0x0006, MESSAGE_INTEGRITY: 0x0008, ERROR_CODE: 0x0009, CHANNEL_NUMBER: 0x000c,
  LIFETIME: 0x000d, XOR_PEER_ADDRESS: 0x0012, DATA: 0x0013, REALM: 0x0014, NONCE: 0x0015,
  XOR_RELAYED_ADDRESS: 0x0016, REQUESTED_TRANSPORT: 0x0019, XOR_MAPPED_ADDRESS: 0x0020, SOFTWARE: 0x8022,
};
const DEFAULT_LIFETIME = 600; // giây
const MAX_LIFETIME = 3600;

// ---------- Đọc / ghi gói STUN ----------

function parse(buf) {
  if (buf.length < 20 || (buf[0] & 0xc0) !== 0 || buf.readUInt32BE(4) !== MAGIC) return null;
  const type = buf.readUInt16BE(0);
  const length = buf.readUInt16BE(2);
  if (20 + length > buf.length) return null;
  const msg = {
    method: (type & 0x000f) | ((type & 0x00e0) >> 1) | ((type & 0x3e00) >> 2),
    cls: type & 0x0110,
    txid: buf.subarray(8, 20),
    attrs: new Map(),
    raw: buf.subarray(0, 20 + length),
    miOffset: -1,
  };
  let off = 20;
  while (off + 4 <= 20 + length) {
    const t = buf.readUInt16BE(off);
    const l = buf.readUInt16BE(off + 2);
    if (off + 4 + l > buf.length) return null;
    if (!msg.attrs.has(t)) msg.attrs.set(t, buf.subarray(off + 4, off + 4 + l));
    if (t === ATTR.MESSAGE_INTEGRITY) msg.miOffset = off;
    off += 4 + l + ((4 - (l % 4)) % 4);
  }
  return msg;
}

function encodeType(method, cls) {
  return (method & 0x000f) | ((method & 0x0070) << 1) | ((method & 0x0f80) << 2) | cls;
}

function xorAddress(addr, port, txid) {
  const b = Buffer.alloc(8);
  b[1] = 0x01; // IPv4
  b.writeUInt16BE(port ^ (MAGIC >>> 16), 2);
  const ip = addr.split(".").map(Number);
  const m = [0x21, 0x12, 0xa4, 0x42];
  for (let i = 0; i < 4; i++) b[4 + i] = ip[i] ^ m[i];
  return b;
}

function readXorAddress(v) {
  if (!v || v.length < 8 || v[1] !== 0x01) return null; // chỉ hỗ trợ IPv4
  const port = v.readUInt16BE(2) ^ (MAGIC >>> 16);
  const m = [0x21, 0x12, 0xa4, 0x42];
  const address = [0, 1, 2, 3].map((i) => v[4 + i] ^ m[i]).join(".");
  return { address, port };
}

/** attrs: [[type, Buffer]]; key: khoá HMAC để thêm MESSAGE-INTEGRITY (hoặc null). */
function build(method, cls, txid, attrs, key) {
  const parts = [];
  for (const [t, v] of attrs) {
    const h = Buffer.alloc(4);
    h.writeUInt16BE(t, 0);
    h.writeUInt16BE(v.length, 2);
    parts.push(h, v, Buffer.alloc((4 - (v.length % 4)) % 4));
  }
  let body = Buffer.concat(parts);
  const header = Buffer.alloc(20);
  header.writeUInt16BE(encodeType(method, cls), 0);
  header.writeUInt32BE(MAGIC, 4);
  txid.copy(header, 8);
  if (key) {
    header.writeUInt16BE(body.length + 24, 2);
    const hmac = crypto.createHmac("sha1", key).update(Buffer.concat([header, body])).digest();
    const h = Buffer.alloc(4);
    h.writeUInt16BE(ATTR.MESSAGE_INTEGRITY, 0);
    h.writeUInt16BE(20, 2);
    body = Buffer.concat([body, h, hmac]);
  }
  header.writeUInt16BE(body.length, 2);
  return Buffer.concat([header, body]);
}

function u32(n) {
  const b = Buffer.alloc(4);
  b.writeUInt32BE(n >>> 0, 0);
  return b;
}

function errorCode(code, reason) {
  const r = Buffer.from(reason, "utf8");
  const b = Buffer.alloc(4 + r.length);
  b[2] = Math.floor(code / 100);
  b[3] = code % 100;
  r.copy(b, 4);
  return b;
}

// ---------- Máy chủ ----------

function startTurnServer({ port = 3478, username, password, realm = "hellohau", log = () => {} }) {
  const key = crypto.createHash("md5").update(`${username}:${realm}:${password}`).digest();
  const socket = dgram.createSocket("udp4");
  const allocations = new Map(); // "ip:port" của máy khách -> allocation
  const nonces = new Map(); // nonce -> hạn dùng

  function newNonce() {
    const n = crypto.randomBytes(12).toString("hex");
    nonces.set(n, Date.now() + 3600 * 1000);
    return n;
  }

  // Địa chỉ trạm chuyển tiếp: IP của máy tính cùng dải mạng với máy khách
  function relayIpFor(clientIp) {
    const ips = [];
    for (const list of Object.values(os.networkInterfaces())) {
      for (const ni of list || []) if (ni.family === "IPv4" && !ni.internal) ips.push(ni);
    }
    const toInt = (ip) => ip.split(".").reduce((a, x) => (a << 8) + Number(x), 0) >>> 0;
    for (const ni of ips) {
      const mask = toInt(ni.netmask);
      if ((toInt(ni.address) & mask) === (toInt(clientIp) & mask)) return ni.address;
    }
    return ips.length ? ips[0].address : "127.0.0.1";
  }

  function checkAuth(msg, rinfo) {
    const unauthorized = () => {
      socket.send(build(msg.method, CLASS.ERROR, msg.txid, [
        [ATTR.ERROR_CODE, errorCode(401, "Unauthorized")],
        [ATTR.REALM, Buffer.from(realm)],
        [ATTR.NONCE, Buffer.from(newNonce())],
      ]), rinfo.port, rinfo.address);
      return false;
    };
    if (msg.miOffset < 0) return unauthorized();
    const user = msg.attrs.get(ATTR.USERNAME)?.toString();
    const nonce = msg.attrs.get(ATTR.NONCE)?.toString();
    if (user !== username || !nonce) return unauthorized();
    if (!nonces.has(nonce) || nonces.get(nonce) < Date.now()) {
      socket.send(build(msg.method, CLASS.ERROR, msg.txid, [
        [ATTR.ERROR_CODE, errorCode(438, "Stale Nonce")],
        [ATTR.REALM, Buffer.from(realm)],
        [ATTR.NONCE, Buffer.from(newNonce())],
      ]), rinfo.port, rinfo.address);
      return false;
    }
    // HMAC tính trên phần trước MESSAGE-INTEGRITY, với độ dài tính tới hết thuộc tính đó
    const copy = Buffer.from(msg.raw.subarray(0, msg.miOffset));
    copy.writeUInt16BE(msg.miOffset - 20 + 24, 2);
    const expected = crypto.createHmac("sha1", key).update(copy).digest();
    const given = msg.raw.subarray(msg.miOffset + 4, msg.miOffset + 24);
    if (given.length !== 20 || !crypto.timingSafeEqual(expected, given)) return unauthorized();
    return true;
  }

  function reply(msg, rinfo, attrs, cls = CLASS.SUCCESS) {
    socket.send(build(msg.method, cls, msg.txid, attrs, key), rinfo.port, rinfo.address);
  }

  function freeAllocation(id) {
    const a = allocations.get(id);
    if (!a) return;
    allocations.delete(id);
    clearTimeout(a.timer);
    try {
      a.relay.close();
    } catch (e) {}
    log(`[turn] giải phóng trạm chuyển tiếp của ${id}`);
  }

  function touch(a, lifetime) {
    clearTimeout(a.timer);
    a.timer = setTimeout(() => freeAllocation(a.id), lifetime * 1000);
  }

  function handleAllocate(msg, rinfo, id) {
    if (allocations.has(id)) {
      // Máy khách gửi lại Allocate (mất gói trả lời): trả lại kết quả cũ
      const a = allocations.get(id);
      return reply(msg, rinfo, [
        [ATTR.XOR_RELAYED_ADDRESS, xorAddress(a.relayIp, a.relayPort, msg.txid)],
        [ATTR.XOR_MAPPED_ADDRESS, xorAddress(rinfo.address, rinfo.port, msg.txid)],
        [ATTR.LIFETIME, u32(DEFAULT_LIFETIME)],
      ]);
    }
    const transport = msg.attrs.get(ATTR.REQUESTED_TRANSPORT);
    if (!transport || transport[0] !== 17) {
      return reply(msg, rinfo, [[ATTR.ERROR_CODE, errorCode(442, "Unsupported Transport Protocol")]], CLASS.ERROR);
    }
    const relay = dgram.createSocket("udp4");
    const a = { id, client: rinfo, relay, relayIp: relayIpFor(rinfo.address), relayPort: 0, channels: new Map(), peers: new Map() };
    relay.on("error", () => freeAllocation(id));
    // Dữ liệu từ máy bên kia gửi tới trạm: chuyển về cho máy khách
    relay.on("message", (data, peer) => {
      const peerKey = `${peer.address}:${peer.port}`;
      const channel = a.peers.get(peerKey);
      if (channel) {
        const h = Buffer.alloc(4);
        h.writeUInt16BE(channel, 0);
        h.writeUInt16BE(data.length, 2);
        socket.send(Buffer.concat([h, data]), a.client.port, a.client.address);
      } else {
        const txid = crypto.randomBytes(12);
        socket.send(build(METHOD.DATA, CLASS.INDICATION, txid, [
          [ATTR.XOR_PEER_ADDRESS, xorAddress(peer.address, peer.port, txid)],
          [ATTR.DATA, data],
        ]), a.client.port, a.client.address);
      }
    });
    relay.bind(0, () => {
      a.relayPort = relay.address().port;
      allocations.set(id, a);
      touch(a, DEFAULT_LIFETIME);
      log(`[turn] cấp trạm chuyển tiếp ${a.relayIp}:${a.relayPort} cho ${id}`);
      reply(msg, rinfo, [
        [ATTR.XOR_RELAYED_ADDRESS, xorAddress(a.relayIp, a.relayPort, msg.txid)],
        [ATTR.XOR_MAPPED_ADDRESS, xorAddress(rinfo.address, rinfo.port, msg.txid)],
        [ATTR.LIFETIME, u32(DEFAULT_LIFETIME)],
      ]);
    });
  }

  socket.on("message", (buf, rinfo) => {
    const id = `${rinfo.address}:${rinfo.port}`;

    // ChannelData: 2 byte số kênh (0x4000-0x7FFF), 2 byte độ dài, rồi dữ liệu
    if (buf.length >= 4 && buf[0] >= 0x40 && buf[0] <= 0x7f) {
      const a = allocations.get(id);
      if (!a) return;
      const peer = a.channels.get(buf.readUInt16BE(0));
      const len = buf.readUInt16BE(2);
      if (peer && 4 + len <= buf.length) a.relay.send(buf.subarray(4, 4 + len), peer.port, peer.address);
      return;
    }

    const msg = parse(buf);
    if (!msg) return;

    if (msg.cls === CLASS.INDICATION && msg.method === METHOD.SEND) {
      const a = allocations.get(id);
      const peer = readXorAddress(msg.attrs.get(ATTR.XOR_PEER_ADDRESS));
      const data = msg.attrs.get(ATTR.DATA);
      if (a && peer && data) a.relay.send(data, peer.port, peer.address);
      return;
    }
    if (msg.cls !== CLASS.REQUEST) return;

    // Binding (STUN thường): cho máy khách biết địa chỉ của nó, không cần xác thực
    if (msg.method === METHOD.BINDING) {
      socket.send(build(METHOD.BINDING, CLASS.SUCCESS, msg.txid, [
        [ATTR.XOR_MAPPED_ADDRESS, xorAddress(rinfo.address, rinfo.port, msg.txid)],
      ]), rinfo.port, rinfo.address);
      return;
    }

    if (!checkAuth(msg, rinfo)) return;

    switch (msg.method) {
      case METHOD.ALLOCATE:
        return handleAllocate(msg, rinfo, id);
      case METHOD.REFRESH: {
        const a = allocations.get(id);
        if (!a) return reply(msg, rinfo, [[ATTR.ERROR_CODE, errorCode(437, "Allocation Mismatch")]], CLASS.ERROR);
        const want = msg.attrs.get(ATTR.LIFETIME);
        const lifetime = want ? Math.min(want.readUInt32BE(0), MAX_LIFETIME) : DEFAULT_LIFETIME;
        if (lifetime === 0) freeAllocation(id);
        else touch(a, lifetime);
        return reply(msg, rinfo, [[ATTR.LIFETIME, u32(lifetime)]]);
      }
      case METHOD.CREATE_PERMISSION: {
        // Trong LAN cho phép mọi máy bên kia, chỉ cần trả lời thành công
        if (!allocations.has(id)) return reply(msg, rinfo, [[ATTR.ERROR_CODE, errorCode(437, "Allocation Mismatch")]], CLASS.ERROR);
        return reply(msg, rinfo, []);
      }
      case METHOD.CHANNEL_BIND: {
        const a = allocations.get(id);
        const ch = msg.attrs.get(ATTR.CHANNEL_NUMBER);
        const peer = readXorAddress(msg.attrs.get(ATTR.XOR_PEER_ADDRESS));
        if (!a) return reply(msg, rinfo, [[ATTR.ERROR_CODE, errorCode(437, "Allocation Mismatch")]], CLASS.ERROR);
        if (!ch || !peer) return reply(msg, rinfo, [[ATTR.ERROR_CODE, errorCode(400, "Bad Request")]], CLASS.ERROR);
        const number = ch.readUInt16BE(0);
        a.channels.set(number, peer);
        a.peers.set(`${peer.address}:${peer.port}`, number);
        return reply(msg, rinfo, []);
      }
      default:
        return reply(msg, rinfo, [[ATTR.ERROR_CODE, errorCode(400, "Bad Request")]], CLASS.ERROR);
    }
  });

  socket.on("error", (e) => log(`[turn] lỗi: ${e.message}`));
  socket.bind(port, "0.0.0.0", () => log(`Trạm chuyển tiếp cuộc gọi (TURN) chạy ở cổng UDP ${port}`));
  return socket;
}

module.exports = { startTurnServer };
