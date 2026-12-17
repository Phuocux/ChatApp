package vn.edu.hau.hellohau.DataBase;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public class ChatDBHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "chat.db";
    private static final int DB_VERSION = 5;

    public ChatDBHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE users (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "username TEXT UNIQUE NOT NULL, " +
                "password TEXT NOT NULL, " +
                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");

        db.execSQL("CREATE TABLE rooms (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "name TEXT UNIQUE NOT NULL, " +
                "description TEXT)");

        db.execSQL("CREATE TABLE messages (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "user_id INTEGER NOT NULL, " +
                "room_id INTEGER NOT NULL, " +
                "content TEXT NOT NULL, " +
                "message_type TEXT DEFAULT 'text', " +
                "file_name TEXT, " +
                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "server_id INTEGER, " +
                "client_id TEXT, " +
                "pending_target TEXT, " +
                "FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE, " +
                "FOREIGN KEY (room_id) REFERENCES rooms (id) ON DELETE CASCADE)");
        createServerIdIndex(db);
        createClientIdIndex(db);
        addV5Columns(db);

        db.execSQL("CREATE TABLE friendships (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "user_id INTEGER NOT NULL, " +
                "friend_id INTEGER NOT NULL, " +
                "status TEXT DEFAULT 'pending', " +
                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE, " +
                "FOREIGN KEY (friend_id) REFERENCES users (id) ON DELETE CASCADE, " +
                "UNIQUE(user_id, friend_id))");

        // Phòng chat mặc định (INSERT OR IGNORE)
        db.execSQL("INSERT OR IGNORE INTO rooms (id, name, description) VALUES " +
                "(1, 'Phòng chung', 'Kênh trao đổi tự do cho tất cả thành viên')");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE messages ADD COLUMN message_type TEXT DEFAULT 'text'");
            db.execSQL("ALTER TABLE messages ADD COLUMN file_name TEXT");
            db.execSQL("CREATE TABLE IF NOT EXISTS friendships (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "user_id INTEGER NOT NULL, " +
                    "friend_id INTEGER NOT NULL, " +
                    "status TEXT DEFAULT 'pending', " +
                    "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                    "FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE, " +
                    "FOREIGN KEY (friend_id) REFERENCES users (id) ON DELETE CASCADE, " +
                    "UNIQUE(user_id, friend_id))");
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE messages ADD COLUMN server_id INTEGER");
            createServerIdIndex(db);
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE messages ADD COLUMN client_id TEXT");
            db.execSQL("ALTER TABLE messages ADD COLUMN pending_target TEXT");
            createClientIdIndex(db);
        }
        if (oldVersion < 5) {
            addV5Columns(db);
        }
    }

    // Bản 5: sửa / thu hồi tin, dung lượng tệp, tin gửi lỗi, đã xem tới đâu (để đếm tin chưa đọc)
    private static void addV5Columns(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE messages ADD COLUMN edited INTEGER DEFAULT 0");
        db.execSQL("ALTER TABLE messages ADD COLUMN recalled INTEGER DEFAULT 0");
        db.execSQL("ALTER TABLE messages ADD COLUMN file_size INTEGER DEFAULT 0");
        db.execSQL("ALTER TABLE messages ADD COLUMN send_failed INTEGER DEFAULT 0");
        db.execSQL("ALTER TABLE rooms ADD COLUMN last_read_id INTEGER DEFAULT 0");
    }

    // client_id: mã app tạo cho tin gửi đi, dùng cho hàng chờ gửi (outbox)
    private static void createClientIdIndex(SQLiteDatabase db) {
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_client_id ON messages (client_id)");
    }

    // Mỗi tin từ server chỉ lưu 1 lần, dù nhận lại khi gửi bù
    private static void createServerIdIndex(SQLiteDatabase db) {
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_server_id ON messages (server_id)");
    }

    // ================= USERS =================

    /** Trả về id user mới, -1 nếu trùng username hoặc lỗi. */
    public long registerUser(String username, String passwordHash) {
        ContentValues v = new ContentValues();
        v.put("username", username);
        v.put("password", passwordHash);
        return getWritableDatabase().insert("users", null, v);
    }

    /**
     * Lấy id của username trong SQLite trên máy, tạo mới nếu chưa có.
     * Tài khoản thật nằm trên server, bảng users ở đây chỉ để gắn tin nhắn với người gửi.
     */
    public synchronized long getOrCreateUserId(String username) {
        try (Cursor c = getReadableDatabase().query("users", new String[]{"id"},
                "username=?", new String[]{username}, null, null, null)) {
            if (c.moveToFirst()) return c.getLong(0);
        }
        ContentValues v = new ContentValues();
        v.put("username", username);
        v.put("password", "");
        return getWritableDatabase().insert("users", null, v);
    }

    /** Trả về id user nếu đăng nhập đúng, -1 nếu sai. */
    public long login(String username, String passwordHash) {
        try (Cursor c = getReadableDatabase().query("users", new String[]{"id"},
                "username=? AND password=?", new String[]{username, passwordHash},
                null, null, null)) {
            return c.moveToFirst() ? c.getLong(0) : -1;
        }
    }

    /** Lấy danh sách tất cả người dùng trong hệ thống trừ user hiện tại. */
    public List<String[]> getAllUsersExcept(long currentUserId) {
        List<String[]> list = new ArrayList<>();
        String sql = "SELECT id, username FROM users WHERE id != ? ORDER BY id DESC";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(currentUserId)})) {
            while (c.moveToNext()) {
                list.add(new String[]{String.valueOf(c.getLong(0)), c.getString(1)});
            }
        }
        return list;
    }

    // ================= ROOMS =================

    /** Lấy hoặc tạo phòng chat riêng 1-1 giữa 2 người dùng. */
    public synchronized long getOrCreatePrivateRoomId(long user1Id, long user2Id) {
        long minId = Math.min(user1Id, user2Id);
        long maxId = Math.max(user1Id, user2Id);
        String roomName = "private_" + minId + "_" + maxId;

        String querySql = "SELECT id FROM rooms WHERE name = ?";
        try (Cursor c = getReadableDatabase().rawQuery(querySql, new String[]{roomName})) {
            if (c.moveToFirst()) {
                return c.getLong(0);
            }
        }

        ContentValues v = new ContentValues();
        v.put("name", roomName);
        v.put("description", "Trò chuyện riêng 1-1");
        return getWritableDatabase().insert("rooms", null, v);
    }

    /** Phòng của một nhóm chat (id nhóm trên server), tạo nếu chưa có. */
    public synchronized long getOrCreateGroupRoomId(long groupId) {
        String roomName = "group_" + groupId;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id FROM rooms WHERE name = ?", new String[]{roomName})) {
            if (c.moveToFirst()) return c.getLong(0);
        }
        ContentValues v = new ContentValues();
        v.put("name", roomName);
        v.put("description", "Nhóm chat");
        return getWritableDatabase().insert("rooms", null, v);
    }

    /** Phòng của nhóm nếu đã có, -1 nếu chưa có. */
    public long findGroupRoomId(long groupId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM rooms WHERE name = ?", new String[]{"group_" + groupId})) {
            return c.moveToFirst() ? c.getLong(0) : -1;
        }
    }

    /** Xoá tin nhắn và phòng của các nhóm không còn trong danh sách (đã rời hoặc nhóm đã bị xoá). */
    public synchronized void deleteGroupRoomsExcept(java.util.Set<Long> keepGroupIds) {
        SQLiteDatabase db = getWritableDatabase();
        List<Long> toDelete = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT id, name FROM rooms WHERE name LIKE 'group\\_%' ESCAPE '\\'", null)) {
            while (c.moveToNext()) {
                try {
                    long groupId = Long.parseLong(c.getString(1).substring(6));
                    if (!keepGroupIds.contains(groupId)) toDelete.add(c.getLong(0));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        for (long roomId : toDelete) {
            db.delete("messages", "room_id = ?", new String[]{String.valueOf(roomId)});
            db.delete("rooms", "id = ?", new String[]{String.valueOf(roomId)});
        }
    }

    /** Id phòng chat riêng giữa 2 người nếu đã có, -1 nếu chưa có. */
    public long findPrivateRoomId(long user1Id, long user2Id) {
        String roomName = "private_" + Math.min(user1Id, user2Id) + "_" + Math.max(user1Id, user2Id);
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM rooms WHERE name = ?", new String[]{roomName})) {
            return c.moveToFirst() ? c.getLong(0) : -1;
        }
    }

    // ================= MESSAGES =================

    public long insertMessage(long userId, long roomId, String content,
                              String messageType, String fileName) {
        ContentValues v = new ContentValues();
        v.put("user_id", userId);
        v.put("room_id", roomId);
        v.put("content", content);
        v.put("message_type", messageType == null ? "text" : messageType);
        v.put("file_name", fileName);
        return getWritableDatabase().insert("messages", null, v);
    }

    /**
     * Lưu tin nhận từ server. createdAt theo giờ UTC dạng "yyyy-MM-dd HH:mm:ss".
     * Trả về -1 nếu tin này đã có (trùng server_id).
     */
    public synchronized long insertServerMessage(long userId, long roomId, String content,
                                                 long serverId, String createdAt, String clientId,
                                                 String messageType, String fileName) {
        return insertServerMessage(userId, roomId, content, serverId, createdAt, clientId,
                messageType, fileName, 0, false, false);
    }

    /**
     * Như trên, kèm dung lượng tệp và trạng thái sửa / thu hồi.
     * Tin đã có (trùng server_id) thì cập nhật nội dung: dùng khi tin bị sửa hoặc thu hồi.
     */
    public synchronized long insertServerMessage(long userId, long roomId, String content,
                                                 long serverId, String createdAt, String clientId,
                                                 String messageType, String fileName, long fileSize,
                                                 boolean edited, boolean recalled) {
        String type = messageType == null || messageType.isEmpty() ? "text" : messageType;
        String file = fileName == null || fileName.isEmpty() ? null : fileName;
        ContentValues change = new ContentValues();
        change.put("content", content);
        change.put("edited", edited ? 1 : 0);
        change.put("recalled", recalled ? 1 : 0);
        change.put("file_name", file);
        change.put("file_size", fileSize);
        if (getWritableDatabase().update("messages", change, "server_id = ?",
                new String[]{String.valueOf(serverId)}) > 0) {
            return -1;
        }
        // Tin của chính mình đang nằm trong hàng chờ: đánh dấu là đã gửi thay vì thêm dòng mới
        if (clientId != null && !clientId.isEmpty()) {
            ContentValues sent = new ContentValues();
            sent.put("server_id", serverId);
            sent.put("created_at", createdAt);
            sent.putNull("pending_target");
            sent.put("message_type", type);
            sent.put("file_name", file); // tên file trên server thay cho đường dẫn trên máy
            sent.put("file_size", fileSize);
            sent.put("send_failed", 0);
            int updated = getWritableDatabase().updateWithOnConflict("messages", sent,
                    "client_id = ?", new String[]{clientId}, SQLiteDatabase.CONFLICT_IGNORE);
            if (updated > 0) return -1;
        }
        ContentValues v = new ContentValues();
        if (clientId != null && !clientId.isEmpty()) v.put("client_id", clientId);
        v.put("user_id", userId);
        v.put("room_id", roomId);
        v.put("content", content);
        v.put("message_type", type);
        v.put("file_name", file);
        v.put("server_id", serverId);
        v.put("created_at", createdAt);
        v.put("file_size", fileSize);
        v.put("edited", edited ? 1 : 0);
        v.put("recalled", recalled ? 1 : 0);
        return getWritableDatabase().insertWithOnConflict(
                "messages", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /**
     * Cho tin vào hàng chờ gửi. pendingTarget = "" với phòng chung, = tên người nhận với tin riêng.
     */
    public synchronized long insertPendingMessage(long userId, long roomId, String content,
                                                  String clientId, String pendingTarget) {
        return insertPendingMessage(userId, roomId, content, clientId, pendingTarget, "text", null);
    }

    /** Tin ảnh trong hàng chờ: localFile là đường dẫn ảnh đã chép vào bộ nhớ của app. */
    public synchronized long insertPendingMessage(long userId, long roomId, String content,
                                                  String clientId, String pendingTarget,
                                                  String messageType, String localFile) {
        return insertPendingMessage(userId, roomId, content, clientId, pendingTarget, messageType, localFile, 0);
    }

    /** Tin ảnh / video / tệp trong hàng chờ, kèm dung lượng file. */
    public synchronized long insertPendingMessage(long userId, long roomId, String content,
                                                  String clientId, String pendingTarget,
                                                  String messageType, String localFile, long fileSize) {
        ContentValues v = new ContentValues();
        v.put("file_size", fileSize);
        v.put("user_id", userId);
        v.put("room_id", roomId);
        v.put("content", content);
        v.put("message_type", messageType);
        v.put("file_name", localFile);
        v.put("client_id", clientId);
        v.put("pending_target", pendingTarget);
        return getWritableDatabase().insert("messages", null, v);
    }

    /** Các tin trong hàng chờ, cũ -> mới: {client_id, pending_target, content, message_type, file_name}. */
    public synchronized List<String[]> getPendingMessages(long userId) {
        List<String[]> list = new ArrayList<>();
        String sql = "SELECT client_id, pending_target, content, message_type, file_name FROM messages " +
                "WHERE user_id = ? AND server_id IS NULL AND client_id IS NOT NULL AND send_failed = 0 ORDER BY id ASC";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(userId)})) {
            while (c.moveToNext()) {
                list.add(new String[]{c.getString(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(4)});
            }
        }
        return list;
    }

    /** Đường dẫn ảnh trên máy của một tin đang chờ gửi (null nếu không có). */
    public synchronized String getPendingFile(String clientId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT file_name FROM messages WHERE client_id = ? AND server_id IS NULL",
                new String[]{clientId})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    // Thứ tự tin trong phòng, mới -> cũ: tin chờ gửi trước, rồi theo id trên server
    // (tin cũ tải về sau vẫn đứng đúng chỗ)
    private static final String NEWEST_FIRST = "(m.server_id IS NOT NULL), m.server_id DESC, m.id DESC";

    /**
     * Lấy `limit` tin mới nhất của 1 phòng kèm tên người gửi, xếp cũ -> mới. Mỗi dòng:
     * 0 username, 1 content, 2 message_type, 3 file_name, 4 created_at (giờ máy),
     * 5 "1" nếu còn chờ gửi, 6 server_id ("" nếu chưa có), 7 edited, 8 recalled,
     * 9 file_size, 10 send_failed, 11 client_id
     */
    public List<String[]> getMessages(long roomId, int limit) {
        List<String[]> list = new ArrayList<>();
        String sql = "SELECT u.username, m.content, m.message_type, m.file_name, datetime(m.created_at, 'localtime'), " +
                "(m.server_id IS NULL AND m.client_id IS NOT NULL), m.server_id, m.edited, m.recalled, " +
                "m.file_size, m.send_failed, m.client_id " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? ORDER BY " + NEWEST_FIRST + " LIMIT ?";
        try (Cursor c = getReadableDatabase().rawQuery(sql,
                new String[]{String.valueOf(roomId), String.valueOf(limit)})) {
            while (c.moveToNext()) {
                list.add(new String[]{
                        c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                        c.getInt(5) == 1 ? "1" : "0",
                        c.isNull(6) ? "" : String.valueOf(c.getLong(6)),
                        String.valueOf(c.getInt(7)), String.valueOf(c.getInt(8)),
                        String.valueOf(c.getLong(9)), String.valueOf(c.getInt(10)), c.getString(11)});
            }
        }
        java.util.Collections.reverse(list);
        return list;
    }

    /** Toàn bộ tin của phòng (dùng cho chỗ cũ chưa phân trang). */
    public List<String[]> getMessages(long roomId) {
        return getMessages(roomId, Integer.MAX_VALUE);
    }

    /**
     * Ảnh / video / tệp đã lên server của phòng có trên máy (dùng khi mất kết nối), mới nhất trước.
     * Mỗi dòng: 0 server_id, 1 username, 2 content, 3 file_name, 4 file_size, 5 created_at (mili giây), 6 message_type
     */
    public List<String[]> getMediaMessages(long roomId, String[] types, long beforeServerId, int limit) {
        List<String[]> list = new ArrayList<>();
        StringBuilder in = new StringBuilder();
        List<String> args = new ArrayList<>();
        args.add(String.valueOf(roomId));
        for (int i = 0; i < types.length; i++) {
            in.append(i == 0 ? "?" : ", ?");
            args.add(types[i]);
        }
        args.add(String.valueOf(beforeServerId));
        args.add(String.valueOf(limit));
        String sql = "SELECT m.server_id, u.username, m.content, m.file_name, m.file_size, " +
                "CAST(strftime('%s', m.created_at) AS INTEGER) * 1000, m.message_type " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? AND m.recalled = 0 AND m.server_id IS NOT NULL " +
                "AND m.file_name IS NOT NULL AND m.file_name != '' AND m.message_type IN (" + in + ") " +
                "AND m.server_id < ? ORDER BY m.server_id DESC LIMIT ?";
        try (Cursor c = getReadableDatabase().rawQuery(sql, args.toArray(new String[0]))) {
            while (c.moveToNext()) {
                list.add(new String[]{
                        String.valueOf(c.getLong(0)), c.getString(1), c.getString(2), c.getString(3),
                        String.valueOf(c.getLong(4)), String.valueOf(c.getLong(5)), c.getString(6)});
            }
        }
        return list;
    }

    /** Số tin của phòng đang có trên máy. */
    public int countMessages(long roomId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM messages WHERE room_id = ?", new String[]{String.valueOf(roomId)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Id trên server của tin cũ nhất trong phòng (0 nếu chưa có). */
    public long oldestServerId(long roomId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT MIN(server_id) FROM messages WHERE room_id = ? AND server_id IS NOT NULL",
                new String[]{String.valueOf(roomId)})) {
            return c.moveToFirst() && !c.isNull(0) ? c.getLong(0) : 0;
        }
    }

    /** Id trên server của tin mới nhất trong phòng (0 nếu chưa có). */
    public long newestServerId(long roomId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT MAX(server_id) FROM messages WHERE room_id = ?", new String[]{String.valueOf(roomId)})) {
            return c.moveToFirst() && !c.isNull(0) ? c.getLong(0) : 0;
        }
    }

    /** Số tin tính từ tin có server_id này tới tin mới nhất (để cuộn tới kết quả tìm kiếm). */
    public int countMessagesFrom(long roomId, long serverId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM messages WHERE room_id = ? AND (server_id IS NULL OR server_id >= ?)",
                new String[]{String.valueOf(roomId), String.valueOf(serverId)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Có tin với server_id này trên máy chưa. */
    public boolean hasServerMessage(long serverId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM messages WHERE server_id = ?", new String[]{String.valueOf(serverId)})) {
            return c.moveToFirst();
        }
    }

    /** Tin gửi lỗi (vd. server không nhận file): không tự gửi lại nữa, chờ người dùng bấm gửi lại. */
    public synchronized void setSendFailed(String clientId, boolean failed) {
        ContentValues v = new ContentValues();
        v.put("send_failed", failed ? 1 : 0);
        getWritableDatabase().update("messages", v, "client_id = ? AND server_id IS NULL", new String[]{clientId});
    }

    /** Xoá tin chưa gửi được khỏi hàng chờ. */
    public synchronized void deletePendingMessage(String clientId) {
        getWritableDatabase().delete("messages", "client_id = ? AND server_id IS NULL", new String[]{clientId});
    }

    /** Đã xem tới tin server_id này trong phòng (để đếm tin chưa đọc). */
    public synchronized void setLastRead(long roomId, long serverId) {
        getWritableDatabase().execSQL("UPDATE rooms SET last_read_id = MAX(IFNULL(last_read_id, 0), ?) WHERE id = ?",
                new Object[]{serverId, roomId});
    }

    /** Số tin người khác gửi mà mình chưa xem trong phòng. */
    public int countUnread(long roomId, long myUserId) {
        String sql = "SELECT COUNT(*) FROM messages m JOIN rooms r ON r.id = m.room_id " +
                "WHERE m.room_id = ? AND m.user_id != ? AND m.server_id > IFNULL(r.last_read_id, 0) " +
                "AND IFNULL(m.message_type, 'text') != 'system'";
        try (Cursor c = getReadableDatabase().rawQuery(sql,
                new String[]{String.valueOf(roomId), String.valueOf(myUserId)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /**
     * Lấy tin nhắn mới nhất trong 1 phòng chat:
     * 0 username, 1 content, 2 created_at (giờ máy), 3 message_type, 4 recalled, 5 created_at gốc (UTC)
     */
    public String[] getLastMessage(long roomId) {
        String sql = "SELECT u.username, m.content, datetime(m.created_at, 'localtime'), m.message_type, " +
                "m.recalled, m.created_at " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? ORDER BY " + NEWEST_FIRST + " LIMIT 1";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(roomId)})) {
            if (c.moveToFirst()) {
                return new String[]{c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                        String.valueOf(c.getInt(4)), c.getString(5)};
            }
        }
        return null;
    }

    // ================= FRIENDSHIPS =================

    public long sendFriendRequest(long userId, long friendId) {
        ContentValues v = new ContentValues();
        v.put("user_id", userId);
        v.put("friend_id", friendId);
        v.put("status", "pending");
        return getWritableDatabase().insertWithOnConflict(
                "friendships", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public int cancelFriendRequest(long userId, long friendId) {
        return getWritableDatabase().delete("friendships",
                "(user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)",
                new String[]{String.valueOf(userId), String.valueOf(friendId),
                        String.valueOf(friendId), String.valueOf(userId)});
    }

    public int acceptFriend(long userId, long friendId) {
        ContentValues v = new ContentValues();
        v.put("status", "accepted");
        return getWritableDatabase().update("friendships", v,
                "(user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)",
                new String[]{String.valueOf(friendId), String.valueOf(userId),
                        String.valueOf(userId), String.valueOf(friendId)});
    }

    /**
     * Trả về trạng thái kết bạn:
     * - "none": Chưa có yêu cầu -> Nút "Kết bạn"
     * - "sent_pending": Đã gửi yêu cầu kết bạn -> Nút "Hủy kết bạn"
     * - "received_pending": Nhận được lời mời kết bạn -> Nút "Chấp nhận"
     * - "accepted": Đã là bạn bè -> Nút "Bạn bè"
     */
    public String getFriendshipStatus(long currentUserId, long targetUserId) {
        String sql = "SELECT user_id, friend_id, status FROM friendships " +
                "WHERE (user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{
                String.valueOf(currentUserId), String.valueOf(targetUserId),
                String.valueOf(targetUserId), String.valueOf(currentUserId)})) {
            if (c.moveToFirst()) {
                long senderId = c.getLong(0);
                String status = c.getString(2);
                if ("accepted".equalsIgnoreCase(status)) {
                    return "accepted";
                } else if (senderId == currentUserId) {
                    return "sent_pending";
                } else {
                    return "received_pending";
                }
            }
        }
        return "none";
    }
}
