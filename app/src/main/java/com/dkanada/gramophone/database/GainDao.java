package com.dkanada.gramophone.database;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface GainDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertGains(List<SongGain> gains);

    @Query("SELECT * FROM gains")
    List<SongGain> getGains();

    /** downloaded music the server has never been asked about */
    @Query("SELECT id FROM cache WHERE id NOT IN (SELECT id FROM gains)")
    List<String> getCachedIdsWithoutGain();

    @Query("DELETE FROM gains")
    void deleteGains();
}
