package me.ash.resonance.settings;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.media3.session.MediaController;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.Data;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import me.ash.resonance.MiniPlayerManager;
import me.ash.resonance.R;
import me.ash.resonance.remote.RemoteControlService;
import me.ash.resonance.ui.PlayerPosition;
import me.ash.resonance.util.MiniPlayerPositionManager;
import me.ash.resonance.util.NetworkUtils;
import me.ash.resonance.util.PlaybackSettingsManager;
import me.ash.resonance.yt.OuterTuneImportWorker;

public class SettingsActivity extends AppCompatActivity {

  // ── Import UI refs ────────────────────────────────────────────────────────
  private View cardImport;
  private TextView tvImportStatus;
  private ProgressBar pbImport;
  private TextView tvImportProgress;
  private View btnImport;
  private RadioGroup togglePlayerPosition;
  private TextView tvPositionHint;
  private RadioGroup toggleGlassStyle;
  private TextView tvGlassStyleHint;
  private boolean importRunning = false;

  // ── Import results list ───────────────────────────────────────────────────
  private RecyclerView rvImportResults;
  private ImportResultsAdapter importAdapter;
  private MiniPlayerManager miniPlayerManager;
  private MediaController controller;

  private SeekBar sbCrossfade;
  private TextView tvCrossfadeHint;

  private EditText etServerUrl, etServerUsername, etServerPassword;
  private View btnServerConnect, btnServerSync;
  private TextView tvServerStatus;

  private ActivityResultLauncher<Intent> exportPlaylistsLauncher;
  private ActivityResultLauncher<Intent> importPlaylistsLauncher;

  private final java.util.ArrayDeque<java.util.List<android.net.Uri>> retagBatches =
      new java.util.ArrayDeque<>();
  private ActivityResultLauncher<androidx.activity.result.IntentSenderRequest> retagPermissionLauncher;

  private void bindRetagButton() {
    retagPermissionLauncher = registerForActivityResult(
        new androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult(),
        result -> {
          if (result.getResultCode() != RESULT_OK) {
            retagBatches.clear();
            return;
          }
          requestNextRetagBatch();
        });

    findViewById(R.id.btnRetagFiles).setOnClickListener(v -> new Thread(() -> {
      java.util.List<android.net.Uri> uris = me.ash.resonance.yt.LibraryRetagger.targetUris(this);
      runOnUiThread(() -> {
        if (uris.isEmpty()) {
          android.widget.Toast.makeText(this, "No songs to tag", android.widget.Toast.LENGTH_SHORT).show();
          return;
        }
        retagBatches.clear();
        // Android caps one write request at 2000 files
        for (int i = 0; i < uris.size(); i += 2000) {
          retagBatches.add(uris.subList(i, Math.min(i + 2000, uris.size())));
        }
        requestNextRetagBatch();
      });
    }).start());
  }

  private void requestNextRetagBatch() {
    java.util.List<android.net.Uri> batch = retagBatches.poll();
    if (batch == null) {
      me.ash.resonance.yt.LibraryRetagger.enqueue(this);
      android.widget.Toast.makeText(this, "Tagging started, see notification", android.widget.Toast.LENGTH_LONG).show();
      return;
    }
    android.app.PendingIntent request =
        android.provider.MediaStore.createWriteRequest(getContentResolver(), batch);
    retagPermissionLauncher.launch(
        new androidx.activity.result.IntentSenderRequest.Builder(request.getIntentSender()).build());
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_settings);

    // Back button
    ImageButton btnBack = findViewById(R.id.btnSettingsBack);
    btnBack.setOnClickListener(v -> finish());

    etServerUrl = findViewById(R.id.etServerUrl);
    etServerUsername = findViewById(R.id.etServerUsername);
    etServerPassword = findViewById(R.id.etServerPassword);
    btnServerConnect = findViewById(R.id.btnServerConnect);
    btnServerSync = findViewById(R.id.btnServerSync);
    tvServerStatus = findViewById(R.id.tvServerStatus);

    miniPlayerManager = new MiniPlayerManager(this);
    ((me.ash.resonance.ResonanceApp) getApplication()).getSharedController(ctrl -> {
      controller = ctrl;
      miniPlayerManager.init(controller);
    });

