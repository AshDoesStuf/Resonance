package me.ash.resonance.metadata;

import me.ash.resonance.BuildConfig;

/**
 * Optional Last.fm API key, read from local.properties at build time (lastfm.apiKey).
 * Without one, the Last.fm provider is simply skipped; MusicBrainz + ListenBrainz still work.
 */
public final class LastFmConfig {
  public static final String BASE_URL = "https://ws.audioscrobbler.com/2.0/";

  private LastFmConfig() {
  }

  public static String apiKey() {
    return BuildConfig.LASTFM_API_KEY;
  }

  public static boolean hasApiKey() {
    String k = apiKey();
    return k != null && !k.isEmpty();
  }
}
