package me.ash.resonance.remote;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;

import com.google.gson.Gson;

import me.ash.resonance.playback.PlaybackSessionManager;
import me.ash.resonance.remote.model.PlaybackStateModel;
import me.ash.resonance.remote.model.RemoteMessage;
import me.ash.resonance.services.MusicService;
import me.ash.resonance.util.NetworkUtils;

public class RemoteStreamManager {
  private static final String TAG = "RemoteStreamManager";

  // How long a dropped web client may stay away before we hand audio back to
  // the phone speaker. Covers Wi-Fi hiccups and the 1s/2s/4s reconnect backoff.
  private static final long CLIENT_GRACE_MS = 8000;
  // Give up on remote mode only after this many reported errors in the window.
  private static final long ERROR_WINDOW_MS = 30_000;
  private static final int MAX_ERRORS_IN_WINDOW = 3;

  private final Context context;
  private final PlaybackSessionManager playbackManager;
  private final ConnectionManager connectionManager;
  private final Gson gson;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final java.util.List<RemoteStreamListener> listeners =
          new java.util.concurrent.CopyOnWriteArrayList<>();

  // Written on the main thread, read from the WebSocket thread and the player.
  private volatile boolean enabled = false;
  private volatile boolean logicalIsPlaying = false;
  private volatile long lastReportedPositionMs = 0;
  private volatile String currentStreamTrackId = null;

  private int errorCount = 0;
  private long errorWindowStart = 0;

  public RemoteStreamManager(Context context, PlaybackSessionManager playbackManager, ConnectionManager connectionManager, Gson gson) {
    this.context = context.getApplicationContext();
    this.playbackManager = playbackManager;
    this.connectionManager = connectionManager;
    this.gson = gson;
  }

  public void addListener(RemoteStreamListener listener) {
    if (!listeners.contains(listener)) listeners.add(listener);
  }  private final Runnable disconnectFallback = () -> onSetRemoteStreamMode(false);

  public void removeListener(RemoteStreamListener listener) {
    listeners.remove(listener);
  }

  public boolean isEnabled() {
    return enabled;
  }

  public boolean isLogicalPlaying() {
    return logicalIsPlaying;
  }

  public long getLastReportedPositionMs() {
    return lastReportedPositionMs;
  }

  public void onSetRemoteStreamMode(boolean enable) {
    mainHandler.removeCallbacks(disconnectFallback);
    // The equality check lives inside the posted block so that `enabled` only
    // flips on the main thread, after we've captured the raw player's state.
    mainHandler.post(() -> applyMode(enable));
  }

  private void applyMode(boolean enable) {
    if (this.enabled == enable) return;

    MusicService service = MusicService.getInstance();
    if (service == null) return;
    Player rawPlayer = service.getRawPlayer();
    Player forwardingPlayer = service.getPlayer();

    if (enable) {
      // IMPORTANT: read the RAW player here. Once `enabled` is true the
      // forwarding player's isPlaying()/getCurrentPosition() return our own
      // (stale) logical values, which is how the position/state got lost.
      logicalIsPlaying = rawPlayer.getPlayWhenReady()
              && rawPlayer.getPlaybackState() != Player.STATE_ENDED;
      lastReportedPositionMs = rawPlayer.getCurrentPosition();
      rawPlayer.pause();

      synchronized (this) {
        errorCount = 0;
        errorWindowStart = 0;
      }

      this.enabled = true;
      broadcastStreamSource(rawPlayer.getCurrentMediaItem());
      preloadNextTrack(forwardingPlayer);
    } else {
      this.enabled = false;
      currentStreamTrackId = null;

      rawPlayer.seekTo(lastReportedPositionMs);
      if (logicalIsPlaying) {
        rawPlayer.play();
      } else {
        rawPlayer.pause();
      }
    }

    broadcastStateUpdate();
    for (RemoteStreamListener l : listeners) l.onRemoteStreamModeChanged(enable);
  }

  public void onRemotePlayPause(boolean play) {
    if (!enabled) return;
    this.logicalIsPlaying = play;
    broadcastStateUpdate(); // Necessary because this doesn't trigger rawPlayer
  }

  public void onRemotePosition(long positionMs) {
    onRemotePosition(positionMs, null);
  }

