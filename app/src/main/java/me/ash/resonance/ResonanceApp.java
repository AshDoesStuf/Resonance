package me.ash.resonance;// In ResonanceApp.java, add these fields and methods:

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.os.Build;

import androidx.annotation.OptIn;
import androidx.core.content.ContextCompat;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;

import me.ash.resonance.playback.PlaybackSessionManager;
import me.ash.resonance.playback.PlaybackSessionStore;
import me.ash.resonance.services.MusicService;
import me.ash.resonance.yt.YtMusicService;

public class ResonanceApp extends Application {

  private static ResonanceApp instance;
  private final List<ControllerListener> pendingListeners = new ArrayList<>();
  private ListenableFuture<MediaController> controllerFuture;
  private MediaController sharedController;
  private PlaybackSessionManager playbackSessionManager;

  public static ResonanceApp getInstance() {
    return instance;
  }

  public static void hideSystemBars(android.view.Window window) {
    androidx.core.view.WindowInsetsControllerCompat controller =
        androidx.core.view.WindowCompat.getInsetsController(window, window.getDecorView());
    controller.setSystemBarsBehavior(
        androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    // Only the navigation bar is hidden; the status bar stays visible.
    controller.show(androidx.core.view.WindowInsetsCompat.Type.statusBars());
    controller.hide(androidx.core.view.WindowInsetsCompat.Type.navigationBars());
    android.view.WindowManager.LayoutParams params = window.getAttributes();
    params.setFitInsetsTypes(0);
    window.setAttributes(params);
  }

  @OptIn(markerClass = UnstableApi.class)
  @Override
  public void onCreate() {
    super.onCreate();
    instance = this;
    me.ash.resonance.theme.ThemeManager.init(this);
    me.ash.resonance.ui.MotionManager.init(this);
    YtMusicService.init(this);
    createNotificationChannels();
    me.ash.resonance.server.ServerRepository.get(this).sync();

    me.ash.resonance.metadata.MetadataRepository.get(this).scheduleEnrichment();
    if (me.ash.resonance.recommend.TasteProfile.needsRefresh(this)) {
      me.ash.resonance.recommend.TasteSyncWorker.syncNow(this);
    }

    registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
      @Override
      public void onActivityPostCreated(android.app.Activity activity, android.os.Bundle b) {
        // Content is drawn edge-to-edge, so keep it below the (visible) status bar.
        // These two screens already pad themselves for it.
        if (activity instanceof NowPlayingActivity
            || activity instanceof me.ash.resonance.queue.QueueActivity) return;
        android.view.View content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content, (v, insets) -> {
          androidx.core.graphics.Insets top = insets.getInsets(
              androidx.core.view.WindowInsetsCompat.Type.statusBars()
                  | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
          v.setPadding(0, top.top, 0, 0);
          return insets;
        });
        androidx.core.view.ViewCompat.requestApplyInsets(content);
      }

      @Override
      public void onActivityResumed(android.app.Activity activity) {
        hideSystemBars(activity.getWindow());
      }

      @Override
      public void onActivityCreated(android.app.Activity activity, android.os.Bundle b) {
        if (!(activity instanceof androidx.fragment.app.FragmentActivity fragmentActivity)) return;

        fragmentActivity.getSupportFragmentManager().registerFragmentLifecycleCallbacks(
            new androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
              @Override
              public void onFragmentStarted(@androidx.annotation.NonNull androidx.fragment.app.FragmentManager fm,
                                            @androidx.annotation.NonNull androidx.fragment.app.Fragment f) {
                if (f instanceof androidx.fragment.app.DialogFragment d
                    && d.getDialog() != null && d.getDialog().getWindow() != null) {
                  hideSystemBars(d.getDialog().getWindow());
                }
              }
            }, true); // true also catches sheets opened from inside fragments
      }

      @Override
      public void onActivityStarted(android.app.Activity a) {
      }

      @Override
      public void onActivityPaused(android.app.Activity a) {
      }

      @Override
      public void onActivityStopped(android.app.Activity a) {
      }

      @Override
      public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) {
      }

      @Override
      public void onActivityDestroyed(android.app.Activity a) {
      }
    });
  }

  private void createNotificationChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      NotificationChannel channel = new NotificationChannel(
          "sync_channel",
          "Library Sync",
          NotificationManager.IMPORTANCE_LOW
      );
      channel.setDescription("Shows status of library sync and backup");
      NotificationManager manager = getSystemService(NotificationManager.class);
      if (manager != null) {
        manager.createNotificationChannel(channel);
      }
    }
  }

  private void initSharedController() {
    SessionToken token = new SessionToken(
        this, new ComponentName(this, MusicService.class));
    controllerFuture = new MediaController.Builder(this, token).buildAsync();
    controllerFuture.addListener(() -> {
      try {
        sharedController = controllerFuture.get();

        PlaybackSessionStore store = new PlaybackSessionStore();
        playbackSessionManager =
            new PlaybackSessionManager(sharedController, store);

        playbackSessionManager.restore(this);

        for (ControllerListener l : pendingListeners) {
          l.onControllerReady(sharedController);
        }
        pendingListeners.clear();

      } catch (Exception e) {
        e.printStackTrace();
      }
    }, ContextCompat.getMainExecutor(this));
  }

  public PlaybackSessionManager getPlaybackSessionManager() {
    return playbackSessionManager;
  }

  public MediaController getSharedController() {
    return sharedController;
  }

  // Call this only when the entire app is truly going away
  @Override
  public void onTerminate() {
    super.onTerminate();
    MediaController.releaseFuture(controllerFuture);
  }

  public void getSharedController(ControllerListener listener) {
    if (sharedController != null && playbackSessionManager != null) {
      // Both ready — call back immediately
      listener.onControllerReady(sharedController);
    } else {
      // Queue it — will be called once the future resolves in initSharedController
      pendingListeners.add(listener);
      if (controllerFuture == null) {
        initSharedController();
      }
    }
  }

  public interface ControllerListener {
    void onControllerReady(MediaController controller);
  }
}