package me.ash.resonance.db;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "local_file_hashes")
public class LocalFileHashEntity {
    @PrimaryKey
    public long localId;

    public long size;
    public long dateModified;

    @NonNull
    public String contentHash;
}
