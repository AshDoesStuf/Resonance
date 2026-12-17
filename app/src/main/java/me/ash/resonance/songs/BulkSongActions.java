package me.ash.resonance.songs;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.session.MediaController;

import java.util.ArrayList;
import java.util.List;

import me.ash.resonance.playlist.PlaylistManager;
import me.ash.resonance.queue.QueueManager;
import me.ash.resonance.song.Song;
import me.ash.resonance.ui.ResonanceDialog;
import me.ash.resonance.yt.YtDownloadManager;
import me.ash.resonance.yt.YtTrack;

/**
 * Actions that apply to several selected songs at once, shared by every screen
 * that uses the multi-select {@link SelectionBar}.
 */
public final class BulkSongActions {

  private BulkSongActions() {
  }

  /**
   * Appends all items to the end of the queue.
   */
  public static void addToQueue(Context ctx, @Nullable MediaController controller,
                                List<MediaItem> items) {
    if (controller == null || items.isEmpty()) return;

    for (MediaItem item : items) {
      QueueManager.get().addToQueue(controller, item);
    }
    Toast.makeText(ctx, "Added " + items.size() + " songs to queue", Toast.LENGTH_SHORT).show();
  }

  /**
   * Downloads every selected song that is still only streamed (ytmusic://) and
   * not already on the device. Songs already downloaded or local are skipped.
   */
  public static void download(Context ctx, List<Song> songs) {
    final Context app = ctx.getApplicationContext();
    final Handler main = new Handler(Looper.getMainLooper());

    // isDownloaded() hits the database, so keep it off the main thread
    new Thread(() -> {
      YtDownloadManager dlm = YtDownloadManager.get(app);
      List<YtTrack> toDownload = new ArrayList<>();

      for (Song s : songs) {
        boolean streamed = s.uri != null && "ytmusic".equals(s.uri.getScheme());
        if (!streamed || s.videoId == null || s.videoId.isEmpty()) continue;
        if (dlm.isDownloaded(s.videoId)) continue;

        toDownload.add(new YtTrack(
            s.videoId, s.title, s.artist, s.album,
            s.albumArtUri != null ? s.albumArtUri.toString() : null,
            parseDuration(s.duration),
            "https://www.youtube.com/watch?v=" + s.videoId));
      }

      if (toDownload.isEmpty()) {
        main.post(() -> Toast.makeText(app, "Nothing to download — already on this device",
            Toast.LENGTH_SHORT).show());
        return;
      }

      main.post(() -> Toast.makeText(app,
          "Downloading " + toDownload.size() + " song" + (toDownload.size() == 1 ? "" : "s") + "…",
          Toast.LENGTH_SHORT).show());

      for (YtTrack track : toDownload) {
        dlm.download(track, new YtDownloadManager.DownloadCallback() {
          @Override
          public void onProgress(String message) {
          }

          @Override
          public void onSuccess(String title) {
            // YtDownloadManager broadcasts ACTION_LIBRARY_CHANGED itself
          }

          @Override
          public void onError(String reason) {
            main.post(() -> Toast.makeText(app, "Download failed: " + track.title,
                Toast.LENGTH_SHORT).show());
          }
        });
      }
    }).start();
  }

  /**
   * "3:45" -> 225. Returns 0 if it can't be parsed.
   */
  private static long parseDuration(String text) {
    if (text == null || text.isEmpty()) return 0;
    try {
      long total = 0;
      for (String part : text.trim().split(":")) total = total * 60 + Long.parseLong(part.trim());
      return total;
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /**
   * Lets the user pick one of their playlists and appends the songs to it.
   *
   * @param excludePlaylist playlist to leave out of the list (the one being viewed), or null
   * @param mediaIds        ids of the songs to add
   * @param onDone          called after the songs were added (e.g. to clear the selection)
   */
  public static void addToPlaylistDialog(Context ctx, @Nullable String excludePlaylist,
                                         List<String> mediaIds, Runnable onDone) {
    if (mediaIds.isEmpty()) return;

    List<String> names = new ArrayList<>();
    for (String name : PlaylistManager.get(ctx).getAllPlaylists().keySet()) {
      // "__liked__" style names are internal playlists
      if (!name.startsWith("__") && !name.equals(excludePlaylist)) names.add(name);
    }
    if (names.isEmpty()) {
      Toast.makeText(ctx, "No playlists yet", Toast.LENGTH_SHORT).show();
      return;
    }

    String[] options = names.toArray(new String[0]);
    new ResonanceDialog.Builder(ctx)
        .setTitle("Add to playlist")
        .setItems(options, (dialog, which) -> {
          PlaylistManager.get(ctx).appendSongsToPlaylist(options[which], mediaIds);
          Toast.makeText(ctx, "Added " + mediaIds.size() + " songs to " + options[which],
              Toast.LENGTH_SHORT).show();
          if (onDone != null) onDone.run();
        })
        .show();
  }
}