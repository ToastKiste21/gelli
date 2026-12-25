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
     * Everything the app holds a row for - the saved queue, the library it has browsed, and
     * the downloads - that still has a question open. A row counts as finally answered only
     * when both figures are in; anything less goes stale after a while, because an answer of
     * "nothing" is what a server gives before its loudness scan has run and must not stand
     * for ever. A time in the future counts as stale too, so a wrong device clock cannot
     * freeze a row.
     *
     * <p>Downloads are taken from their own table as well as from the song table, because a
     * download is what has to work with no connection at all and must not depend on a song
     * row still being there.
     */
    @Query("SELECT id FROM (SELECT id FROM songs UNION SELECT id FROM cache) WHERE id NOT IN ("
            + "SELECT id FROM gains WHERE (track IS NOT NULL AND album IS NOT NULL)"
            + " OR (asked > :since AND asked <= :now))")
    List<String> getIdsNeedingGain(long since, long now);

    /** every track the app could be asked to play, for a refresh the user asked for */
    @Query("SELECT id FROM (SELECT id FROM songs UNION SELECT id FROM cache)")
    List<String> getAllKnownIds();
}
