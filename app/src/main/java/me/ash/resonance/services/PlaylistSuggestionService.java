package me.ash.resonance.services;

import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import me.ash.resonance.yt.YtMusicService;
import me.ash.resonance.yt.YtTrack;

/**
 * Builds song suggestions from a set of seed tracks.
 * <p>
 * For each seed it first asks YouTube Music for related songs (radio). If that
 * fails or returns nothing, it falls back to searching for more songs by the
 * seed's artist, which only needs the search path that is known to work.
 */
public class PlaylistSuggestionService {

  private static final String TAG_FALLBACK_NOTE = "related lookup empty/failed — using artist search";
  private static final long WAIT_SECONDS = 30;

  private final YtMusicService yt;

  public PlaylistSuggestionService() {
    yt = YtMusicService.get();
  }

  public void suggest(List<YtTrack> playlist, int limit, YtMusicService.SearchCallback callback) {
    ExecutorService pool = Executors.newFixedThreadPool(6);

    ConcurrentHashMap<String, Integer> scores = new ConcurrentHashMap<>();
    ConcurrentHashMap<String, YtTrack> songs = new ConcurrentHashMap<>();
    CountDownLatch latch = new CountDownLatch(playlist.size());

    Set<String> existing = new HashSet<>();
    for (YtTrack t : playlist) existing.add(t.videoId);

    for (YtTrack seed : playlist) {
      pool.submit(() -> collectForSeed(seed, existing, scores, songs, latch));
    }

    pool.submit(() -> {
      try {
        latch.await(WAIT_SECONDS, TimeUnit.SECONDS);

        List<YtTrack> result = scores.entrySet().stream()
            .sorted((a, b) -> b.getValue() - a.getValue())
            .limit(limit)
            .map(e -> songs.get(e.getKey()))
            // Collectors.toList(): Stream.toList() needs a newer Android API
            .collect(Collectors.toList());

        callback.onResults(diversify(result));
      } catch (Exception e) {
        callback.onError(e);
      }
    });

    // Let queued work finish, then release the threads
    pool.shutdown();
  }

  // ── Per-seed collection ───────────────────────────────────────────────────

  private void collectForSeed(YtTrack seed, Set<String> existing,
                              Map<String, Integer> scores, Map<String, YtTrack> songs,
                              CountDownLatch latch) {
    yt.fetchRelatedTracks(seed.videoId, new YtMusicService.SearchCallback() {
      @Override
      public void onResults(List<YtTrack> related) {
        if (related == null || related.isEmpty()) {
          searchFallback(seed, existing, scores, songs, latch);
          return;
        }
        addCandidates(seed, related, existing, scores, songs);
        latch.countDown();
      }

      @Override
      public void onError(Exception e) {
        searchFallback(seed, existing, scores, songs, latch);
      }
    });
  }

  /**
   * More songs by the same artist, via the regular song search.
   */
  private void searchFallback(YtTrack seed, Set<String> existing,
                              Map<String, Integer> scores, Map<String, YtTrack> songs,
                              CountDownLatch latch) {
    String query = seed.artist != null && !seed.artist.trim().isEmpty()
        ? seed.artist.trim()
        : (seed.title != null ? seed.title.trim() : "");
    if (query.isEmpty()) {
      latch.countDown();
      return;
    }

    android.util.Log.d("PlaylistSuggestion", TAG_FALLBACK_NOTE + ": " + query);
    yt.search(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS, new YtMusicService.SearchCallback() {
      @Override
      public void onResults(List<YtTrack> tracks) {
        if (tracks != null) addCandidates(seed, tracks, existing, scores, songs);
        latch.countDown();
      }

      @Override
      public void onError(Exception e) {
        latch.countDown();
      }
    });
  }

  private void addCandidates(YtTrack seed, List<YtTrack> candidates, Set<String> existing,
                             Map<String, Integer> scores, Map<String, YtTrack> songs) {
    for (YtTrack s : candidates) {
      if (s.videoId == null || existing.contains(s.videoId)) continue;
      songs.put(s.videoId, s);
      scores.merge(s.videoId, score(seed, s), Integer::sum);
    }
  }

  // ── Scoring / diversity ───────────────────────────────────────────────────

  private int score(YtTrack seed, YtTrack candidate) {
    int score = 1;

    if (seed.artist != null && seed.artist.equalsIgnoreCase(candidate.artist)) score += 4;

    long diff = Math.abs(seed.durationSeconds - candidate.durationSeconds);
    if (diff < 30) score += 1;

    return score;
  }

  /**
   * Keeps at most 2 songs per artist so one artist can't take over the list.
   */
  private List<YtTrack> diversify(List<YtTrack> tracks) {
    Map<String, Integer> artistCount = new HashMap<>();
    List<YtTrack> out = new ArrayList<>();

    for (YtTrack t : tracks) {
      String artistKey = t.artist != null ? t.artist : "";
      int count = artistCount.getOrDefault(artistKey, 0);
      if (count >= 2) continue;
      artistCount.put(artistKey, count + 1);
      out.add(t);
    }

    return out;
  }
}