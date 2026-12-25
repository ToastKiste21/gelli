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

    /**
     * Everything the app holds a row for - the saved queue, the library it has browsed, and the
     * downloads - that has no usable answer: never asked, or asked before the given time and
     * told there was nothing. The second kind is how a server whose loudness scan has not run
     * yet answers, so it has to come back round.
     *
     * <p>Downloads are taken from their own table as well as from the song table, because a
     * download is what has to work with no connection at all and must not depend on a song row
     * still being there.
     */
    @Query("SELECT id FROM (SELECT id FROM songs UNION SELECT id FROM cache) WHERE id NOT IN ("
            + "SELECT id FROM gains WHERE track IS NOT NULL OR album IS NOT NULL OR asked > :since)")
    List<String> getIdsNeedingGain(long since);

    @Query("DELETE FROM gains")
    void deleteGains();
}
