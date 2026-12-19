package me.ash.resonance.playlist;

import static me.ash.resonance.util.Utils.buildYtItem;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.media3.common.MediaItem;
import androidx.media3.session.MediaController;

import java.util.ArrayList;
import java.util.List;

import me.ash.resonance.MusicLibraryEvent;
import me.ash.resonance.ResonanceApp;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.RemoteSongEntity;
import me.ash.resonance.queue.QueueManager;
import me.ash.resonance.yt.YtDownloadManager;
import me.ash.resonance.yt.YtTrack;

/**
 * Actions available on a YouTube track in the suggestions sheet: preview, queue, add to this
 * playlist, download. Kept out of the sheet itself so the sheet only deals with UI state.
 */
final class SuggestionActions {

  private static final Handler MAIN = new Handler(Looper.getMainLooper());

  private SuggestionActions() {
  }

  static void toast(Context ctx, String message) {
    MAIN.post(() -> Toast.makeText(ctx.getApplicationContext(), message, Toast.LENGTH_SHORT).show());
  }

  // ── Playback ──────────────────────────────────────────────────────────────

  private static void withController(Context ctx, WithController action) {
    ((ResonanceApp) ctx.getApplicationContext()).getSharedController(action::run);
  }

  /**
   * Plays just this track, with no radio, so a suggestion can be auditioned.
   */
  static void preview(Context ctx, YtTrack track) {
    withController(ctx, controller -> {
      List<MediaItem> single = new ArrayList<>();
      single.add(buildYtItem(track));
      QueueManager.get().setActiveRadio(null);
      QueueManager.get().setQueue(controller, single, 0);
    });
  }

  static void playNext(Context ctx, YtTrack track) {
    withController(ctx, controller -> {
      QueueManager.get().playNext(controller, buildYtItem(track));
      QueueManager.get().setOriginalItems(snapshot(controller));
      toast(ctx, "Playing next: " + track.title);
    });
  }

  static void addToQueue(Context ctx, YtTrack track) {
    withController(ctx, controller -> {
      QueueManager.get().addToQueue(controller, buildYtItem(track));
      QueueManager.get().setOriginalItems(snapshot(controller));
      toast(ctx, "Added to queue: " + track.title);
    });
  }

  private static List<MediaItem> snapshot(MediaController controller) {
    List<MediaItem> items = new ArrayList<>();
    for (int i = 0; i < controller.getMediaItemCount(); i++)
      items.add(controller.getMediaItemAt(i));
    return items;
  }

  /**
   * Saves metadata so the tracks render in the playlist, then adds them. Runs off the main thread.
   */
  static void addToPlaylist(Context ctx, String playlistName, List<YtTrack> tracks, Runnable onDone) {
    new Thread(() -> {
      PlaylistManager pm = PlaylistManager.get(ctx);
      for (YtTrack track : tracks) {
        RemoteSongEntity re = new RemoteSongEntity();
        re.videoId = track.videoId;
        re.title = track.title;
        re.artist = track.artist;
        re.album = track.albumName != null ? track.albumName : "YouTube Music";
        re.duration = track.formattedDuration();
        re.durationSeconds = track.durationSeconds;
        re.thumbnailUrl = track.thumbnailUrl;
        AppDatabase.get(ctx).remoteSongDao().insert(re);
        pm.addToPlaylist(playlistName, track.videoId);
      }
      MAIN.post(onDone);
    }).start();
  }

  /**
   * Downloads one track and adds the downloaded file to the playlist, so it plays offline.
   * <p>
   * Unlike {@link #addToPlaylist}, which stores the streamed videoId, this stores the downloaded
   * file's mediaStoreId (the same form the playlist uses for any other local song) and does not
   * create a remote-song entry, so the library doesn't end up with a streamed and an offline copy.
   * If the track is already downloaded, the download is skipped and the existing file is added.
   * <p>
   * The track is only added once the download has succeeded; on failure the playlist is left
   * untouched. {@code onChanged} and {@code onAdded} (and the toasts) run on the main thread.
   */
  static void downloadAndAddToPlaylist(Context ctx, String playlistName, YtTrack track,
                                       Runnable onChanged, Runnable onAdded) {
    Context app = ctx.getApplicationContext();
    track.isDownloading = true;
    onChanged.run();

    new Thread(() -> {
      // Room access has to stay off the main thread.
      long existingId = AppDatabase.get(app).downloadedSongDao().getMediaStoreIdForVideo(track.videoId);
      if (existingId != 0) {
        finishDownloadAndAdd(app, playlistName, track, existingId, onAdded);
        return;
      }

      YtDownloadManager.get(app).download(track, new YtDownloadManager.DownloadCallback() {
        @Override
        public void onProgress(String message) {
        }

        @Override
        public void onSuccess(String title) {
          // saveToRoom() has already run, so the download is now in the DB. Don't assume
          // which thread we're called on: do the DB lookup on our own.
          new Thread(() -> {
            long id = AppDatabase.get(app).downloadedSongDao().getMediaStoreIdForVideo(track.videoId);
            if (id == 0) {
              // Download finished but couldn't be registered (e.g. unparseable MediaStore id).
              MAIN.post(() -> {
                track.isDownloading = false;
                onChanged.run();
              });
              toast(app, "Downloaded but couldn't add to playlist: " + track.title);
              return;
            }
            finishDownloadAndAdd(app, playlistName, track, id, onAdded);
          }).start();
        }

        @Override
        public void onError(String reason) {
          MAIN.post(() -> {
            track.isDownloading = false;
            onChanged.run();
          });
          toast(app, "Download failed, not added: " + track.title);
        }
      });
    }).start();
  }

  /**
   * Adds the downloaded file to the playlist. Must be called off the main thread.
   */
  private static void finishDownloadAndAdd(Context app, String playlistName, YtTrack track,
                                           long mediaStoreId, Runnable onAdded) {
    PlaylistManager.get(app).addToPlaylist(playlistName, String.valueOf(mediaStoreId));

    // The download's own library broadcast fired before the playlist entry existed, so send
    // another one. This refreshes the playlist screen even if the sheet was dismissed meanwhile.
    LocalBroadcastManager.getInstance(app)
        .sendBroadcast(new Intent(MusicLibraryEvent.ACTION_LIBRARY_CHANGED));

    MAIN.post(() -> {
      track.isDownloading = false;
      onAdded.run();
    });
  }

  // ── Library ───────────────────────────────────────────────────────────────

  /**
   * Downloads one track. Callbacks arrive on the main thread.
   */
  static void download(Context ctx, YtTrack track, Runnable onChanged, Runnable onDownloaded) {
    track.isDownloading = true;
    onChanged.run();
    YtDownloadManager.get(ctx).download(track, new YtDownloadManager.DownloadCallback() {
      @Override
      public void onProgress(String message) {
      }

      @Override
      public void onSuccess(String title) {
        MAIN.post(() -> {
          track.isDownloading = false;
          onDownloaded.run();
          toast(ctx, "Downloaded: " + title);
        });
      }

      @Override
      public void onError(String reason) {
        MAIN.post(() -> {
          track.isDownloading = false;
          onChanged.run();
          toast(ctx, "Download failed: " + track.title);
        });
      }
    });
  }

  private interface WithController {
    void run(MediaController controller);
  }
}