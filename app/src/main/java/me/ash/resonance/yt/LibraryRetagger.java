package me.ash.resonance.yt;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import me.ash.resonance.R;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.DownloadedSongEntity;
import me.ash.resonance.db.ImportedSongEntity;
import me.ash.resonance.db.LocalFileHashEntity;
import me.ash.resonance.util.HashUtils;

/** Embeds tags into songs already on disk, preserving the hash the server knows them by. */
public class LibraryRetagger extends Worker {

  private static final String TAG = "LibraryRetagger";
  private static final String CHANNEL = "retag";
  private static final int NOTIFICATION_ID = 4711;
  private static final int THREADS = 4;

  /** Held while files are being rewritten or hashed. */
  public static final ReentrantLock FILE_LOCK = new ReentrantLock();

  public LibraryRetagger(@NonNull Context context, @NonNull WorkerParameters params) {
    super(context, params);
  }

  public static void enqueue(Context ctx) {
    WorkManager.getInstance(ctx).enqueueUniqueWork("retag_library", ExistingWorkPolicy.KEEP,
        new OneTimeWorkRequest.Builder(LibraryRetagger.class).build());
  }

  /** Downloaded and imported songs that still exist in MediaStore. */
  public static List<Uri> targetUris(Context ctx) {
    List<Uri> uris = new ArrayList<>();
    for (Long id : targets(ctx).keySet()) {
      Uri uri = uriFor(id);
      if (query(ctx, uri, MediaStore.Audio.Media._ID) != null) uris.add(uri);
    }
    return uris;
  }

  /** The pre-tagging SHA-256 saved inside the file, or null if there isn't one. */
  public static String storedHash(Context ctx, Uri uri) {
    Tag tag = readTag(query(ctx, uri, MediaStore.Audio.Media.DATA));
    if (tag == null) return null;
    String comment = tag.getFirst(FieldKey.COMMENT);
    return comment.startsWith(AudioTagger.HASH_PREFIX)
        ? comment.substring(AudioTagger.HASH_PREFIX.length()) : null;
  }

  @NonNull
  @Override
  public Result doWork() {
    Context ctx = getApplicationContext();
    ctx.getSystemService(NotificationManager.class).createNotificationChannel(
        new NotificationChannel(CHANNEL, "Tagging songs", NotificationManager.IMPORTANCE_LOW));

    AtomicInteger finished = new AtomicInteger();
    AtomicInteger done = new AtomicInteger();
    AtomicInteger failed = new AtomicInteger();
    Map<String, Integer> skipped = new ConcurrentSkipListMap<>();
    FILE_LOCK.lock();
    ExecutorService pool = Executors.newFixedThreadPool(THREADS);
    try {
      restoreInterrupted(ctx);
      Map<Long, YtTrack> targets = targets(ctx);
      showProgress(0, targets.size());
      List<Callable<Void>> tasks = new ArrayList<>();
      for (Map.Entry<Long, YtTrack> e : targets.entrySet()) {
        tasks.add(() -> {
          if (isStopped()) return null;
          try {
            String skipReason = retag(ctx, e.getKey(), e.getValue());
            if (skipReason == null) done.incrementAndGet();
            else skipped.merge(skipReason, 1, Integer::sum);
          } catch (Exception ex) {
            Log.w(TAG, "Failed to tag " + e.getValue().title, ex);
            failed.incrementAndGet();
          }
          int count = finished.incrementAndGet();
          if (count % 5 == 0) showProgress(count, targets.size());
          return null;
        });
      }
      pool.invokeAll(tasks); // returns once every song is done
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      // Don't release the lock while a song is still being written
      pool.shutdown();
      awaitFinish(pool);
      FILE_LOCK.unlock();
    }

    me.ash.resonance.MusicLoader.invalidate();
    // A separate ID, because WorkManager removes the foreground notification when we finish
    ctx.getSystemService(NotificationManager.class).notify(NOTIFICATION_ID + 1,
        notification("Tagged " + done.get() + ", failed " + failed.get() + ", skipped " + skipped));
    return Result.success();
  }

  private synchronized void showProgress(int count, int total) {
    setForegroundAsync(new ForegroundInfo(NOTIFICATION_ID,
        notification(count + " / " + total),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC));
  }

