package com.dkanada.gramophone.database;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * How loud the server measured one track, in dB against -18 LUFS, and the same across its album.
 *
 * <p>This lives apart from the song row on purpose. A song row is rewritten wholesale every time
 * the queue is saved, from objects built out of server responses, and those carry no loudness
 * because the api client drops the field. A column on that row would be wiped on every save. A
 * row of its own is only ever written by the one thing that knows the figure.
 *
 * <p>A row whose values are both null means the server was asked and had nothing, which is a
 * different thing from no row at all, and stops the question being asked again on every launch.
 * That answer is not final, though: a server whose loudness scan has not run yet answers that
 * way for the whole library, so the time of asking is kept and an empty answer is allowed to
 * go stale.
 */
@Entity(tableName = "gains")
public class SongGain {
    @NonNull
    @PrimaryKey
    public String id;

    public Float track;
    public Float album;

    /** when the server last answered about this track, in epoch millis */
    public long asked;

    public SongGain() {
        this.id = "";
    }

    public SongGain(@NonNull String id, Float track, Float album, long asked) {
        this.id = id;
        this.track = track;
        this.album = album;
        this.asked = asked;
    }
}
