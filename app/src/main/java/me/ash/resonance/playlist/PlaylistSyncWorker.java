package me.ash.resonance.playlist;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.LocalFileHashDao;
import me.ash.resonance.db.LocalFileHashEntity;
import me.ash.resonance.db.PlaylistDao;
import me.ash.resonance.db.PlaylistEntity;
import me.ash.resonance.db.PlaylistTrackEntity;
import me.ash.resonance.db.ServerSongDao;
import me.ash.resonance.db.ServerSongEntity;
import me.ash.resonance.server.ServerRepository;

public class PlaylistSyncWorker extends Worker {
  private static final String TAG = "PlaylistSyncWorker";

  public PlaylistSyncWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
    super(context, workerParams);
  }

  public static void schedulePeriodic(Context context) {
    Constraints constraints = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build();

    PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(PlaylistSyncWorker.class, 1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build();

    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "playlist_sync_periodic",
            ExistingPeriodicWorkPolicy.KEEP,
            request
    );
  }

  public static void scheduleOneTime(Context context) {
    Constraints constraints = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build();

    OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(PlaylistSyncWorker.class)
            .setConstraints(constraints)
            .build();

    WorkManager.getInstance(context).enqueueUniqueWork(
            "playlist_sync_onetime",
            ExistingWorkPolicy.KEEP,
            request
    );
  }

  public static void forceSync(Context context) {
    java.util.concurrent.Executors.newSingleThreadExecutor().execute(() -> {
      AppDatabase.get(context).playlistDao().markAllPlaylistsDirty();
      scheduleOneTimeForce(context);
    });
  }

  public static void forceSyncPlaylist(Context context, String playlistName) {
    java.util.concurrent.Executors.newSingleThreadExecutor().execute(() -> {
      PlaylistEntity playlist = AppDatabase.get(context).playlistDao().getPlaylistByName(playlistName);
      if (playlist != null) {
        AppDatabase.get(context).playlistDao().markPlaylistDirty(playlist.id, System.currentTimeMillis());
        scheduleOneTimeForce(context);
      }
    });
  }

  private static void scheduleOneTimeForce(Context context) {
    Constraints constraints = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build();

    OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(PlaylistSyncWorker.class)
            .setConstraints(constraints)
            .build();

    WorkManager.getInstance(context).enqueueUniqueWork(
            "playlist_sync_onetime",
            ExistingWorkPolicy.REPLACE,
            request
    );
  }

  @NonNull
  @Override
  public Result doWork() {
    ServerRepository repository = ServerRepository.get(getApplicationContext());
    if (!repository.isConfigured()) return Result.success();

    AppDatabase db = AppDatabase.get(getApplicationContext());
    PlaylistDao playlistDao = db.playlistDao();
    LocalFileHashDao hashDao = db.localFileHashDao();
    ServerSongDao serverSongDao = db.serverSongDao();

    List<PlaylistEntity> dirtyPlaylists = playlistDao.getDirtyPlaylists();
    Log.d(TAG, "Found " + dirtyPlaylists.size() + " dirty playlists to sync");

    for (PlaylistEntity playlist : dirtyPlaylists) {
      try {
        syncPlaylist(playlist, playlistDao, hashDao, serverSongDao, repository);
      } catch (Exception e) {
        Log.e(TAG, "Failed to sync playlist: " + playlist.name, e);
        // Continue to next playlist
      }
    }

    return Result.success();
  }

  private void syncPlaylist(PlaylistEntity playlist, PlaylistDao dao, LocalFileHashDao hashDao, ServerSongDao serverSongDao, ServerRepository repository) throws IOException {
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    List<String> hashes = new ArrayList<>();
    int resolvedTrackCount = 0;

    for (PlaylistTrackEntity track : tracks) {
      String hash = getHashForMediaId(track.mediaId, hashDao, serverSongDao);
      if (hash != null) {
        resolvedTrackCount++;
        if (!hashes.contains(hash)) {
          hashes.add(hash);
        }
      }
    }

    if (!tracks.isEmpty() && hashes.isEmpty()) {
      Log.w(TAG, "Skipping sync for playlist " + playlist.name + ": 0 of " + tracks.size() + " tracks have hashes ready.");
      return;
    }

    Log.d(TAG, "Syncing playlist " + playlist.name + " with " + hashes.size() + " unique hashes (resolved " + resolvedTrackCount + "/" + tracks.size() + " tracks)");
    ServerRepository.PlaylistSyncResponse response = repository.syncPlaylist(playlist.clientPlaylistId, playlist.name, hashes);

    int skipped = response != null ? response.tracksSkipped : 0;
    String serverId = response != null ? response.playlistId : null;

    Log.d(TAG, "Sync result for " + playlist.name + ": serverId=" + serverId + ", skipped=" + skipped);

    boolean fullySynced = (resolvedTrackCount == tracks.size()) && (skipped == 0);
    dao.updateSyncStatus(playlist.id, !fullySynced, serverId);
  }

  private String getHashForMediaId(String mediaId, LocalFileHashDao hashDao, ServerSongDao serverSongDao) {
    if (mediaId == null) return null;

    // 0. Direct SHA-256 content hash
    if (mediaId.length() == 64 && mediaId.matches("[a-fA-F0-9]{64}")) {
      return mediaId;
    }

    // 1. Try local MediaStore ID
    try {
      long localId = Long.parseLong(mediaId);
      LocalFileHashEntity localHash = hashDao.get(localId);
      if (localHash != null) return localHash.contentHash;
    } catch (NumberFormatException ignored) {
    }

    // 2. Try Server ID
    ServerSongEntity serverSong = serverSongDao.getByServerId(mediaId);
    if (serverSong != null) return serverSong.contentHash;

    return null;
  }
}
