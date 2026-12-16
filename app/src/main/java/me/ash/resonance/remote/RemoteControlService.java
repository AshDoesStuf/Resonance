package me.ash.resonance.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;

import me.ash.resonance.MainActivity;
import me.ash.resonance.R;
import me.ash.resonance.ResonanceApp;
import me.ash.resonance.playback.PlaybackSessionManager;
import me.ash.resonance.queue.QueueManager;

public class RemoteControlService extends Service {

  private static final String CHANNEL_ID = "resonance_remote_control";
  private static final int NOTIFICATION_ID = 1002;
  private RemoteControlManager remoteControlManager;

  @Override
  public void onCreate() {
    super.onCreate();

    NotificationManager notificationManager = getSystemService(NotificationManager.class);
    notificationManager.createNotificationChannel(new NotificationChannel(
            CHANNEL_ID,
            "Remote playback",
            NotificationManager.IMPORTANCE_LOW
    ));

    Intent activityIntent = new Intent(this, MainActivity.class);
    PendingIntent contentIntent = PendingIntent.getActivity(
            this,
            0,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
    );
    Notification notification = new Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Remote playback server is running")
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build();
    startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    );
  }

  @OptIn(markerClass = UnstableApi.class)
  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    ResonanceApp app = (ResonanceApp) getApplication();
    app.getSharedController(controller -> {
      PlaybackSessionManager playbackManager = app.getPlaybackSessionManager();
      QueueManager queueManager = QueueManager.get();

      if (remoteControlManager == null && playbackManager != null) {
        remoteControlManager = RemoteControlManager.getInstance(app, playbackManager, queueManager);
        if (remoteControlManager != null) {
          remoteControlManager.start();
        }
      }
    });

    return START_STICKY;
  }

  @Override
  public void onDestroy() {
    if (remoteControlManager != null) {
      remoteControlManager.stop();
    }
    super.onDestroy();
  }

  @Nullable
  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
