package me.ash.resonance.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface ImportedSongDao {

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  void insert(ImportedSongEntity song);

  @Query("SELECT * FROM imported_songs")
  List<ImportedSongEntity> getAll();

  @Query("SELECT COUNT(*) FROM imported_songs WHERE videoId = :videoId")
  int countByVideoId(String videoId);

  @Query("SELECT * FROM imported_songs WHERE videoId = :videoId LIMIT 1")
  ImportedSongEntity getByVideoId(String videoId);

  @Query("SELECT * FROM imported_songs WHERE localId = :id LIMIT 1")
  ImportedSongEntity getByLocalId(long id);

  @Query("SELECT videoId FROM imported_songs WHERE videoId IN (:ids)")
  List<String> findExistingVideoIds(List<String> ids);

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  void insertAll(List<ImportedSongEntity> entities);
}