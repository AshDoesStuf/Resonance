package me.ash.resonance.services;

import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import me.ash.resonance.recommend.KnownTracks;
import me.ash.resonance.yt.YtMusicService;
import me.ash.resonance.yt.YtTrack;

/**
 * Builds song suggestions from a set of seed tracks.
 * <p>
 * Each seed's YouTube Music radio (or an artist search if that fails) votes for candidates.
 * Songs near the top of a radio, and songs suggested by several seeds, rank highest.
 */
public class PlaylistSuggestionService {

  private static final long WAIT_SECONDS = 30;
  private static final int MAX_PER_ARTIST = 2;
  private static final double FALLBACK_WEIGHT = 0.3; // artist search is a weak signal
  private static final double PLAYLIST_ARTIST_BOOST = 0.5;
  private static final double TASTE_ARTIST_BOOST = 0.3;
  // Skips shorts, intros and hour-long mixes. Unknown durations (0) are kept.
  private static final long MIN_SECONDS = 60;
  private static final long MAX_SECONDS = 12 * 60;

  private final YtMusicService yt = YtMusicService.get();

  private static final class Candidate {
    final YtTrack track;
    double score;

    Candidate(YtTrack track) {
      this.track = track;
    }
  }

  private static final class SeedResult {
    final List<YtTrack> tracks;
    final double weight;

    SeedResult(List<YtTrack> tracks, double weight) {
      this.tracks = tracks;
      this.weight = weight;
    }
  }

  /**
   * Blocking: call off the main thread.
   *
   * @param seeds          tracks with real YouTube video IDs
   * @param known          songs that must never be suggested
   * @param playlistArtists artist key -> share of the playlist (0..1)
   * @param tasteArtists   artist (lowercase) -> affinity (0..1)
   * @return up to {@code limit} suggestions, or null if every lookup failed or timed out
   */
  public List<YtTrack> suggest(List<YtTrack> seeds, KnownTracks known,
                               Map<String, Double> playlistArtists,
                               Map<String, Double> tasteArtists,
                               int limit) throws InterruptedException {
    ConcurrentLinkedQueue<SeedResult> results = new ConcurrentLinkedQueue<>();
    CountDownLatch latch = new CountDownLatch(seeds.size());
    for (YtTrack seed : seeds) fetchForSeed(seed, results, latch);
    latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
    if (results.isEmpty()) return null;

    Map<String, Candidate> candidates = new HashMap<>();
    KnownTracks seen = new KnownTracks(); // collapses duplicate uploads of one song
    List<Candidate> unique = new ArrayList<>();

    for (SeedResult result : results) {
      Set<Candidate> votedBySeed = new HashSet<>();
      for (int rank = 0; rank < result.tracks.size(); rank++) {
        YtTrack t = result.tracks.get(rank);
        if (t.videoId == null || !isSongLength(t)) continue;
        if (known.contains(t.videoId, t.title, t.artist, t.durationSeconds)) continue;

        Candidate c = candidates.get(t.videoId);
        if (c == null) {
          c = findSame(unique, seen, t);
          if (c == null) {
            c = new Candidate(t);
            unique.add(c);
            seen.add(t.videoId, t.title, t.artist, t.durationSeconds);
          }
          candidates.put(t.videoId, c);
        }
        // one vote per seed
        if (votedBySeed.add(c)) c.score += result.weight / (1 + rank / 10.0);
      }
    }

    for (Candidate c : unique) {
      double inPlaylist = 0;
      for (String a : KnownTracks.artistKeys(c.track.artist)) {
        inPlaylist = Math.max(inPlaylist, playlistArtists.getOrDefault(a, 0.0));
      }
      String artist = c.track.artist == null ? "" : c.track.artist.toLowerCase(java.util.Locale.ROOT);
      c.score *= 1 + PLAYLIST_ARTIST_BOOST * inPlaylist
          + TASTE_ARTIST_BOOST * tasteArtists.getOrDefault(artist, 0.0);
    }

    Collections.sort(unique, (a, b) -> Double.compare(b.score, a.score));
    return diversify(unique, limit);
  }

  /** The candidate that is the same song as {@code t} under another video ID, or null. */
  private static Candidate findSame(List<Candidate> unique, KnownTracks seen, YtTrack t) {
    if (!seen.contains(null, t.title, t.artist, t.durationSeconds)) return null;
    for (Candidate c : unique) {
      KnownTracks one = new KnownTracks();
      one.add(null, c.track.title, c.track.artist, c.track.durationSeconds);
      if (one.contains(null, t.title, t.artist, t.durationSeconds)) return c;
    }
    return null;
  }

  private static boolean isSongLength(YtTrack t) {
    return t.durationSeconds <= 0
        || (t.durationSeconds >= MIN_SECONDS && t.durationSeconds <= MAX_SECONDS);
  }

  private void fetchForSeed(YtTrack seed, ConcurrentLinkedQueue<SeedResult> results,
                            CountDownLatch latch) {
    yt.fetchRelatedTracks(seed.videoId, new YtMusicService.SearchCallback() {
      @Override
      public void onResults(List<YtTrack> related) {
        if (related == null || related.isEmpty()) {
          searchFallback(seed, results, latch);
          return;
        }
        results.add(new SeedResult(related, 1.0));
        latch.countDown();
      }

      @Override
      public void onError(Exception e) {
        searchFallback(seed, results, latch);
      }
    });
  }

  /** More songs by the same artist, via the regular song search. */
  private void searchFallback(YtTrack seed, ConcurrentLinkedQueue<SeedResult> results,
                              CountDownLatch latch) {
    if (KnownTracks.artistKeys(seed.artist).isEmpty()) {
      latch.countDown();
      return;
    }

    yt.search(seed.artist.trim(), YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
        new YtMusicService.SearchCallback() {
          @Override
          public void onResults(List<YtTrack> tracks) {
            if (tracks != null) results.add(new SeedResult(tracks, FALLBACK_WEIGHT));
            latch.countDown();
          }

          @Override
          public void onError(Exception e) {
            latch.countDown();
          }
        });
  }

  /** At most {@link #MAX_PER_ARTIST} per artist, applied before the limit so the list stays full. */
  private static List<YtTrack> diversify(List<Candidate> ranked, int limit) {
    Map<String, Integer> artistCount = new HashMap<>();
    List<YtTrack> out = new ArrayList<>();

    for (Candidate c : ranked) {
      if (out.size() >= limit) break;
      Set<String> artists = KnownTracks.artistKeys(c.track.artist);
      boolean full = false;
      for (String a : artists) {
        if (artistCount.getOrDefault(a, 0) >= MAX_PER_ARTIST) full = true;
      }
      if (full) continue;
      for (String a : artists) artistCount.merge(a, 1, Integer::sum);
      out.add(c.track);
    }
    return out;
  }
}
