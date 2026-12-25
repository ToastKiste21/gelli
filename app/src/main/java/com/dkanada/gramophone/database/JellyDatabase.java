package com.dkanada.gramophone.database;

import androidx.annotation.NonNull;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.dkanada.gramophone.model.Song;
import com.dkanada.gramophone.model.User;

@androidx.room.Database(
        entities = {
                Cache.class,
                Song.class,
                QueueSong.class,
                User.class,
                SongGain.class
        },
        version = 11,
        exportSchema = false
)
public abstract class JellyDatabase extends RoomDatabase {
    public abstract CacheDao cacheDao();
    public abstract SongDao songDao();
    public abstract QueueSongDao queueSongDao();
    public abstract UserDao userDao();
    public abstract GainDao gainDao();

    /**
     * When the server was last asked about a track. An answer of "no figure" is the normal
     * reply from a server whose loudness scan has not run yet, and without a time on it that
     * answer would stand for ever and the feature would be permanently dead for that library.
     */
    public static final Migration Migration11 = new Migration(10, 11) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE gains ADD COLUMN asked INTEGER NOT NULL DEFAULT 0");
        }
    };

    /**
     * A table of its own for the loudness the server measured, rather than columns on the song.
     * A song row is rewritten whole every time the queue is saved, from objects built out of
     * server responses, and those carry no loudness because the api client drops the field, so
     * a column there would be wiped on every save.
     */
    public static final Migration Migration10 = new Migration(8, 10) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS gains (id TEXT NOT NULL, track REAL, album REAL, PRIMARY KEY(id))");
        }
    };

    /**
     * Only ever reached from a build that was never released, which put the loudness on the
     * song table before that turned out to be the wrong place. It leaves the song table as
     * every other path leaves it, so both arrive at the same schema.
     */
    public static final Migration Migration10FromDraft = new Migration(9, 10) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS gains (id TEXT NOT NULL, track REAL, album REAL, PRIMARY KEY(id))");

            database.execSQL("ALTER TABLE songs RENAME TO songsOld");
            database.execSQL("CREATE TABLE IF NOT EXISTS songs (id TEXT NOT NULL, title TEXT, trackNumber INTEGER NOT NULL, discNumber INTEGER NOT NULL, year INTEGER NOT NULL, duration INTEGER NOT NULL, albumId TEXT, albumName TEXT, artistId TEXT, artistName TEXT, albumArtistId TEXT, albumArtistName TEXT, `primary` TEXT, blurHash TEXT, favorite INTEGER NOT NULL, path TEXT, size INTEGER NOT NULL, container TEXT, codec TEXT, supportsTranscoding INTEGER NOT NULL, sampleRate INTEGER NOT NULL, bitRate INTEGER NOT NULL, bitDepth INTEGER NOT NULL, channels INTEGER NOT NULL, cache INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(id))");
            database.execSQL("INSERT INTO songs (id, title, trackNumber, discNumber, year, duration, albumId, albumName, artistId, artistName, albumArtistId, albumArtistName, `primary`, blurHash, favorite, path, size, container, codec, supportsTranscoding, sampleRate, bitRate, bitDepth, channels, cache) SELECT id, title, trackNumber, discNumber, year, duration, albumId, albumName, artistId, artistName, albumArtistId, albumArtistName, `primary`, blurHash, favorite, path, size, container, codec, supportsTranscoding, sampleRate, bitRate, bitDepth, channels, cache FROM songsOld");
            database.execSQL("DROP TABLE songsOld");
        }
    };

    /**
     * Two columns for the album artist. Both stay null on rows already downloaded until the
     * library is read from the server again, which is why everything reading them falls back to
     * the track artist rather than treating a null as an artist of its own.
     */
    public static final Migration Migration8 = new Migration(7, 8) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE songs ADD COLUMN albumArtistId TEXT");
            database.execSQL("ALTER TABLE songs ADD COLUMN albumArtistName TEXT");
        }
    };

    public static final Migration Migration2 = new Migration(1, 2) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE servers (id TEXT NOT NULL PRIMARY KEY, name TEXT,"
                    + "url TEXT, user TEXT, token TEXT)");
        }
    };

    public static final Migration Migration3 = new Migration(2, 3) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("DROP TABLE servers");

            database.execSQL("CREATE TABLE servers (id TEXT NOT NULL PRIMARY KEY,"
                    + "name TEXT, url TEXT)");
            database.execSQL("CREATE TABLE users (id TEXT NOT NULL PRIMARY KEY,"
                    + "serverId TEXT, name TEXT, token TEXT)");
        }
    };

    public static final Migration Migration4 = new Migration(3, 4) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("DROP TABLE servers");
            database.execSQL("DROP TABLE users");

            database.execSQL("CREATE TABLE users (id TEXT NOT NULL PRIMARY KEY,"
                    + "name TEXT, server TEXT, token TEXT)");
        }
    };

    public static final Migration Migration5 = new Migration(4, 5) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE songs ADD COLUMN cache INTEGER NOT NULL DEFAULT 1");

            database.execSQL("CREATE TABLE cache (id TEXT NOT NULL PRIMARY KEY,"
                    + "cache INTEGER NOT NULL DEFAULT 1)");
        }
    };

    public static final Migration Migration6 = new Migration(5, 6) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("DROP TABLE queueSongs");

            database.execSQL("CREATE TABLE queueSongs ('index' INTEGER NOT NULL,"
                + "queue INTEGER NOT NULL, songId TEXT,"
                + "PRIMARY KEY ('index', queue),"
                + "FOREIGN KEY (songId) REFERENCES songs(id) ON DELETE CASCADE)");
        }
    };

    public static final Migration Migration7 = new Migration(6, 7) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("DELETE FROM queueSongs");
            database.execSQL("DROP TABLE songs");

            database.execSQL("CREATE TABLE songs (id TEXT NOT NULL PRIMARY KEY,"
                    + "title TEXT,"
                    + "trackNumber INTEGER NOT NULL,"
                    + "discNumber INTEGER NOT NULL,"
                    + "year INTEGER NOT NULL,"
                    + "duration INTEGER NOT NULL,"
                    + "albumId TEXT,"
                    + "albumName TEXT,"
                    + "artistId TEXT,"
                    + "artistName TEXT,"
                    + "'primary' TEXT,"
                    + "blurHash TEXT,"
                    + "favorite INTEGER NOT NULL,"
                    + "path TEXT,"
                    + "size INTEGER NOT NULL,"
                    + "container TEXT,"
                    + "codec TEXT,"
                    + "supportsTranscoding INTEGER NOT NULL,"
                    + "sampleRate INTEGER NOT NULL,"
                    + "bitRate INTEGER NOT NULL,"
                    + "bitDepth INTEGER NOT NULL,"
                    + "channels INTEGER NOT NULL,"
                    + "cache INTEGER NOT NULL DEFAULT 1)");
        }
    };
}
