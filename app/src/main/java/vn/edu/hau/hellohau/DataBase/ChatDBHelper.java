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
    private static final int DB_VERSION = 4;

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
        String type = messageType == null || messageType.isEmpty() ? "text" : messageType;
        String file = fileName == null || fileName.isEmpty() ? null : fileName;
        // Tin của chính mình đang nằm trong hàng chờ: đánh dấu là đã gửi thay vì thêm dòng mới
        if (clientId != null && !clientId.isEmpty()) {
            ContentValues sent = new ContentValues();
            sent.put("server_id", serverId);
            sent.put("created_at", createdAt);
            sent.putNull("pending_target");
            sent.put("message_type", type);
            sent.put("file_name", file); // tên file trên server thay cho đường dẫn trên máy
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
        ContentValues v = new ContentValues();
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
                "WHERE user_id = ? AND server_id IS NULL AND client_id IS NOT NULL ORDER BY id ASC";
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

    /** Lấy tin nhắn của 1 phòng kèm tên người gửi, cũ -> mới. Cột 5 = "1" nếu tin còn chờ gửi. */
    public List<String[]> getMessages(long roomId) {
        List<String[]> list = new ArrayList<>();
        String sql = "SELECT u.username, m.content, m.message_type, m.file_name, datetime(m.created_at, 'localtime'), " +
                "(m.server_id IS NULL AND m.client_id IS NOT NULL) " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? ORDER BY m.id ASC";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(roomId)})) {
            while (c.moveToNext()) {
                list.add(new String[]{
                        c.getString(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(4), c.getInt(5) == 1 ? "1" : "0"});
            }
        }
        return list;
    }

    /** Lấy tin nhắn mới nhất trong 1 phòng chat. */
    public String[] getLastMessage(long roomId) {
        String sql = "SELECT u.username, m.content, datetime(m.created_at, 'localtime'), m.message_type " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? ORDER BY m.id DESC LIMIT 1";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(roomId)})) {
            if (c.moveToFirst()) {
                return new String[]{c.getString(0), c.getString(1), c.getString(2), c.getString(3)};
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
