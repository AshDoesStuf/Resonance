package me.ash.resonance;

import android.annotation.SuppressLint;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.DownloadedSongEntity;
import me.ash.resonance.db.ImportedSongEntity;
import me.ash.resonance.db.LocalFileHashDao;
import me.ash.resonance.db.LocalFileHashEntity;
import me.ash.resonance.db.RemoteSongEntity;
import me.ash.resonance.song.Song;

public class MusicLoader {

  private static List<Song> cache = null;

  public static void invalidate() {
    cache = null;
  }

  /**
   * Songs to show in library lists, without duplicate or stale entries.
   * Must be called off the main thread.
   */
  public static List<Song> loadLibrary(Context context) {
    List<Song> out = new ArrayList<>();
    for (Song s : loadSongs(context)) if (!s.hidden) out.add(s);
    return out;
  }

  /** IDs of every audio file MediaStore knows about, or null if it can't be queried. */
  private static Set<Long> existingAudioIds(Context context) {
    try (Cursor c = context.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        new String[]{MediaStore.Audio.Media._ID}, null, null, null)) {
      if (c == null) return null;
      Set<Long> ids = new HashSet<>();
      while (c.moveToNext()) ids.add(c.getLong(0));
      return ids;
    }
  }

  /**
   * Must be called off the main thread.
   * Includes hidden entries, for resolving IDs stored in playlists and stats.
   */
  public static synchronized List<Song> loadSongs(Context context) {
    if (cache != null) return cache;

    List<Song> songs = new ArrayList<>();

    // which columns we want from the MediaStore table
    String[] projection = {
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.ALBUM_ID,
        MediaStore.Audio.Media.DATA,
        MediaStore.Audio.Media.DATE_ADDED
    };

    // only get actual music files, not notification sounds etc.
    String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0";

    Uri collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;

    Cursor cursor = context.getContentResolver().query(collection, projection, selection, null, MediaStore.Audio.Media.DEFAULT_SORT_ORDER);

    List<ImportedSongEntity> imported = AppDatabase.get(context).importedSongDao().getAll();
    List<DownloadedSongEntity> downloaded = AppDatabase.get(context).downloadedSongDao().getAll();

    Set<Long> fileIds = existingAudioIds(context);

    // Build a set of localIds that are already imported
    Set<Long> importedIds = new HashSet<>();
    for (ImportedSongEntity e : imported) importedIds.add(e.localId);

    // Map downloaded MediaStore IDs to their entities to prefer our metadata over MediaStore's
    java.util.Map<Long, DownloadedSongEntity> downloadedMap = new java.util.HashMap<>();
    for (DownloadedSongEntity e : downloaded) downloadedMap.put(e.mediaStoreId, e);


    // Imported songs are added from the database below, but their file paths come from MediaStore
    java.util.Map<Long, String> importedPaths = new java.util.HashMap<>();

    if (cursor != null) {
      int titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
      int durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
      int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
      int artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
      int albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
      int dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);
      int dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED);

      while (cursor.moveToNext()) {
        long id = cursor.getLong(idCol);
        if (importedIds.contains(id)) {
          importedPaths.put(id, cursor.getString(dataCol));
          continue;
        }

        String title, artist, album, duration, path;
        Uri albumArtUri;

        DownloadedSongEntity dl = downloadedMap.get(id);
        path = cursor.getString(dataCol);
        if (dl != null) {
          // Prefer metadata from our database for downloaded songs
          title = dl.title;
          artist = dl.artist;
          album = dl.album;
          duration = dl.duration;
          albumArtUri = dl.thumbnailUrl != null ? Uri.parse(dl.thumbnailUrl) : null;
        } else {
          title = cursor.getString(titleCol);
          artist = cursor.getString(artistCol);
          album = cursor.getString(albumCol);
          long durationMs = cursor.getLong(durationCol);

          // convert duration from milliseconds to m:ss
          @SuppressLint("DefaultLocale")
          String d = String.format("%d:%02d", TimeUnit.MILLISECONDS.toMinutes(durationMs), TimeUnit.MILLISECONDS.toSeconds(durationMs) % 60);
          duration = d;

          long albumId = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID));
          albumArtUri = Uri.parse("content://media/external/audio/albumart/" + albumId);
        }

        // build a content URI that MediaPlayer can play directly
        Uri uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, String.valueOf(id));

        Song s = new Song(String.valueOf(id), title, artist, album, duration, uri, albumArtUri);
        s.local = true;
        s.path = path;
        s.dateAdded = cursor.getLong(dateAddedCol);
        if (dl != null) s.videoId = dl.videoId;
        songs.add(s);
      }

      cursor.close();
    }


    for (ImportedSongEntity e : imported) {
      Uri uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, String.valueOf(e.localId));
      Uri artUri = e.thumbnailUrl != null ? Uri.parse(e.thumbnailUrl) : null;
      Song s = new Song(String.valueOf(e.localId), e.title, e.artist, e.album, e.duration, uri, artUri);
      s.videoId = e.videoId;
      s.imported = true;
      s.path = importedPaths.get(e.localId);
      // The file was deleted, or rescanned under a new ID (e.g. after its tags changed).
      s.hidden = fileIds != null && !fileIds.contains(e.localId);
      songs.add(s);
    }

    Set<String> seenIds = new HashSet<>();
    for (Song s : songs) seenIds.add(s.id);

    for (DownloadedSongEntity e : downloaded) {
      String sid = String.valueOf(e.mediaStoreId);
      if (seenIds.contains(sid)) continue; // Already added
      Uri uri = Uri.withAppendedPath(
          MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
          sid);
      Uri artUri = e.thumbnailUrl != null ? Uri.parse(e.thumbnailUrl) : null;
      Song s = new Song(sid, e.title, e.artist, e.album, e.duration, uri, artUri);
      s.videoId = e.videoId;
      s.downloaded = true;
      s.hidden = fileIds != null && !fileIds.contains(e.mediaStoreId);
      songs.add(s);
    }

    // Add remote songs (online songs in playlists)
    List<RemoteSongEntity> remote = AppDatabase.get(context).remoteSongDao().getAll();
    Set<String> videoIdsOnDevice = new HashSet<>();
    for (Song s : songs) if (!s.hidden && s.videoId != null) videoIdsOnDevice.add(s.videoId);
    for (RemoteSongEntity e : remote) {
      if (seenIds.contains(e.videoId)) continue;
      Uri uri = Uri.parse("ytmusic://" + e.videoId);
      Uri artUri = e.thumbnailUrl != null ? Uri.parse(e.thumbnailUrl) : null;
      Song s = new Song(e.videoId, e.title, e.artist, e.album, e.duration, uri, artUri);
      s.videoId = e.videoId;
      // Already on the device: don't list the streamed copy as a second song.
      s.hidden = videoIdsOnDevice.contains(e.videoId);
      songs.add(s);
    }

    // Add server songs
    List<me.ash.resonance.db.ServerSongEntity> serverSongs = AppDatabase.get(context).serverSongDao().getAll();
    java.util.Map<String, Song> songsByHash = new java.util.HashMap<>();
    LocalFileHashDao hashDao = AppDatabase.get(context).localFileHashDao();

    java.util.Map<Long, LocalFileHashEntity> hashes = new java.util.HashMap<>();
    for (LocalFileHashEntity h : hashDao.getAll()) hashes.put(h.localId, h);

    for (Song s : songs) {
      if (!s.hidden && (s.local || s.imported || s.downloaded)) {
        try {
          LocalFileHashEntity hashEntity = hashes.get(Long.parseLong(s.id));
          if (hashEntity != null) {
            s.contentHash = hashEntity.contentHash;
            songsByHash.put(s.contentHash, s);
          }
        } catch (NumberFormatException ignored) {
        }
      }
    }

    for (me.ash.resonance.db.ServerSongEntity e : serverSongs) {
      if (e.contentHash != null && songsByHash.containsKey(e.contentHash)) {
        Song s = songsByHash.get(e.contentHash);
        if (s != null) {
          s.server = true;
          s.serverId = e.serverId;
          // Ensure the local song has the hash even if it wasn't in cache (shouldn't happen if we just checked cache, but good for consistency)
          s.contentHash = e.contentHash;
          continue;
        }
      }

      if (seenIds.contains(e.serverId)) continue;
      Uri uri = Uri.parse("resonanceserver://track/" + e.serverId);

      String duration = "0:00";
      if (e.durationMs != null) {
        @SuppressLint("DefaultLocale")
        String d = String.format("%d:%02d", TimeUnit.MILLISECONDS.toMinutes(e.durationMs), TimeUnit.MILLISECONDS.toSeconds(e.durationMs) % 60);
        duration = d;
      }


      Song s = new Song(e.serverId, e.serverId, e.title, e.artist, e.album, duration, uri, null);
      s.server = true;
      s.contentHash = e.contentHash;
      songs.add(s);
    }

    hideStaleServerCopies(songs);

    cache = songs;

    // Background enrichment queueing
    me.ash.resonance.metadata.MetadataRepository.get(context).enqueueEnrichmentFor(songs);

    return songs;
  }

  /**
   * A server-only entry for a song whose file is on this device is usually an older upload of it
   * (the file changed, so it was backed up again). Hide it from library lists; nothing is deleted.
   */
  private static void hideStaleServerCopies(List<Song> songs) {
    java.util.Map<String, List<Song>> onDevice = new java.util.HashMap<>();
    for (Song s : songs) {
      if (!s.hidden && (s.local || s.imported || s.downloaded)) {
        onDevice.computeIfAbsent(titleKey(s.title), k -> new ArrayList<>()).add(s);
      }
    }
    for (Song s : songs) {
      if (!s.server || s.local || s.imported || s.downloaded) continue;
      List<Song> sameTitle = onDevice.get(titleKey(s.title));
      if (sameTitle == null) continue;
      Set<String> artists = me.ash.resonance.recommend.KnownTracks.artistKeys(s.artist);
      for (Song file : sameTitle) {
        if (artists.equals(me.ash.resonance.recommend.KnownTracks.artistKeys(file.artist))
            && Math.abs(seconds(s.duration) - seconds(file.duration)) <= 2) {
          s.hidden = true;
          break;
        }
      }
    }
  }

  private static String titleKey(String title) {
    if (title == null) return "";
    return title.toLowerCase(java.util.Locale.ROOT)
        .replaceAll("\\[[a-z0-9_-]{11}]", "")
        .replaceAll("[^\\p{L}\\p{M}\\p{N}]", "");
  }

  private static long seconds(String duration) {
    if (duration == null) return 0;
    try {
      long total = 0;
      for (String part : duration.split(":")) total = total * 60 + Long.parseLong(part.trim());
      return total;
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  public static List<String> getRecentlyAddedIds(Context context, int limit) {
    List<String> ids = new ArrayList<>();
    String[] projection = {
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.DATE_ADDED
    };
    String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0";
    String sortOrder = MediaStore.Audio.Media.DATE_ADDED + " DESC";

    try (Cursor cursor = context.getContentResolver().query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        projection, selection, null, sortOrder)) {
      if (cursor != null) {
        int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
        while (cursor.moveToNext() && ids.size() < limit) {
          ids.add(String.valueOf(cursor.getLong(idCol)));
        }
      }
    } catch (Exception ignored) {
    }
    return ids;
  }
}