    bindImportCard();
    bindThemeRow();
    bindPositionCard();
    bindRemoteControlCard();
    bindPlaybackCard();
    bindServerCard();
    bindStorageCard();
    bindBackupCard();
    bindRetagButton();
  }

  private void bindBackupCard() {
    exportPlaylistsLauncher = registerForActivityResult(
        new ActivityResultContracts.StartActivityForResult(),
        result -> {
          if (result.getResultCode() == RESULT_OK && result.getData() != null) {
            android.net.Uri uri = result.getData().getData();
            if (uri != null) {
              doExportPlaylists(uri);
            }
          }
        }
    );

    importPlaylistsLauncher = registerForActivityResult(
        new ActivityResultContracts.StartActivityForResult(),
        result -> {
          if (result.getResultCode() == RESULT_OK && result.getData() != null) {
            android.net.Uri uri = result.getData().getData();
            if (uri != null) {
              doImportPlaylists(uri);
            }
          }
        }
    );

    findViewById(R.id.btnExportPlaylists).setOnClickListener(v -> {
      Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
      intent.addCategory(Intent.CATEGORY_OPENABLE);
      intent.setType("application/json");
      intent.putExtra(Intent.EXTRA_TITLE, "resonance_playlists_backup.json");
      exportPlaylistsLauncher.launch(intent);
    });

    findViewById(R.id.btnImportPlaylists).setOnClickListener(v -> {
      Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
      intent.addCategory(Intent.CATEGORY_OPENABLE);
      intent.setType("application/json");
      importPlaylistsLauncher.launch(intent);
    });

    findViewById(R.id.btnForceSyncPlaylists).setOnClickListener(v -> {
      me.ash.resonance.playlist.PlaylistSyncWorker.forceSync(this);
      android.widget.Toast.makeText(this, "Force syncing playlists...", android.widget.Toast.LENGTH_SHORT).show();
    });
  }

  private void showRestoreFromServerDialog() {
    android.widget.Toast.makeText(this, "Checking server...", android.widget.Toast.LENGTH_SHORT).show();
    new Thread(() -> {
      try {
        java.util.List<me.ash.resonance.server.ServerRepository.RemotePlaylist> missing =
            me.ash.resonance.playlist.PlaylistRestorer.findMissing(this);

        runOnUiThread(() -> {
          if (missing.isEmpty()) {
            android.widget.Toast.makeText(this, "Nothing to restore", android.widget.Toast.LENGTH_SHORT).show();
            return;
          }
          String[] labels = new String[missing.size()];
          boolean[] checked = new boolean[missing.size()];
          for (int i = 0; i < labels.length; i++) {
            labels[i] = missing.get(i).name + " (" + missing.get(i).trackCount + ")";
            checked[i] = true;
          }
          new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
              .setTitle("Restore from server")
              .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
              .setPositiveButton("Restore", (d, w) -> restoreSelected(missing, checked))
              .setNegativeButton("Cancel", null)
              .show();
        });
      } catch (Exception e) {
        runOnUiThread(() -> android.widget.Toast.makeText(this,
            "Couldn't reach server: " + e.getMessage(), android.widget.Toast.LENGTH_SHORT).show());
      }
    }).start();
  }

  private void restoreSelected(
      java.util.List<me.ash.resonance.server.ServerRepository.RemotePlaylist> missing,
      boolean[] checked) {
    new Thread(() -> {
      int done = 0;
      for (int i = 0; i < missing.size(); i++) {
        if (!checked[i]) continue;
        try {
          me.ash.resonance.playlist.PlaylistRestorer.restore(this, missing.get(i));
          done++;
        } catch (Exception ignored) {
        }
      }
      final int count = done;
      runOnUiThread(() -> android.widget.Toast.makeText(this,
          "Restored " + count + " playlist(s)", android.widget.Toast.LENGTH_SHORT).show());
    }).start();
  }

  private void doExportPlaylists(android.net.Uri uri) {
    new Thread(() -> {
      try {
        me.ash.resonance.playlist.PlaylistManager pm = me.ash.resonance.playlist.PlaylistManager.get(this);
        org.json.JSONObject backup = new org.json.JSONObject();
        backup.put("version", 1);

        org.json.JSONObject playlists = new org.json.JSONObject();
        for (java.util.Map.Entry<String, java.util.List<String>> e : pm.getAllPlaylists().entrySet()) {
          playlists.put(e.getKey(), new org.json.JSONArray(e.getValue()));
        }
        backup.put("playlists", playlists);
        backup.put("favourites", new org.json.JSONArray(pm.getFavouriteIds()));

        try (android.os.ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "w");
             java.io.FileOutputStream fos = new java.io.FileOutputStream(pfd.getFileDescriptor())) {
          fos.write(backup.toString(2).getBytes());
          runOnUiThread(() -> android.widget.Toast.makeText(this, "Playlists exported", android.widget.Toast.LENGTH_SHORT).show());
        }
      } catch (Exception e) {
        runOnUiThread(() -> android.widget.Toast.makeText(this, "Export failed: " + e.getMessage(), android.widget.Toast.LENGTH_SHORT).show());
      }
    }).start();
  }

  private void doImportPlaylists(android.net.Uri uri) {
    new Thread(() -> {
      try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
        if (is == null) return;
        java.util.Scanner s = new java.util.Scanner(is).useDelimiter("\\A");
        String json = s.hasNext() ? s.next() : "";
        org.json.JSONObject backup = new org.json.JSONObject(json);

        me.ash.resonance.playlist.PlaylistManager pm = me.ash.resonance.playlist.PlaylistManager.get(this);

        if (backup.has("playlists")) {
          org.json.JSONObject playlists = backup.getJSONObject("playlists");
          java.util.Iterator<String> keys = playlists.keys();
          while (keys.hasNext()) {
            String name = keys.next();
            org.json.JSONArray arr = playlists.getJSONArray(name);
            java.util.List<String> ids = new java.util.ArrayList<>();
            for (int i = 0; i < arr.length(); i++) ids.add(arr.getString(i));

            // Merge or replace? Let's append to existing or create new
            for (String id : ids) pm.addToPlaylist(name, id);
          }
        }

        if (backup.has("favourites")) {
          org.json.JSONArray favs = backup.getJSONArray("favourites");
          for (int i = 0; i < favs.length(); i++) {
            String id = favs.getString(i);
            if (!pm.isFavourite(id)) pm.toggleFavourite(id);
          }
        }

        runOnUiThread(() -> {
          android.widget.Toast.makeText(this, "Playlists imported and merged", android.widget.Toast.LENGTH_SHORT).show();
          me.ash.resonance.MusicLoader.invalidate();
          Intent intent = new Intent(me.ash.resonance.MusicLibraryEvent.ACTION_LIBRARY_CHANGED);
          androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this).sendBroadcast(intent);
        });
      } catch (Exception e) {
        runOnUiThread(() -> android.widget.Toast.makeText(this, "Import failed: " + e.getMessage(), android.widget.Toast.LENGTH_SHORT).show());
      }
    }).start();
  }

  private void updateCacheSize() {
    TextView tvArtworkCacheStatus = findViewById(R.id.tvArtworkCacheStatus);
    TextView tvStreamCacheStatus = findViewById(R.id.tvStreamCacheStatus);
    TextView tvAllCacheStatus = findViewById(R.id.tvAllCacheStatus);
    new Thread(() -> {
      long glideSize = 0;
      java.io.File glideCacheDir = new java.io.File(getCacheDir(), "image_manager_disk_cache");
      if (glideCacheDir.exists()) {
        glideSize = getDirSize(glideCacheDir);
      }

      long exoSize = 0;
      java.io.File exoCacheDir = new java.io.File(getCacheDir(), "exoplayer");
      if (exoCacheDir.exists()) {
        exoSize = getDirSize(exoCacheDir);
      }

      long dbSize = 0;
      java.io.File dbFile = getDatabasePath("resonance.db");
      if (dbFile.exists()) {
        dbSize = dbFile.length();
        java.io.File walFile = new java.io.File(dbFile.getPath() + "-wal");
        if (walFile.exists()) dbSize += walFile.length();
        java.io.File shmFile = new java.io.File(dbFile.getPath() + "-shm");
        if (shmFile.exists()) dbSize += shmFile.length();
      }

      final String glideSizeStr = android.text.format.Formatter.formatFileSize(this, glideSize);
      final String exoSizeStr = android.text.format.Formatter.formatFileSize(this, exoSize);
      final String totalSizeStr = android.text.format.Formatter.formatFileSize(this, glideSize + exoSize + dbSize);

      runOnUiThread(() -> {
        tvArtworkCacheStatus.setText("Clear cached album art imagery (" + glideSizeStr + ")");
        tvStreamCacheStatus.setText("Clear cached audio streams (" + exoSizeStr + ")");
        tvAllCacheStatus.setText("Clear all cache and databases (" + totalSizeStr + ")");
      });
    }).start();
  }

  private long getDirSize(java.io.File dir) {
    long size = 0;
    java.io.File[] files = dir.listFiles();
    if (files != null) {
      for (java.io.File f : files) {
        if (f.isDirectory()) size += getDirSize(f);
        else size += f.length();
      }
    }
    return size;
  }

  @OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
  private void bindStorageCard() {
    TextView btnClearArtworkCache = findViewById(R.id.btnClearArtworkCache);
    TextView btnClearServerSongs = findViewById(R.id.btnClearServerSongs);
    TextView btnClearStreamCache = findViewById(R.id.btnClearStreamCache);
    TextView btnClearAllCache = findViewById(R.id.btnClearAllCache);

    updateCacheSize();

    btnClearArtworkCache.setOnClickListener(v -> {
      com.bumptech.glide.Glide.get(this).clearMemory();
      me.ash.resonance.util.ArtworkCache.getInstance().setArtwork(null, null);
      new Thread(() -> {
        com.bumptech.glide.Glide.get(this).clearDiskCache();
        runOnUiThread(() -> {
          android.widget.Toast.makeText(this, "Artwork cache cleared", android.widget.Toast.LENGTH_SHORT).show();
          updateCacheSize();
        });
      }).start();
    });

    btnClearStreamCache.setOnClickListener(v -> {
      new Thread(() -> {
        me.ash.resonance.yt.YtMusicService.clearPlayerCache(this);
        runOnUiThread(() -> {
          android.widget.Toast.makeText(this, "Stream cache cleared", android.widget.Toast.LENGTH_SHORT).show();
          updateCacheSize();
        });
      }).start();
    });

    btnClearServerSongs.setOnClickListener(v -> {
      new Thread(() -> {
        me.ash.resonance.db.AppDatabase.get(this).serverSongDao().deleteAll();
        runOnUiThread(() -> {
          android.widget.Toast.makeText(this, "Server songs cleared", android.widget.Toast.LENGTH_SHORT).show();
          updateCacheSize();
          me.ash.resonance.MusicLoader.invalidate();
          Intent intent = new Intent(me.ash.resonance.MusicLibraryEvent.ACTION_LIBRARY_CHANGED);
          androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this).sendBroadcast(intent);
        });
      }).start();
    });

    btnClearAllCache.setOnClickListener(v -> {
      com.bumptech.glide.Glide.get(this).clearMemory();
      me.ash.resonance.util.ArtworkCache.getInstance().setArtwork(null, null);
      new Thread(() -> {
        com.bumptech.glide.Glide.get(this).clearDiskCache();
        me.ash.resonance.yt.YtMusicService.clearPlayerCache(this);
        me.ash.resonance.db.AppDatabase.get(this).serverSongDao().deleteAll();
        me.ash.resonance.db.AppDatabase.get(this).remoteSongDao().deleteAll();
        me.ash.resonance.db.AppDatabase.get(this).songMetadataDao().deleteAll();
        me.ash.resonance.db.AppDatabase.get(this).localFileHashDao().deleteAll();
        runOnUiThread(() -> {
          android.widget.Toast.makeText(this, "All caches and metadata cleared", android.widget.Toast.LENGTH_SHORT).show();
          updateCacheSize();
          me.ash.resonance.MusicLoader.invalidate();
          Intent intent = new Intent(me.ash.resonance.MusicLibraryEvent.ACTION_LIBRARY_CHANGED);
          androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this).sendBroadcast(intent);
        });
      }).start();
    });

    TextView btnRepairMetadata = findViewById(R.id.btnRepairMetadata);
    btnRepairMetadata.setOnClickListener(v -> {
      android.widget.Toast.makeText(this, "Starting deep library repair...", android.widget.Toast.LENGTH_SHORT).show();
      new Thread(() -> {
        me.ash.resonance.db.AppDatabase db = me.ash.resonance.db.AppDatabase.get(this);

        // 1. Gather all videoIds that need checking/repair
        java.util.Set<String> allVids = new java.util.HashSet<>();

        // From database tables
        for (me.ash.resonance.db.RemoteSongEntity s : db.remoteSongDao().getAll())
          allVids.add(s.videoId);
        for (me.ash.resonance.db.DownloadedSongEntity s : db.downloadedSongDao().getAll())
          allVids.add(s.videoId);
        for (me.ash.resonance.db.ImportedSongEntity s : db.importedSongDao().getAll())
          allVids.add(s.videoId);

        // From Playlists
        try {
          me.ash.resonance.playlist.PlaylistManager pm = me.ash.resonance.playlist.PlaylistManager.get(this);
          allVids.addAll(pm.getFavouriteIds());
          for (java.util.List<String> pids : pm.getAllPlaylists().values()) allVids.addAll(pids);
        } catch (Exception ignored) {
        }

        // From Disk (OuterTune candidates)
        try {
          for (me.ash.resonance.yt.OuterTuneImporter.ImportedSong s : me.ash.resonance.yt.OuterTuneImporter.findCandidates(this)) {
            allVids.add(s.videoId);
          }
        } catch (Exception ignored) {
        }

        // Filter out non-videoId IDs (local MediaStore integers)
        allVids.removeIf(id -> id == null || id.isEmpty() || id.matches("\\d+"));

        // 2. Load caches
        me.ash.resonance.playback.PlaybackSessionStore sessionStore = new me.ash.resonance.playback.PlaybackSessionStore();
        me.ash.resonance.playback.PlaybackSessionStore.Session session = sessionStore.load(this);
        java.util.Map<String, androidx.media3.common.MediaItem> sessionCache = new java.util.HashMap<>();
        if (session != null && session.items() != null) {
          for (androidx.media3.common.MediaItem item : session.items()) {
            if (item.mediaId != null) sessionCache.put(item.mediaId, item);
          }
        }

        // 3. Perform Repair
        int repairedCount = 0;
        for (String vid : allVids) {
          // Check if we already have GOOD metadata in ANY table
          me.ash.resonance.db.RemoteSongEntity r = db.remoteSongDao().getByVideoId(vid);
          me.ash.resonance.db.DownloadedSongEntity d = db.downloadedSongDao().getByVideoId(vid);
          me.ash.resonance.db.ImportedSongEntity i = db.importedSongDao().getByVideoId(vid);

          String bestTitle = null, bestArtist = null, bestAlbum = null, bestThumb = null;
          long bestDuration = 0;

          // Priority 1: Pick from existing tables if NOT broken
          if (r != null && !isMetadataBroken(r.title, r.artist)) {
            bestTitle = r.title;
            bestArtist = r.artist;
            bestAlbum = r.album;
            bestThumb = r.thumbnailUrl;
            bestDuration = r.durationSeconds;
          } else if (d != null && !isMetadataBroken(d.title, d.artist)) {
            bestTitle = d.title;
            bestArtist = d.artist;
            bestAlbum = d.album;
            bestThumb = d.thumbnailUrl;
            bestDuration = d.durationSeconds;
          } else if (i != null && !isMetadataBroken(i.title, i.artist)) {
            bestTitle = i.title;
            bestArtist = i.artist;
            bestAlbum = i.album;
            bestThumb = i.thumbnailUrl;
            bestDuration = i.durationSeconds;
          }

          // Priority 2: Session Cache
          if (isMetadataBroken(bestTitle, bestArtist) && sessionCache.containsKey(vid)) {
            androidx.media3.common.MediaItem item = sessionCache.get(vid);
            bestTitle = item.mediaMetadata.title != null ? item.mediaMetadata.title.toString() : null;
            bestArtist = item.mediaMetadata.artist != null ? item.mediaMetadata.artist.toString() : null;
            bestAlbum = item.mediaMetadata.albumTitle != null ? item.mediaMetadata.albumTitle.toString() : null;
            bestThumb = item.mediaMetadata.artworkUri != null ? item.mediaMetadata.artworkUri.toString() : null;
          }

          // Priority 3: YouTube Network Fallback
          if (isMetadataBroken(bestTitle, bestArtist)) {
            try {
              me.ash.resonance.yt.YtTrack track = me.ash.resonance.yt.YtMusicService.get().fetchTrackBlocking(vid);
              if (track != null) {
                bestTitle = track.title;
                bestArtist = track.artist;
                bestAlbum = track.albumName;
                bestThumb = track.thumbnailUrl;
                bestDuration = track.durationSeconds;
                Thread.sleep(100);
              }
            } catch (Exception ignored) {
            }
          }

          if (!isMetadataBroken(bestTitle, bestArtist)) {
            repairedCount++;
            // Sync to Remote
            if (r == null) r = new me.ash.resonance.db.RemoteSongEntity();
            r.videoId = vid;
            r.title = bestTitle;
            r.artist = bestArtist;
            r.album = bestAlbum != null ? bestAlbum : "YouTube Music";
            r.thumbnailUrl = bestThumb;
            r.durationSeconds = bestDuration;
            r.duration = String.format("%d:%02d", bestDuration / 60, bestDuration % 60);
            db.remoteSongDao().insert(r);

            // Sync to Downloaded if exists
            if (d != null) {
              d.title = bestTitle;
              d.artist = bestArtist;
              d.album = r.album;
              d.thumbnailUrl = bestThumb;
              d.durationSeconds = bestDuration;
              d.duration = r.duration;
              db.downloadedSongDao().insert(d);
            }

            // Sync to Imported if exists
            if (i != null) {
              i.title = bestTitle;
              i.artist = bestArtist;
              i.album = r.album;
              i.thumbnailUrl = bestThumb;
              i.durationSeconds = bestDuration;
              i.duration = r.duration;
              db.importedSongDao().insert(i);
            }
          }
        }

        // 4. Reset Enriched Metadata
        java.util.List<me.ash.resonance.db.SongMetadataEntity> metadata = db.songMetadataDao().getAll();
        for (me.ash.resonance.db.SongMetadataEntity m : metadata) {
          m.status = "PENDING";
          m.retryCount = 0;
          db.songMetadataDao().update(m);
        }
        me.ash.resonance.metadata.MetadataRepository.get(this).scheduleEnrichment();

        final int finalRepaired = repairedCount;
        runOnUiThread(() -> {
          android.widget.Toast.makeText(this, "Repaired " + finalRepaired + " entries. Library updated.", android.widget.Toast.LENGTH_LONG).show();
          me.ash.resonance.MusicLoader.invalidate();
          Intent intent = new Intent(me.ash.resonance.MusicLibraryEvent.ACTION_LIBRARY_CHANGED);
          androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this).sendBroadcast(intent);
        });
      }).start();
    });
  }

  private void ensureRemoteEntry(String videoId,
                                 androidx.media3.common.MediaMetadata metadata,
                                 me.ash.resonance.db.AppDatabase db,
                                 java.util.Map<String, me.ash.resonance.db.RemoteSongEntity> remoteMap) {
    boolean exists = db.remoteSongDao().getByVideoId(videoId) != null
        || db.importedSongDao().countByVideoId(videoId) > 0
        || db.downloadedSongDao().getByVideoId(videoId) != null;

    if (!exists) {
      me.ash.resonance.db.RemoteSongEntity s = new me.ash.resonance.db.RemoteSongEntity();
      s.videoId = videoId;
      s.title = metadata.title != null ? metadata.title.toString() : "Unknown Title";
      s.artist = metadata.artist != null ? metadata.artist.toString() : "Unknown Artist";
      s.album = metadata.albumTitle != null ? metadata.albumTitle.toString() : "YouTube Music";
      s.thumbnailUrl = metadata.artworkUri != null ? metadata.artworkUri.toString() : null;
      s.duration = "0:00";
      s.durationSeconds = 0;
      db.remoteSongDao().insert(s);
      remoteMap.put(videoId, s);
    }
  }

  private boolean isMetadataBroken(String title, String artist) {
    if (title == null || title.isEmpty() || title.equalsIgnoreCase("Unknown Title") || title.equalsIgnoreCase("Unknown"))
      return true;
    return artist == null || artist.isEmpty() || artist.equalsIgnoreCase("Unknown Artist") || artist.equalsIgnoreCase("Unknown");
  }

  private void bindServerCard() {
    me.ash.resonance.server.ServerAuthStorage storage = new me.ash.resonance.server.ServerAuthStorage(this);
    me.ash.resonance.server.ServerRepository repository = me.ash.resonance.server.ServerRepository.get(this);

    if (storage.isConfigured()) {
      etServerUrl.setText(storage.getBaseUrl());
      btnServerSync.setVisibility(View.VISIBLE);
      View btnRestore = findViewById(R.id.btnRestoreFromServer);
      btnRestore.setVisibility(View.VISIBLE);
      btnRestore.setOnClickListener(v -> showRestoreFromServerDialog());

      tvServerStatus.setVisibility(View.VISIBLE);
      tvServerStatus.setText("Connected");
    }

    repository.getSyncStatus().observe(this, status -> {
      if (status != null) tvServerStatus.setText(status);
    });

    WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData("local_music_backup").observe(this, workInfos -> {
      if (workInfos != null && !workInfos.isEmpty()) {
        WorkInfo workInfo = workInfos.get(0);
        if (workInfo.getState() == WorkInfo.State.RUNNING) {
          Data progress = workInfo.getProgress();
          String status = progress.getString("status");
          if (status != null) {
            tvServerStatus.setText(status);
          }
        } else if (workInfo.getState() == WorkInfo.State.ENQUEUED) {
          tvServerStatus.setText("Backup enqueued (waiting for network/idle)...");
        } else if (workInfo.getState() == WorkInfo.State.SUCCEEDED) {
          tvServerStatus.setText("Sync & Backup complete");
        } else if (workInfo.getState() == WorkInfo.State.FAILED) {
          tvServerStatus.setText("Backup failed");
        } else if (workInfo.getState() == WorkInfo.State.BLOCKED) {
          tvServerStatus.setText("Backup blocked by other tasks...");
        }
      }
    });

    btnServerConnect.setOnClickListener(v -> {
      String url = etServerUrl.getText().toString().trim();
      String user = etServerUsername.getText().toString().trim();
      String pass = etServerPassword.getText().toString().trim();

      if (url.isEmpty() || user.isEmpty() || pass.isEmpty()) return;

      tvServerStatus.setVisibility(View.VISIBLE);
      tvServerStatus.setText("Connecting...");

      repository.login(url, user, pass, new me.ash.resonance.server.ServerRepository.AuthCallback() {
        @Override
        public void onSuccess() {
          runOnUiThread(() -> {
            tvServerStatus.setText("Connected & Logged in");
            btnServerSync.setVisibility(View.VISIBLE);
            repository.sync();
          });
        }

        @Override
        public void onError(Exception e) {
          runOnUiThread(() -> {
            tvServerStatus.setText("Error: " + e.getMessage());
          });
        }
      });
    });

    btnServerSync.setOnClickListener(v -> {
      repository.sync();
      me.ash.resonance.playlist.PlaylistSyncWorker.forceSync(this);
    });
  }

  private void bindPlaybackCard() {
    sbCrossfade = findViewById(R.id.sbCrossfade);
    tvCrossfadeHint = findViewById(R.id.tvCrossfadeHint);

    int current = PlaybackSettingsManager.get(this).getCrossfadeDuration();
    sbCrossfade.setProgress(current);
    updateCrossfadeHint(current);

    sbCrossfade.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override
      public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
        updateCrossfadeHint(progress);
      }

      @Override
      public void onStartTrackingTouch(SeekBar seekBar) {
      }

      @Override
      public void onStopTrackingTouch(SeekBar seekBar) {
        PlaybackSettingsManager.get(SettingsActivity.this).setCrossfadeDuration(seekBar.getProgress());
      }
    });
  }

  private void updateCrossfadeHint(int seconds) {
    if (seconds == 0) {
      tvCrossfadeHint.setText("Off");
    } else {
      tvCrossfadeHint.setText(seconds + " seconds");
    }
  }


  @Override
  protected void onDestroy() {
    super.onDestroy();
    if (miniPlayerManager != null) {
      miniPlayerManager.detach();
    }
  }

  private void bindRemoteControlCard() {
    SwitchCompat switchRemote = findViewById(R.id.switchRemoteControl);
    TextView tvStatus = findViewById(R.id.tvRemoteStatus);

    boolean isRunning = isServiceRunning(RemoteControlService.class);
    switchRemote.setChecked(isRunning);
    updateRemoteStatus(tvStatus, isRunning);

    switchRemote.setOnCheckedChangeListener((buttonView, isChecked) -> {
      Intent intent = new Intent(this, RemoteControlService.class);
      if (isChecked) {
        startForegroundService(intent);
      } else {
        stopService(intent);
      }
      updateRemoteStatus(tvStatus, isChecked);
    });
  }

  private void updateRemoteStatus(TextView tvStatus, boolean isRunning) {
    if (isRunning) {
      String ip = NetworkUtils.getLocalIpAddress();
      tvStatus.setText("Running at " + ip + ":8080");
    } else {
      tvStatus.setText("Not running");
    }
  }

  private boolean isServiceRunning(Class<?> serviceClass) {
    ActivityManager manager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
    for (ActivityManager.RunningServiceInfo service : manager.getRunningServices(Integer.MAX_VALUE)) {
      if (serviceClass.getName().equals(service.service.getClassName())) {
        return true;
      }
    }
    return false;
  }

  private void bindThemeRow() {
    final me.ash.resonance.theme.ThemeManager tm = me.ash.resonance.theme.ThemeManager.get();
    final TextView hint = findViewById(R.id.tvThemeHint);
    hint.setText(tm.getCurrent().label);

    final java.util.List<me.ash.resonance.theme.ThemeOption> options = new java.util.ArrayList<>();
    for (me.ash.resonance.theme.ThemeOption o : me.ash.resonance.theme.ThemeOption.values()) {
      if (o.dynamic && !me.ash.resonance.theme.ThemeManager.dynamicAvailable()) continue;
      options.add(o);
    }
    final String[] labels = new String[options.size()];
    for (int i = 0; i < labels.length; i++) labels[i] = options.get(i).label;

    findViewById(R.id.rowTheme).setOnClickListener(v ->
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Theme")
            .setSingleChoiceItems(labels, options.indexOf(tm.getCurrent()), (d, which) -> {
              d.dismiss();
              tm.setTheme(options.get(which));
            })
            .show());
  }

  private void bindPositionCard() {
    togglePlayerPosition = findViewById(R.id.togglePlayerPosition);
    tvPositionHint = findViewById(R.id.tvPositionHint);

    PlayerPosition current = MiniPlayerPositionManager.get(this).currentPosition();
    togglePlayerPosition.check(
        current == PlayerPosition.DOCKED
            ? R.id.btnPositionDocked
            : R.id.btnPositionFloating
    );
    tvPositionHint.setText(current == PlayerPosition.DOCKED ? "Docked" : "Floating");

    togglePlayerPosition.setOnCheckedChangeListener((group, checkedId) -> {
      PlayerPosition chosen = (checkedId == R.id.btnPositionDocked)
          ? PlayerPosition.DOCKED
          : PlayerPosition.FLOATING;
      tvPositionHint.setText(chosen == PlayerPosition.DOCKED ? "Docked" : "Floating");
      MiniPlayerPositionManager.get(this).setPosition(chosen);
    });

  }

  // ── Import card wiring ────────────────────────────────────────────────────

  private void bindImportCard() {
    cardImport = findViewById(R.id.cardImport);
    tvImportStatus = findViewById(R.id.tvImportStatus);
    pbImport = findViewById(R.id.pbImport);
    tvImportProgress = findViewById(R.id.tvImportProgress);
    btnImport = findViewById(R.id.btnImportOuterTune);
    rvImportResults = findViewById(R.id.rvImportResults);

    importAdapter = new ImportResultsAdapter();
    rvImportResults.setLayoutManager(new LinearLayoutManager(this));
    rvImportResults.setAdapter(importAdapter);
    rvImportResults.setNestedScrollingEnabled(false);

    btnImport.setOnClickListener(v -> {
      if (!importRunning) startImport();
    });

    observeImportWork();
  }

  private void observeImportWork() {
    WorkManager.getInstance(this)
        .getWorkInfosByTagLiveData("OuterTuneImport")
        .observe(this, workInfos -> {
          if (workInfos == null || workInfos.isEmpty()) return;

          // Find the most relevant work info (the one that is running or was last completed)
          WorkInfo workInfo = workInfos.stream()
              .filter(w -> w.getState() == WorkInfo.State.RUNNING)
              .findFirst()
              .orElse(workInfos.get(workInfos.size() - 1));

          updateImportUI(workInfo);
        });
  }

  @SuppressLint("SetTextI18n")
  private void updateImportUI(WorkInfo workInfo) {
    WorkInfo.State state = workInfo.getState();
    Data progressData = workInfo.getProgress();

    if (state == WorkInfo.State.RUNNING) {
      importRunning = true;
      btnImport.setEnabled(false);
      pbImport.setVisibility(View.VISIBLE);
      tvImportProgress.setVisibility(View.VISIBLE);
      rvImportResults.setVisibility(View.GONE);

      int done = progressData.getInt(OuterTuneImportWorker.KEY_PROGRESS, 0);
      int total = progressData.getInt(OuterTuneImportWorker.KEY_TOTAL, 0);
      String title = progressData.getString(OuterTuneImportWorker.KEY_TRACK_TITLE);

      if (total > 0) {
        pbImport.setMax(total);
        pbImport.setProgress(done);
        tvImportProgress.setText(done + " / " + total);
        tvImportStatus.setText("Fetching: " + (title != null ? title : "..."));
      } else {
        pbImport.setIndeterminate(true);
        tvImportProgress.setText("Scanning…");
        tvImportStatus.setText("Looking for OuterTune files on your device…");
      }
    } else if (state.isFinished()) {
      importRunning = false;
      btnImport.setEnabled(true);
      pbImport.setVisibility(View.GONE);
      tvImportProgress.setVisibility(View.GONE);

      if (state == WorkInfo.State.SUCCEEDED) {
        tvImportStatus.setText("Import complete. Check your library.");
      } else if (state == WorkInfo.State.FAILED) {
        tvImportStatus.setText("Import failed. Try again.");
      }
    }
  }

  private void startImport() {
    OuterTuneImportWorker.enqueue(this);
  }
}
