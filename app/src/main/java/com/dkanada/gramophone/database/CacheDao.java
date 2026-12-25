package com.dkanada.gramophone.database;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.dkanada.gramophone.model.Song;

import java.util.List;

@Dao
public interface CacheDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertCache(Cache cache);

    @Query("SELECT * FROM songs LEFT JOIN cache USING(id) WHERE songs.id IN (:ids)")
    List<Song> getSongs(List<String> ids);

    @Query("SELECT cache FROM cache WHERE id = :id")
    boolean isCached(String id);

    @Query("SELECT id FROM cache")
    List<String> getAllCachedIds();

    @Query("SELECT id FROM cache WHERE id NOT IN (SELECT id FROM songs)")
    List<String> getCachedIdsWithoutSong();

    @Query("DELETE FROM cache WHERE id = :id")
    void deleteCache(String id);
}
