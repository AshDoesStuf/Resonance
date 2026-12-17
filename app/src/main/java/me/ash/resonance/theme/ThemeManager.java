package me.ash.resonance.theme;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;

import com.google.android.material.color.DynamicColors;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Applies the chosen look to every activity. The palette is a ThemeOverlay applied on top of the
 * manifest theme before the activity inflates, so layouts only ever use ?attr/rs* tokens.
 */
public final class ThemeManager implements Application.ActivityLifecycleCallbacks {

  private static final String PREFS = "resonance_theme";
  private static final String KEY = "theme";

  private static ThemeManager instance;

  private final SharedPreferences prefs;
  private final Map<Activity, Integer> appliedVersion = new WeakHashMap<>();
  private ThemeOption current;
  private int version = 0;

  private ThemeManager(Application app) {
    prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    current = load();
  }

  /** Call once from Application.onCreate. */
  public static void init(Application app) {
    if (instance != null) return;
    instance = new ThemeManager(app);
    app.registerActivityLifecycleCallbacks(instance);
    AppCompatDelegate.setDefaultNightMode(instance.current.nightMode);
  }

  public static ThemeManager get() {
    return instance;
  }

  public ThemeOption getCurrent() {
    return current;
  }

  public static boolean dynamicAvailable() {
    return DynamicColors.isDynamicColorAvailable();
  }

  public void setTheme(ThemeOption option) {
    if (option == current) return;
    current = option;
    version++;
    prefs.edit().putString(KEY, option.key).apply();
    // Changing the night mode recreates started activities itself; the version check in
    // onActivityResumed covers the case where the mode doesn't change.
    AppCompatDelegate.setDefaultNightMode(option.nightMode);
  }

  private ThemeOption load() {
    ThemeOption o = ThemeOption.fromKey(prefs.getString(KEY, ThemeOption.FLAT_DARK.key));
    if (o.dynamic && !dynamicAvailable()) o = ThemeOption.FLAT_DARK;
    return o;
  }

  // ── Lifecycle ────────────────────────────────────────────────────────────

  @Override
  public void onActivityPreCreated(@NonNull Activity activity, @Nullable Bundle state) {
    if (current.dynamic) DynamicColors.applyToActivityIfAvailable(activity);
    activity.getTheme().applyStyle(current.overlay, true);
    appliedVersion.put(activity, version);
  }

  @Override
  public void onActivityResumed(@NonNull Activity activity) {
    Integer v = appliedVersion.get(activity);
    if (v != null && v != version && !activity.isFinishing()) activity.recreate();
  }

  @Override public void onActivityCreated(@NonNull Activity a, @Nullable Bundle s) {}
  @Override public void onActivityStarted(@NonNull Activity a) {}
  @Override public void onActivityPaused(@NonNull Activity a) {}
  @Override public void onActivityStopped(@NonNull Activity a) {}
  @Override public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle s) {}
  @Override public void onActivityDestroyed(@NonNull Activity a) {}
}
