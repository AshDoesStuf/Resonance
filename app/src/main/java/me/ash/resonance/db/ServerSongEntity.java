package me.ash.resonance.db;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "server_songs")
public class ServerSongEntity {
    @PrimaryKey
    @NonNull
    public String serverId;
    public String contentHash;
    public String title;
    public String artist;
    public String album;
    public Long durationMs;
    public String localCacheUri;
    public long lastSyncedAt;
}
