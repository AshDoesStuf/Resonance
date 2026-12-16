package me.ash.resonance.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface LocalFileHashDao {
    @Query("SELECT * FROM local_file_hashes WHERE localId = :localId LIMIT 1")
    LocalFileHashEntity get(long localId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(LocalFileHashEntity entity);

    @Query("DELETE FROM local_file_hashes WHERE localId = :localId")
    void delete(long localId);

    @Query("DELETE FROM local_file_hashes")
    void deleteAll();
}