  private static void awaitFinish(ExecutorService pool) {
    boolean interrupted = false;
    while (true) {
      try {
        if (pool.awaitTermination(1, TimeUnit.MINUTES)) break;
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  private Notification notification(String text) {
    return new NotificationCompat.Builder(getApplicationContext(), CHANNEL)
        .setSmallIcon(R.drawable.music_note_24px)
        .setContentTitle("Writing song tags")
        .setContentText(text)
        .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
        .build();
  }

  /** Returns null once tagged, otherwise why the file was left alone. */
  private static String retag(Context ctx, long id, YtTrack track) throws Exception {
    Uri uri = uriFor(id);
    String path = query(ctx, uri, MediaStore.Audio.Media.DATA);
    if (path == null) return "missing";
    // Matroska/WebM can't hold our tags, but its Opus audio can move into an Ogg file
    String lower = path.toLowerCase(java.util.Locale.ROOT);
    boolean matroska = lower.endsWith(".mka") || lower.endsWith(".webm");
    if (!matroska && !isTaggable(path)) {
      return "unsupported " + lower.substring(lower.lastIndexOf('.') + 1);
    }

    Tag existing = readTag(path);
    if (existing != null) {
      String title = existing.getFirst(FieldKey.TITLE);
      if (!title.isEmpty() && !title.contains("[" + track.videoId + "]")) return "already tagged";
    }

    LocalFileHashEntity cached = AppDatabase.get(ctx).localFileHashDao().get(id);
    String size = query(ctx, uri, MediaStore.Audio.Media.SIZE);
    String modified = query(ctx, uri, MediaStore.Audio.Media.DATE_MODIFIED);
    String hash = cached != null
        && String.valueOf(cached.size).equals(size)
        && String.valueOf(cached.dateModified).equals(modified)
        ? cached.contentHash : HashUtils.calculateSHA256(ctx, uri);
    if (hash == null) throw new IllegalStateException("Couldn't hash " + path);

    // The backup stays on disk until the rewrite succeeds, even if the app is killed
    File backup = new File(ctx.getFilesDir(), "retag_" + id + ".bak");
    if (backup.exists()) throw new IllegalStateException("Unrestored backup for " + path);
    File partial = new File(ctx.getFilesDir(), "retag_" + id + ".partial");
    try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
      Files.copy(in, partial.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    if (!partial.renameTo(backup)) throw new IllegalStateException("Couldn't create backup");

    File tagged;
    try {
      tagged = AudioTagger.tag(ctx, backup, track, hash);
    } catch (Exception e) {
      backup.delete();
      throw e;
    }
    try {
      write(ctx, tagged, uri);
      if (matroska) rename(ctx, uri, path);
      backup.delete();
    } catch (Exception e) {
      write(ctx, backup, uri);
      backup.delete();
      throw e;
    } finally {
      tagged.delete();
    }
    return null;
  }

  /** Gives a repacked file the extension that matches its new contents. */
  private static void rename(Context ctx, Uri uri, String path) {
    String name = path.substring(path.lastIndexOf('/') + 1, path.lastIndexOf('.'));
    android.content.ContentValues values = new android.content.ContentValues();
    values.put(MediaStore.Audio.Media.DISPLAY_NAME, name + ".opus");
    if (ctx.getContentResolver().update(uri, values, null, null) != 1) {
      throw new IllegalStateException("Couldn't rename " + path);
    }
  }

  private static void restoreInterrupted(Context ctx) {
    File[] files = ctx.getFilesDir().listFiles((dir, name) ->
        name.startsWith("retag_") && name.endsWith(".bak"));
    if (files == null) return;
    for (File f : files) {
      try {
        long id = Long.parseLong(f.getName().substring(6, f.getName().length() - 4));
        write(ctx, f, uriFor(id));
        f.delete();
      } catch (Exception e) {
        Log.e(TAG, "Couldn't restore " + f, e);
      }
    }
  }

  private static void write(Context ctx, File from, Uri to) throws Exception {
    try (InputStream in = new FileInputStream(from);
         OutputStream out = ctx.getContentResolver().openOutputStream(to, "wt")) {
      if (out == null) throw new IllegalStateException("No output stream");
      in.transferTo(out);
    }
  }

  private static Map<Long, YtTrack> targets(Context ctx) {
    Map<Long, YtTrack> map = new LinkedHashMap<>();
    for (ImportedSongEntity e : AppDatabase.get(ctx).importedSongDao().getAll()) {
      map.put(e.localId, track(e.videoId, e.title, e.artist, e.album, e.thumbnailUrl, e.durationSeconds));
    }
    for (DownloadedSongEntity e : AppDatabase.get(ctx).downloadedSongDao().getAll()) {
      map.put(e.mediaStoreId, track(e.videoId, e.title, e.artist, e.album, e.thumbnailUrl, e.durationSeconds));
    }
    return map;
  }

  private static YtTrack track(String videoId, String title, String artist, String album,
                               String thumb, long seconds) {
    boolean placeholder = "YouTube Music".equals(album) || "Unknown Album".equals(album);
    return new YtTrack(videoId, title, artist, placeholder ? null : album, thumb, seconds, null);
  }

  private static Uri uriFor(long id) {
    return Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, String.valueOf(id));
  }

  private static String query(Context ctx, Uri uri, String column) {
    try (Cursor c = ctx.getContentResolver().query(uri, new String[]{column}, null, null, null)) {
      return c != null && c.moveToFirst() ? c.getString(0) : null;
    }
  }

  private static boolean isTaggable(String path) {
    if (path == null) return false;
    String lower = path.toLowerCase(java.util.Locale.ROOT);
    return lower.endsWith(".m4a") || lower.endsWith(".opus") || lower.endsWith(".ogg");
  }

  private static Tag readTag(String path) {
    if (!isTaggable(path)) return null;
    try {
      AudioFile file = AudioFileIO.read(new File(path));
      return file.getTag();
    } catch (Exception e) {
      return null; // fragmented MP4 and mislabelled WebM can fail to parse
    }
  }
}
