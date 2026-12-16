package me.ash.resonance.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import java.util.List;

@Dao
public interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY name ASC")
    List<PlaylistEntity> getAllPlaylists();

    @Query("SELECT * FROM playlists WHERE name = :name LIMIT 1")
    PlaylistEntity getPlaylistByName(String name);

    @Query("SELECT * FROM playlists WHERE id = :id LIMIT 1")
    PlaylistEntity getPlaylistById(long id);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertPlaylist(PlaylistEntity playlist);

    @Query("UPDATE playlists SET name = :newName, dirty = 1, lastModifiedAt = :timestamp WHERE name = :oldName")
    void renamePlaylist(String oldName, String newName, long timestamp);

    @Query("DELETE FROM playlists WHERE name = :name")
    void deletePlaylistByName(String name);

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC")
    List<PlaylistTrackEntity> getTracksForPlaylist(long playlistId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertTracks(List<PlaylistTrackEntity> tracks);

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    void deleteTracksForPlaylist(long playlistId);

    @Transaction
    default void updatePlaylistTracks(long playlistId, List<String> mediaIds) {
        deleteTracksForPlaylist(playlistId);
        java.util.List<PlaylistTrackEntity> tracks = new java.util.ArrayList<>();
        for (int i = 0; i < mediaIds.size(); i++) {
            PlaylistTrackEntity t = new PlaylistTrackEntity();
            t.playlistId = playlistId;
            t.mediaId = mediaIds.get(i);
            t.position = i;
            tracks.add(t);
        }
        insertTracks(tracks);
        markPlaylistDirty(playlistId, System.currentTimeMillis());
    }

    @Query("UPDATE playlists SET dirty = :dirty, serverPlaylistId = :serverId WHERE id = :playlistId")
    void updateSyncStatus(long playlistId, boolean dirty, String serverId);

    @Query("UPDATE playlists SET dirty = 1, lastModifiedAt = :timestamp WHERE id = :playlistId")
    void markPlaylistDirty(long playlistId, long timestamp);

    @Query("SELECT * FROM playlists WHERE dirty = 1")
    List<PlaylistEntity> getDirtyPlaylists();

    @Query("UPDATE playlists SET dirty = 1")
    void markAllPlaylistsDirty();
}
