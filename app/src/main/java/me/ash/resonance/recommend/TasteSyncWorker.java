package me.ash.resonance.recommend;

import android.content.Context;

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

import java.util.concurrent.TimeUnit;

/** Refreshes the cached ListenBrainz taste profile (daily, only on a network connection). */
public class TasteSyncWorker extends Worker {
  private static final String UNIQUE_PERIODIC = "taste_profile_sync";
  private static final String UNIQUE_NOW = "taste_profile_sync_now";

  public TasteSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
    super(context, params);
  }

  @NonNull
  @Override
  public Result doWork() {
    if (!ListenBrainzConfig.hasUser()) return Result.success();
    TasteProfile profile = TasteProfile.sync(getApplicationContext());
    return profile != null ? Result.success() : Result.retry();
  }

  private static Constraints network() {
    return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
  }

  /** Idempotent: safe to call as often as you like. */
  public static void schedule(Context ctx) {
    if (!ListenBrainzConfig.hasUser()) return;
    PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
            TasteSyncWorker.class, 24, TimeUnit.HOURS)
            .setConstraints(network())
            .build();
    WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request);
  }

  /** Force a refresh right now (e.g. a "Sync listening history" button). */
  public static void syncNow(Context ctx) {
    OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(TasteSyncWorker.class)
            .setConstraints(network())
            .build();
    WorkManager.getInstance(ctx).enqueueUniqueWork(
            UNIQUE_NOW, ExistingWorkPolicy.REPLACE, request);
  }
}