  /**
   * @param trackId id the browser is currently playing (from REMOTE_POSITION's
   *                "trackId"). After a Next/Previous the old track keeps
   *                playing in the browser for a moment; its reports must not
   *                overwrite the new track's position.
   */
  public void onRemotePosition(long positionMs, String trackId) {
    String current = currentStreamTrackId;
    if (trackId != null && current != null && !trackId.equals(current)) return;
    this.lastReportedPositionMs = positionMs;
    // The ForwardingPlayer in MusicService will use this value
  }

  public void onRemoteStreamError(String error) {
    Log.e(TAG, "Remote stream error: " + error);

    // The browser already retries locally before reporting. Even so, a single
    // report shouldn't throw away remote mode; only repeated ones should.
    long now = android.os.SystemClock.elapsedRealtime();
    boolean giveUp;
    synchronized (this) {
      if (now - errorWindowStart > ERROR_WINDOW_MS) {
        errorWindowStart = now;
        errorCount = 0;
      }
      errorCount++;
      giveUp = errorCount >= MAX_ERRORS_IN_WINDOW;
    }
    if (giveUp) {
      Log.w(TAG, "Too many remote stream errors, falling back to local playback");
      onSetRemoteStreamMode(false);
    }
  }

  public void handleTrackChange(MediaItem item) {
    if (enabled && item != null) {
      broadcastStreamSource(item);
      mainHandler.post(() -> {
        MusicService service = MusicService.getInstance();
        if (service != null) preloadNextTrack(service.getPlayer());
      });
    }
  }

  private void preloadNextTrack(Player player) {
    if (!enabled) return;
    int nextIndex = player.getNextMediaItemIndex();
    if (nextIndex != androidx.media3.common.C.INDEX_UNSET) {
      MediaItem nextItem = player.getMediaItemAt(nextIndex);
      if (nextItem != null) {
        String ip = NetworkUtils.getLocalIpAddress();
        String url = "http://" + ip + ":8081/stream/" + nextItem.mediaId;

        java.util.Map<String, String> data = new java.util.HashMap<>();
        data.put("trackId", nextItem.mediaId);
        data.put("url", url);

        RemoteMessage msg = new RemoteMessage(RemoteMessage.TYPE_PRELOAD_SOURCE, data);
        connectionManager.broadcast(gson.toJson(msg));
      }
    }
  }

  /**
   * Call when the streaming web client's WebSocket drops.
   */
  public void handleDisconnect() {
    if (enabled) {
      Log.d(TAG, "Streaming client disconnected, falling back in " + CLIENT_GRACE_MS + "ms unless it returns");
      mainHandler.removeCallbacks(disconnectFallback);
      mainHandler.postDelayed(disconnectFallback, CLIENT_GRACE_MS);
    }
  }

  /**
   * Call when a web client (re)connects, right after you send it the CONNECTED
   * snapshot. Cancels the pending fallback and re-sends the stream sources so
   * the browser can resume where it left off.
   */
  public void handleClientConnected() {
    mainHandler.removeCallbacks(disconnectFallback);
    if (!enabled) return;
    mainHandler.post(() -> {
      MusicService service = MusicService.getInstance();
      if (service == null || !enabled) return;
      broadcastStreamSource(service.getRawPlayer().getCurrentMediaItem());
      preloadNextTrack(service.getPlayer());
      broadcastStateUpdate();
    });
  }

  private void broadcastStreamSource(MediaItem item) {
    if (item == null) return;

    currentStreamTrackId = item.mediaId;

    String ip = NetworkUtils.getLocalIpAddress();
    String url = "http://" + ip + ":8081/stream/" + item.mediaId;

    java.util.Map<String, String> data = new java.util.HashMap<>();
    data.put("trackId", item.mediaId);
    data.put("url", url);

    RemoteMessage msg = new RemoteMessage(RemoteMessage.TYPE_STREAM_SOURCE, data);
    connectionManager.broadcast(gson.toJson(msg));
  }

  private void broadcastStateUpdate() {
    Player player = playbackManager.getPlayer();
    PlaybackStateModel.StateUpdate update = new PlaybackStateModel.StateUpdate();
    update.playback = PlaybackStateSerializer.serializePlaybackSlice(player);
    update.track = PlaybackStateSerializer.serializeTrackSlice(player);
    update.remoteStream = PlaybackStateSerializer.serializeRemoteStreamSlice(this, player);

    connectionManager.broadcast(gson.toJson(new RemoteMessage(
            RemoteMessage.TYPE_STATE_UPDATE,
            update
    )));
  }

  public interface RemoteStreamListener {
    void onRemoteStreamModeChanged(boolean enabled);
  }


}