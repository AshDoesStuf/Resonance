package me.ash.resonance.recommend;

import me.ash.resonance.BuildConfig;

/**
 * ListenBrainz settings, read from local.properties at build time:
 * listenbrainz.user=your_listenbrainz_username
 * listenbrainz.token=optional_user_token   (only needed for private stats; public ones work without)
 */
public final class ListenBrainzConfig {
  public static final String BASE_URL = "https://api.listenbrainz.org/1/";
  /**
   * ListenBrainz requires a User-Agent that identifies the app (name/version + contact).
   */
  public static final String USER_AGENT = "ResonanceMusicPlayer/1.0 ( https://github.com/AshDoesStuf/Resonance )";

  private ListenBrainzConfig() {
  }

  public static String user() {
    return BuildConfig.LISTENBRAINZ_USER;
  }

  public static String token() {
    return BuildConfig.LISTENBRAINZ_TOKEN;
  }

  public static boolean hasUser() {
    String u = user();
    return u != null && !u.isEmpty();
  }

  public static boolean hasToken() {
    String t = token();
    return t != null && !t.isEmpty();
  }
}
