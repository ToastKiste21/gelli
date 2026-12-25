package com.dkanada.gramophone.database;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Update;

import com.dkanada.gramophone.model.Song;

import java.util.List;

@Dao
public interface SongDao {
    // REPLACE resolves a conflict by deleting the old row, which cascades into
    // queueSongs, so rows are inserted when absent and updated when present
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertSongsIfAbsent(List<Song> songs);

    @Update
    void updateSongs(List<Song> songs);

    @Transaction
    default void insertSongs(List<Song> songs) {
        insertSongsIfAbsent(songs);
        updateSongs(songs);
    }

    @Query("DELETE FROM songs")
    void deleteSongs();

    @Query("DELETE FROM songs WHERE id NOT IN (SELECT id FROM cache)")
    void deleteSongsNotCached();

    @Query("SELECT * FROM songs WHERE id = :id")
    Song getSong(String id);

    /** downloaded before the album artist had a column of its own, so it is still empty */
    @Query("SELECT id FROM songs WHERE id IN (SELECT id FROM cache) AND albumArtistId IS NULL")
    List<String> getCachedIdsWithoutAlbumArtist();

    @Query("SELECT * FROM songs WHERE id IN (SELECT id FROM cache)")
    List<Song> getCachedSongs();
}
