package me.ash.resonance.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Delete;

import java.util.List;

@Dao
public interface ServerSongDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(ServerSongEntity song);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<ServerSongEntity> songs);

    @Query("SELECT * FROM server_songs")
    List<ServerSongEntity> getAll();

    @Query("SELECT * FROM server_songs WHERE serverId = :serverId LIMIT 1")
    ServerSongEntity getByServerId(String serverId);

    @Query("DELETE FROM server_songs WHERE serverId = :serverId")
    void deleteByServerId(String serverId);

    @Query("DELETE FROM server_songs")
    void deleteAll();
}
