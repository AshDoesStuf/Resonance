package me.ash.resonance.db;

import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(
    tableName = "playlist_tracks",
    foreignKeys = @ForeignKey(
        entity = PlaylistEntity.class,
        parentColumns = "id",
        childColumns = "playlistId",
        onDelete = ForeignKey.CASCADE
    ),
    indices = {@Index("playlistId")}
)
public class PlaylistTrackEntity {
    @PrimaryKey(autoGenerate = true)
    public long id;

    public long playlistId;
    public String mediaId;
    public int position;
}
