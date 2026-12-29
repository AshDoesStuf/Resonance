package me.ash.resonance.server;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import me.ash.resonance.R;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.DownloadedSongEntity;
import me.ash.resonance.db.ImportedSongEntity;
import me.ash.resonance.db.LocalFileHashDao;
import me.ash.resonance.db.LocalFileHashEntity;
import me.ash.resonance.db.ServerSongEntity;
import me.ash.resonance.util.HashUtils;

public class BackupWorker extends Worker {
  private static final String TAG = "BackupWorker";

  /**
   * Safety net so a hung run can't hold the CPU awake forever. Matches the 6h limit Android 15
   * puts on dataSync foreground services.
   */
  private static final long WAKE_LOCK_TIMEOUT_MS = 6L * 60 * 60 * 1000;

  private final ServerRepository repository;
  private final AppDatabase db;
  /** Uploads: network-bound, so a small fixed pool is plenty. */
  private final ExecutorService ioExecutor;
  /** Hashing: disk + CPU bound, so scale with the device. */
  private final ExecutorService hashExecutor;
  private PowerManager.WakeLock wakeLock;

  public BackupWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
    super(context, workerParams);
    this.repository = ServerRepository.get(context);
    this.db = AppDatabase.get(context);
    this.ioExecutor = Executors.newFixedThreadPool(4);
    int cores = Runtime.getRuntime().availableProcessors();
    this.hashExecutor = Executors.newFixedThreadPool(Math.min(8, Math.max(4, cores)));
  }

  public static void forgetLastBackup(Context context) {
    context.getSharedPreferences("backup_state", Context.MODE_PRIVATE).edit().clear().apply();
  }

  /**
   * Required for expedited work on Android 11 and below (WorkManager throws without it), and used
   * as the notification if the system promotes this worker to a foreground service itself.
   */
  @NonNull
  @Override
  public ForegroundInfo getForegroundInfo() {
    return createForegroundInfo("Library sync");
  }

  @Override
  public void onStopped() {
    super.onStopped();
    // Interrupt in-flight hashing/uploads instead of letting them run on after a cancel.
    hashExecutor.shutdownNow();
    ioExecutor.shutdownNow();
    releaseWakeLock();
  }

  /**
   * A foreground service keeps the process alive, but not the CPU: with the screen off the device
   * can still suspend mid-hash. A partial wake lock keeps the CPU running for the length of the run.
   */
  private void acquireWakeLock() {
    try {
      PowerManager pm = (PowerManager) getApplicationContext().getSystemService(Context.POWER_SERVICE);
      if (pm == null) return;
      wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Resonance:BackupWorker");
      wakeLock.setReferenceCounted(false);
      wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
    } catch (Exception e) {
      Log.w(TAG, "Could not acquire wake lock", e);
    }
  }

  private void releaseWakeLock() {
    PowerManager.WakeLock lock = wakeLock;
    if (lock != null && lock.isHeld()) {
      try {
        lock.release();
      } catch (Exception ignored) {
      }
    }
  }

  /**
   * Starts the foreground service and waits for the result. setForegroundAsync fails silently if
   * Android refuses to start a foreground service from the background, which would leave the work
   * running as a plain job that gets stopped when the device sleeps, so surface that in the log.
   */
  private void promoteToForeground(String text) {
    try {
      setForegroundAsync(createForegroundInfo(text)).get();
    } catch (Exception e) {
      Log.w(TAG, "Could not run as a foreground service; backup may be stopped when the device sleeps", e);
    }
  }

  @NonNull
  @Override
  public Result doWork() {
    if (!repository.isConfigured()) return Result.success();
    // Never hash files while they are being rewritten
    if (!me.ash.resonance.yt.LibraryRetagger.FILE_LOCK.tryLock()) return Result.retry();
    try {
      List<LocalSongInfo> localSongs = scanLocalSongs();
      android.content.SharedPreferences prefs =
          getApplicationContext().getSharedPreferences("backup_state", Context.MODE_PRIVATE);
      long signature = signatureOf(localSongs);
      if (signature == prefs.getLong("signature", 0)) return Result.success();

      acquireWakeLock();
      promoteToForeground("Starting local backup...");
      processSongs(localSongs);

      // Only remember this state if every song actually made it through
      boolean allHashed = true;
      for (LocalSongInfo s : localSongs) allHashed &= s.contentHash != null;
      if (!isStopped() && allHashed) prefs.edit().putLong("signature", signature).apply();

      setProgressAsync(new Data.Builder().putString("status", "Backup complete").build());
      me.ash.resonance.MusicLoader.invalidate();
      me.ash.resonance.playlist.PlaylistSyncWorker.scheduleOneTime(getApplicationContext());
      return Result.success();
    } catch (Exception e) {
      Log.e(TAG, "Backup failed", e);
      setProgressAsync(new Data.Builder().putString("status", "Backup failed: " + e.getMessage()).build());
      me.ash.resonance.MusicLoader.invalidate();
      return Result.retry();
    } finally {
      hashExecutor.shutdownNow();
      ioExecutor.shutdownNow();
      releaseWakeLock();
      me.ash.resonance.yt.LibraryRetagger.FILE_LOCK.unlock();
    }
  }

  private long signatureOf(List<LocalSongInfo> songs) {
    long signature = songs.size() + 1;
    for (LocalSongInfo s : songs) {
      signature += java.util.Objects.hash(s.localId, s.size, s.dateModified,
          s.title, s.artist, s.album, s.videoId);
    }
    return signature;
  }

  private void updateProgress(String status, int current, int total) {
    Data data = new Data.Builder()
        .putString("status", status)
        .putInt("current", current)
        .putInt("total", total)
        .build();
    setProgressAsync(data);
    setForegroundAsync(createForegroundInfo(status));
  }

  // Progress counts songs that are completely finished; hashing runs ahead and is shown separately
  private final AtomicInteger hashedCount = new AtomicInteger();
  private volatile int finishedCount;
  private volatile int totalCount;

  private synchronized void report(String activity) {
    int hashed = hashedCount.get();
    String status = "Backed up " + finishedCount + "/" + totalCount;
    if (hashed < totalCount) status += " \u00b7 hashed " + hashed + "/" + totalCount;
    if (activity != null) status += " \u00b7 " + activity;
    updateProgress(status, finishedCount, totalCount);
  }

  private void processSongs(List<LocalSongInfo> songs) throws IOException {
    int total = songs.size();
    totalCount = total;
    finishedCount = 0;
    hashedCount.set(0);

    // Load the whole hash cache once rather than one Room query per song. On a library that is
    // already hashed this makes the "hashing" phase near-instant.
    Map<Long, LocalFileHashEntity> cache = new HashMap<>();
    for (LocalFileHashEntity h : db.localFileHashDao().getAll()) cache.put(h.localId, h);

    // Queue every hash up front. The hash pool keeps working ahead through the library while the
    // loop below is busy checking/uploading earlier batches, so disk and network overlap instead
    // of taking turns.
    List<Future<?>> hashFutures = new ArrayList<>(total);
    for (LocalSongInfo song : songs) {
      hashFutures.add(hashExecutor.submit(() -> {
        if (isStopped()) return;
        updateHash(song, cache);
        int c = hashedCount.incrementAndGet();
        if (c % 10 == 0 || c == total) report(null);
      }));
    }

    for (int i = 0; i < songs.size(); i += 100) {
      if (isStopped()) break;
      int end = Math.min(i + 100, songs.size());
      List<LocalSongInfo> batch = new ArrayList<>(songs.subList(i, end));

      // 1. Wait for this batch's hashes (later batches are already being hashed)
      for (Future<?> f : hashFutures.subList(i, end)) {
        try {
          f.get();
        } catch (Exception e) {
          if (isStopped()) return;
          Log.e(TAG, "Hash failed", e);
        }
      }
      if (isStopped()) break;

      // 2. Check and Upload batch
      report("checking server");
      checkAndUploadBatch(batch);

      // 3. Push videoId metadata for songs that have one
      syncVideoIdMetadata(batch);

      finishedCount = end;
      report(null);
    }
  }

  private void syncVideoIdMetadata(List<LocalSongInfo> batch) {
    List<ServerRepository.MetadataEntry> entries = new ArrayList<>();
    for (LocalSongInfo song : batch) {
      if (song.contentHash == null || song.videoId == null || song.videoId.isEmpty()) continue;
      if (!song.videoId.matches("^[A-Za-z0-9_-]{11}$")) {
        Log.w(TAG, "Skipping malformed videoId for " + song.title + ": " + song.videoId);
        continue;
      }
      entries.add(new ServerRepository.MetadataEntry(song.contentHash, song.videoId));
    }
    if (entries.isEmpty()) return;

    for (int i = 0; i < entries.size(); i += 30) {
      int end = Math.min(i + 30, entries.size());
      List<ServerRepository.MetadataEntry> chunk = entries.subList(i, end);
      try {
        ServerRepository.MetadataUpdateResponse res = repository.updateMetadata(chunk);
        Log.d(TAG, "Metadata sync: updated=" + res.tracksUpdated
            + " skipped=" + res.tracksSkipped
            + " artworkCached=" + res.artworkCached);
      } catch (Exception e) {
        Log.e(TAG, "videoId metadata sync failed for batch", e);
      }
    }
  }

  private void updateHash(LocalSongInfo song, Map<Long, LocalFileHashEntity> cache) {
    LocalFileHashDao hashDao = db.localFileHashDao();
    LocalFileHashEntity cached = cache.get(song.localId);

    if (cached != null && cached.size == song.size && cached.dateModified == song.dateModified) {
      song.contentHash = cached.contentHash;
    } else {
      // Retagged files carry their pre-tagging hash, so the server still recognises them
      String hash = me.ash.resonance.yt.LibraryRetagger.storedHash(getApplicationContext(), song.uri);
      if (hash == null) {
        hash = HashUtils.calculateSHA256(getApplicationContext(), song.uri, this::isStopped);
      }
      if (hash != null) {
        song.contentHash = hash;
        LocalFileHashEntity entity = new LocalFileHashEntity();
        entity.localId = song.localId;
        entity.size = song.size;
        entity.dateModified = song.dateModified;
        entity.contentHash = hash;
        hashDao.insert(entity);
      }
    }
  }

  private void checkAndUploadBatch(List<LocalSongInfo> batch) throws IOException {
    List<String> hashes = new ArrayList<>();
    Map<String, LocalSongInfo> hashToSong = new HashMap<>();
    for (LocalSongInfo s : batch) {
      if (s.contentHash != null) {
        hashes.add(s.contentHash);
        hashToSong.put(s.contentHash, s);
      }
    }

    if (hashes.isEmpty()) return;

    ServerRepository.HashCheckResponse response = repository.checkHashes(hashes);
    List<Future<?>> uploadFutures = new ArrayList<>();
    java.util.concurrent.atomic.AtomicBoolean hasUploadError = new java.util.concurrent.atomic.AtomicBoolean(false);

    for (ServerRepository.HashCheckResult result : response.tracks) {
      LocalSongInfo song = hashToSong.get(result.contentHash);
      if (song == null) continue;

      if (result.exists) {
        saveServerMapping(song, result.trackId);
      } else {
        uploadFutures.add(ioExecutor.submit(() -> {
          try {
            uploadSong(song);
          } catch (IOException e) {
            Log.e(TAG, "Failed to upload " + song.title, e);
            hasUploadError.set(true);
          }
        }));
      }
    }

    for (Future<?> f : uploadFutures) {
      try {
        f.get();
      } catch (Exception e) {
        Log.e(TAG, "Upload task failed", e);
        hasUploadError.set(true);
      }
    }

    if (hasUploadError.get()) {
      throw new IOException("One or more song uploads failed in this batch");
    }
  }

  private void uploadSong(LocalSongInfo song) throws IOException {
    report("uploading " + song.title);

    String extension = getExtensionFromFileName(song.fileName);
    if (extension == null) {
      Log.w(TAG, "No extension in filename for " + song.title + ", falling back to MIME guess");
      extension = getExtensionFromMime(song.mimeType);
    }
    // A retagged file's bytes no longer match contentHash, so send both
    String fileHash = HashUtils.calculateSHA256(getApplicationContext(), song.uri, this::isStopped);
    if (fileHash == null) throw new IOException("Could not hash " + song.title);
    String originalHash = fileHash.equals(song.contentHash) ? null : song.contentHash;
    ServerRepository.CreateUploadResponse createRes = repository.createUpload(
        fileHash, song.size, song.mimeType, song.title, song.artist, song.album, song.videoId, extension,
        originalHash);

    if (createRes.dedupHit) {
      saveServerMapping(song, createRes.trackId);
      return;
    }

    String uploadId = createRes.uploadId;
    int chunkSize = createRes.chunkSize;
    long bytesUploaded = 0;

    try (InputStream in = getApplicationContext().getContentResolver().openInputStream(song.uri)) {
      if (in == null) throw new IOException("Could not open input stream");
      int chunkNumber = 0;
      byte[] buffer = new byte[chunkSize];

      while (true) {
        int totalRead = 0;
        int read;
        // Keep reading until buffer is full or stream ends
        while (totalRead < chunkSize && (read = in.read(buffer, totalRead, chunkSize - totalRead)) != -1) {
          totalRead += read;
        }

        if (totalRead == 0) break; // stream ended, nothing left

        byte[] chunkData;
        if (totalRead < chunkSize) {
          chunkData = new byte[totalRead];
          System.arraycopy(buffer, 0, chunkData, 0, totalRead);
        } else {
          chunkData = buffer;
        }

        repository.uploadChunk(uploadId, chunkNumber, chunkData);
        bytesUploaded += totalRead;
        chunkNumber++;

        if (totalRead < chunkSize) break; // that was the last (partial) chunk
      }
    } catch (Exception e) {
      repository.abortUpload(uploadId);
      throw e;
    }

    String trackId = repository.completeUpload(uploadId, fileHash, extension);
    saveServerMapping(song, trackId);
  }

  private void saveServerMapping(LocalSongInfo song, String serverId) {
    ServerSongEntity e = new ServerSongEntity();
    e.serverId = serverId;
    e.contentHash = song.contentHash;
    e.title = song.title;
    e.artist = song.artist;
    e.album = song.album;
    e.durationMs = song.durationMs;
    e.lastSyncedAt = System.currentTimeMillis();
    db.serverSongDao().insert(e);
  }

  private String getExtensionFromFileName(String fileName) {
    if (fileName == null) return null;
    int dot = fileName.lastIndexOf('.');
    if (dot == -1 || dot == fileName.length() - 1) return null;
    return fileName.substring(dot + 1).toLowerCase();
  }

  private String getExtensionFromMime(String mimeType) {
    if (mimeType == null) return "mp3"; // Default
    switch (mimeType.toLowerCase()) {
      case "audio/mpeg":
      case "audio/mp3":
        return "mp3";
      case "audio/mp4":
      case "audio/m4a":
      case "audio/x-m4a":
        return "m4a";
      case "audio/ogg":
      case "application/ogg":
      case "audio/x-vorbis+ogg":
        return "ogg";
      case "audio/flac":
      case "audio/x-flac":
        return "flac";
      case "audio/wav":
      case "audio/x-wav":
        return "wav";
      case "audio/webm":
        return "webm";
      case "audio/aac":
      case "audio/x-aac":
        return "aac";
      default:
        Log.w(TAG, "Unknown mimeType for extension mapping: " + mimeType);
        return "mp3";
    }
  }

  private ForegroundInfo createForegroundInfo(@NonNull String progress) {
    Context context = getApplicationContext();

    Notification notification = new NotificationCompat.Builder(context, "sync_channel")
        .setContentTitle("Library Sync")
        .setTicker("Library Sync")
        .setContentText(progress)
        .setSmallIcon(R.drawable.ic_music_note) // Use a valid icon
        .setOngoing(true)
        .build();

    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
      return new ForegroundInfo(1002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    } else {
      return new ForegroundInfo(1002, notification);
    }
  }

  private List<LocalSongInfo> scanLocalSongs() {
    List<LocalSongInfo> songs = new ArrayList<>();

    // 1. Load enriched metadata from DB
    Map<Long, DownloadedSongEntity> downloadedMap = new HashMap<>();
    for (DownloadedSongEntity d : db.downloadedSongDao().getAll()) {
      downloadedMap.put(d.mediaStoreId, d);
    }
    Map<Long, ImportedSongEntity> importedMap = new HashMap<>();
    for (ImportedSongEntity i : db.importedSongDao().getAll()) {
      importedMap.put(i.localId, i);
    }

    String[] projection = {
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.SIZE,
        MediaStore.Audio.Media.DATE_MODIFIED,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.MIME_TYPE,
        MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DISPLAY_NAME
    };
    String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0";
    try (Cursor cursor = getApplicationContext().getContentResolver().query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, selection, null, null)) {
      if (cursor != null) {
        int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
        int sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE);
        int dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED);
        int titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
        int artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
        int albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
        int mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE);
        int durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
        int nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME);

        while (cursor.moveToNext()) {
          LocalSongInfo info = new LocalSongInfo();
          info.localId = cursor.getLong(idCol);
          info.size = cursor.getLong(sizeCol);
          info.dateModified = cursor.getLong(dateCol);

          // Default from MediaStore
          info.title = cursor.getString(titleCol);
          info.artist = cursor.getString(artistCol);
          info.album = cursor.getString(albumCol);

          // Override with enriched metadata if available
          if (downloadedMap.containsKey(info.localId)) {
            DownloadedSongEntity d = downloadedMap.get(info.localId);
            if (d != null) {
              info.title = d.title;
              info.artist = d.artist;
              info.album = d.album;
              info.videoId = d.videoId;
            }
          } else if (importedMap.containsKey(info.localId)) {
            ImportedSongEntity i = importedMap.get(info.localId);
            if (i != null) {
              info.title = i.title;
              info.artist = i.artist;
              info.album = i.album;
              info.videoId = i.videoId;
            }
          }

          info.mimeType = cursor.getString(mimeCol);
          info.durationMs = cursor.getLong(durationCol);
          info.uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, String.valueOf(info.localId));
          info.fileName = cursor.getString(nameCol);
          songs.add(info);
        }
      }
    }
    return songs;
  }

  private static class LocalSongInfo {
    long localId;
    long size;
    long dateModified;
    String title;
    String artist;
    String album;
    String videoId;
    String mimeType;
    long durationMs;
    Uri uri;
    String contentHash;
    String fileName;
  }
}
