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
    private static final int DB_VERSION = 2;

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
                "FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE, " +
                "FOREIGN KEY (room_id) REFERENCES rooms (id) ON DELETE CASCADE)");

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
    }

    // ================= USERS =================

    /** Trả về id user mới, -1 nếu trùng username hoặc lỗi. */
    public long registerUser(String username, String passwordHash) {
        ContentValues v = new ContentValues();
        v.put("username", username);
        v.put("password", passwordHash);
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
    public long getOrCreatePrivateRoomId(long user1Id, long user2Id) {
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

    /** Lấy tin nhắn của 1 phòng kèm tên người gửi, cũ -> mới. */
    public List<String[]> getMessages(long roomId) {
        List<String[]> list = new ArrayList<>();
        String sql = "SELECT u.username, m.content, m.message_type, m.file_name, m.created_at " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? ORDER BY m.id ASC";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(roomId)})) {
            while (c.moveToNext()) {
                list.add(new String[]{
                        c.getString(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(4)});
            }
        }
        return list;
    }

    /** Lấy tin nhắn mới nhất trong 1 phòng chat. */
    public String[] getLastMessage(long roomId) {
        String sql = "SELECT u.username, m.content, m.created_at " +
                "FROM messages m JOIN users u ON u.id = m.user_id " +
                "WHERE m.room_id = ? ORDER BY m.id DESC LIMIT 1";
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(roomId)})) {
            if (c.moveToFirst()) {
                return new String[]{c.getString(0), c.getString(1), c.getString(2)};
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
