package me.ash.resonance.db;

import androidx.room.Entity;
import androidx.room.PrimaryKey;

import java.util.UUID;

@Entity(tableName = "playlists")
public class PlaylistEntity {
    @PrimaryKey(autoGenerate = true)
    public long id;

    public String clientPlaylistId;
    public String name;
    public boolean dirty;
    public String serverPlaylistId;
    public long lastModifiedAt;

    public PlaylistEntity() {
        this.clientPlaylistId = UUID.randomUUID().toString();
        this.dirty = true;
        this.lastModifiedAt = System.currentTimeMillis();
    }
}
