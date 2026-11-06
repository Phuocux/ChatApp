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
    // Version 1: users, rooms, messages(không có message_type/file_name)
    // Version 2: thêm message_type, file_name và bảng friendships
    private static final int DB_VERSION = 2;

    public ChatDBHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    // Tương đương PRAGMA foreign_keys = ON (phải bật ở đây, không bật trong onCreate)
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

    // Android tự gọi onUpgrade khi DB_VERSION tăng.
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
        // Các phiên bản sau: if (oldVersion < 3) { ... }
    }

    // ================= USERS =================

    /** Trả về id user mới, -1 nếu trùng username hoặc lỗi. */
    public long registerUser(String username, String passwordHash) {
        ContentValues v = new ContentValues();
        v.put("username", username);
        v.put("password", passwordHash); // nên băm (SHA-256/bcrypt), đừng lưu mật khẩu thô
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

    // ================= FRIENDSHIPS =================

    public long sendFriendRequest(long userId, long friendId) {
        ContentValues v = new ContentValues();
        v.put("user_id", userId);
        v.put("friend_id", friendId);
        return getWritableDatabase().insertWithOnConflict(
                "friendships", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    public int acceptFriend(long userId, long friendId) {
        ContentValues v = new ContentValues();
        v.put("status", "accepted");
        return getWritableDatabase().update("friendships", v,
                "user_id=? AND friend_id=?",
                new String[]{String.valueOf(userId), String.valueOf(friendId)});
    }
}

