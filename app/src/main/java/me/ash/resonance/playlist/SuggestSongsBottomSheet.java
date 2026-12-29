package me.ash.resonance.playlist;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import me.ash.resonance.MusicLoader;
import me.ash.resonance.R;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.DownloadedSongEntity;
import me.ash.resonance.db.ImportedSongEntity;
import me.ash.resonance.db.RemoteSongEntity;
import me.ash.resonance.recommend.KnownTracks;
import me.ash.resonance.recommend.TasteProfile;
import me.ash.resonance.services.PlaylistSuggestionService;
import me.ash.resonance.song.Song;
import me.ash.resonance.search.SearchResultAdapter;
import me.ash.resonance.ui.SelectionManager;
import me.ash.resonance.ui.SheetInsets;
import me.ash.resonance.yt.YtMusicService;
import me.ash.resonance.yt.YtTrack;

public class SuggestSongsBottomSheet extends BottomSheetDialogFragment {

  private static final String TAG = "SuggestSongs";
  private static final long SEARCH_WAIT_SECONDS = 20;
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final String ARG_PLAYLIST_NAME = "playlist_name";
  private static final int MAX_SEEDS = 8;
  private static final int MAX_SUGGESTIONS = 50;

  // ── In-memory suggestion cache ────────────────────────────────────────────
  // Keyed by playlistName. Cleared when songs are added so the next open
  // re-fetches and reflects the new playlist state.
  private static final long CACHE_TTL_MS = 10 * 60 * 1000L; // 10 minutes

  private static final Map<String, CachedSuggestions> suggestionCache = new HashMap<>();
  private List<Song> currentPlaylist;
  private String playlistName;

  // ── Instance fields ───────────────────────────────────────────────────────
  private ProgressBar progressBar;
  private TextView tvEmpty;
  private TextView tvLoadingHint;
  private RecyclerView recyclerView;
  private TextView tvSubtitle;
  private View selectionBar;
  private TextView tvSelCount;
  private Button btnAddSelected;
  private Button btnDownloadSelected;
  private Button btnDownloadAddSelected;
  private SearchResultAdapter adapter;
  private SelectionManager<String> selection;
  /** Tracks currently listed (already filtered against the playlist). */
  private final List<YtTrack> shown = new ArrayList<>();

  public SuggestSongsBottomSheet(List<Song> playlist, String playlistName) {
    this.currentPlaylist = playlist != null ? new ArrayList<>(playlist) : new ArrayList<>();
    this.playlistName = playlistName;
    Bundle args = new Bundle();
    args.putString(ARG_PLAYLIST_NAME, playlistName);
    setArguments(args);
  }

  /**
   * Call after adding songs so the next open re-fetches fresh results.
   */
  private static void invalidateCache(String playlistName) {
    suggestionCache.remove(playlistName);
  }

  // ── Constructor ───────────────────────────────────────────────────────────

  /** Random seeds, one per artist first, so a big artist block can't decide everything. */
  private static List<Song> pickSeeds(List<Song> playlist, int n) {
    List<Song> shuffled = new ArrayList<>(playlist);
    Collections.shuffle(shuffled);
    List<Song> picked = new ArrayList<>();
    List<Song> repeats = new ArrayList<>();
    Set<String> artists = new HashSet<>();
    for (Song song : shuffled) {
      Set<String> keys = KnownTracks.artistKeys(song.artist);
      if (keys.isEmpty() || !artists.containsAll(keys)) {
        picked.add(song);
        artists.addAll(keys);
      } else {
        repeats.add(song);
      }
    }
    picked.addAll(repeats);
    return new ArrayList<>(picked.subList(0, Math.min(n, picked.size())));
  }

  // ── Lifecycle ─────────────────────────────────────────────────────────────


  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater,
                           @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState) {
    return inflater.inflate(R.layout.bottom_sheet_suggest, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
    super.onViewCreated(view, savedInstanceState);
    SheetInsets.apply(getDialog(), view);

    // Tall, list-like sheet rather than a short wrap-content one.
    view.setMinimumHeight((int) (getResources().getDisplayMetrics().heightPixels * 0.85f));

    progressBar = view.findViewById(R.id.progressSuggest);
    tvEmpty = view.findViewById(R.id.tvSuggestEmpty);
    tvLoadingHint = view.findViewById(R.id.tvLoadingHint);
    tvSubtitle = view.findViewById(R.id.tvSuggestSubtitle);
    recyclerView = view.findViewById(R.id.rvSuggestions);
    selectionBar = view.findViewById(R.id.suggestSelectionBar);
    tvSelCount = view.findViewById(R.id.tvSuggestSelCount);
    btnAddSelected = view.findViewById(R.id.btnAddSelected);
    btnDownloadSelected = view.findViewById(R.id.btnSuggestDownload);
    btnDownloadAddSelected = view.findViewById(R.id.btnSuggestDownloadAdd);

    if (playlistName == null && getArguments() != null) {
      playlistName = getArguments().getString(ARG_PLAYLIST_NAME, "");
    }
    if (currentPlaylist == null) currentPlaylist = new ArrayList<>();

    adapter = new SearchResultAdapter(new SearchResultAdapter.InteractionListener() {
      @Override public void onLocalSongClick(Song song) {}
      @Override public void onLocalSongMore(Song song, View anchor) {}
      @Override public void onYtAlbumClick(me.ash.resonance.yt.YtAlbum album) {}
      @Override public void onYtArtistClick(me.ash.resonance.yt.YtArtist artist) {}

      @Override
      public void onYtPlay(YtTrack track) {
        SuggestionActions.preview(requireContext(), track);
      }

      @Override
      public void onYtMore(YtTrack track, View anchor) {
        showTrackMenu(track, anchor);
      }
    });
    selection = new SelectionManager<>(this::onSelectionChanged);
    adapter.setSelectionManager(selection);
    recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
    recyclerView.setAdapter(adapter);

    btnAddSelected.setOnClickListener(v -> addToPlaylist(selectedTracks()));
    btnDownloadSelected.setOnClickListener(v -> {
      for (YtTrack t : selectedTracks()) downloadTrack(t);
      selection.clear();
    });
    btnDownloadAddSelected.setOnClickListener(v -> downloadAndAddToPlaylist(selectedTracks()));

    setState(State.LOADING);
    loadSuggestions();
  }

  @NonNull
  @Override
  public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {

    return super.onCreateDialog(savedInstanceState);
  }

  // ── State machine ─────────────────────────────────────────────────────────

  private void setState(State state) {
    progressBar.setVisibility(state == State.LOADING ? View.VISIBLE : View.GONE);
    tvLoadingHint.setVisibility(state == State.LOADING ? View.VISIBLE : View.GONE);
    tvEmpty.setVisibility(state == State.EMPTY ? View.VISIBLE : View.GONE);
    recyclerView.setVisibility(state == State.RESULTS ? View.VISIBLE : View.GONE);
    tvSubtitle.setVisibility(state == State.RESULTS ? View.VISIBLE : View.GONE);
    if (state != State.RESULTS) selectionBar.setVisibility(View.GONE);
  }

  private void onSelectionChanged(int count) {
    selectionBar.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
    tvSelCount.setText(count + " selected");
    if (adapter != null) adapter.notifyDataSetChanged();
  }

  private void showResults(List<YtTrack> tracks) {
    shown.clear();
    shown.addAll(tracks);
    adapter.setYtResults(shown);
    adapter.updateDownloadStatuses(requireContext().getApplicationContext(), shown);
    setState(shown.isEmpty() ? State.EMPTY : State.RESULTS);
  }

  private List<YtTrack> selectedTracks() {
    List<YtTrack> out = new ArrayList<>();
    for (YtTrack t : shown) if (selection.isSelected(t.videoId)) out.add(t);
    return out;
  }

  // ── Row actions ───────────────────────────────────────────────────────────

  private void showTrackMenu(YtTrack track, View anchor) {
    PopupMenu menu = new PopupMenu(requireContext(), anchor);
    menu.getMenu().add(0, 0, 0, "Preview");
    menu.getMenu().add(0, 1, 0, "Add to " + playlistName);
    menu.getMenu().add(0, 2, 0, "Download");
    menu.getMenu().add(0, 5, 0, "Download & add to " + playlistName);
    menu.getMenu().add(0, 3, 0, "Play next");
    menu.getMenu().add(0, 4, 0, "Add to queue");
    menu.setOnMenuItemClickListener(item -> {
      switch (item.getItemId()) {
        case 0: SuggestionActions.preview(requireContext(), track); return true;
        case 1: addToPlaylist(java.util.Collections.singletonList(track)); return true;
        case 2: downloadTrack(track); return true;
        case 5: downloadAndAddToPlaylist(java.util.Collections.singletonList(track)); return true;
        case 3: SuggestionActions.playNext(requireContext(), track); return true;
        case 4: SuggestionActions.addToQueue(requireContext(), track); return true;
        default: return false;
      }
    });
    menu.show();
  }

  private void downloadTrack(YtTrack track) {
    SuggestionActions.download(requireContext().getApplicationContext(), track,
        () -> {
          if (isAdded() && adapter != null) adapter.notifyYtTrackChanged(track);
        },
        () -> {
          if (isAdded() && adapter != null) adapter.markAsDownloaded(track.videoId);
        });
  }

  /** Adds tracks to this playlist (streamed; use Download to keep a copy) and drops them from the list. */
  private void addToPlaylist(List<YtTrack> tracks) {
    if (tracks.isEmpty()) return;
    android.content.Context app = requireContext().getApplicationContext();
    SuggestionActions.addToPlaylist(app, playlistName, tracks, () ->
        onTracksAdded(tracks, "Added " + tracks.size() + " to " + playlistName));
  }

  /**
   * Downloads tracks and adds each downloaded file to this playlist, so they play offline.
   * Each track leaves the list as soon as its own download finishes; a failed download stays
   * in the list (and out of the playlist) so it can be retried.
   */
  private void downloadAndAddToPlaylist(List<YtTrack> tracks) {
    if (tracks.isEmpty()) return;
    android.content.Context app = requireContext().getApplicationContext();

    // Don't start a second download of a track that is already in flight.
    List<YtTrack> toStart = new ArrayList<>();
    for (YtTrack t : tracks) if (!t.isDownloading) toStart.add(t);
    if (toStart.isEmpty()) return;

    if (toStart.size() > 1) {
      Toast.makeText(app, "Downloading " + toStart.size() + " songs to add to " + playlistName,
          Toast.LENGTH_SHORT).show();
    }
    selection.clear();

    for (YtTrack track : toStart) {
      SuggestionActions.downloadAndAddToPlaylist(app, playlistName, track,
          () -> {
            if (isAdded() && adapter != null) adapter.notifyYtTrackChanged(track);
          },
          () -> onTracksAdded(java.util.Collections.singletonList(track),
              toStart.size() == 1 ? "Downloaded and added to " + playlistName : null));
    }
  }

  /**
   * Shared tail of every "added to playlist" path: refresh the suggestion cache, tell the host
   * screen, and drop the tracks from the list. {@code message} may be null for no toast.
   */
  private void onTracksAdded(List<YtTrack> tracks, @Nullable String message) {
    invalidateCache(playlistName);
    if (!isAdded()) return;
    if (message != null) {
      Toast.makeText(requireContext().getApplicationContext(), message, Toast.LENGTH_SHORT).show();
    }
    if (getActivity() instanceof OnSuggestionsAddedListener) {
      ((OnSuggestionsAddedListener) getActivity()).onSuggestionsAdded(tracks);
    }
    selection.clear();
    List<YtTrack> remaining = new ArrayList<>(shown);
    remaining.removeAll(tracks);
    showResults(remaining);
  }

  // ── Selection callback ────────────────────────────────────────────────────

  /**
   * Entry point. Serves from cache if available and fresh; otherwise fetches.
   * The exclusion filter is always re-applied, so songs added or downloaded since the last
   * fetch are still hidden.
   */
  private void loadSuggestions() {
    CachedSuggestions cached = suggestionCache.get(playlistName);
    List<YtTrack> cachedTracks = cached != null && !cached.isExpired() ? cached.tracks : null;

    if (cachedTracks == null && currentPlaylist.isEmpty()) {
      setState(State.EMPTY);
      return;
    }

    // Capture on the main thread: the sheet may be dismissed while we work.
    Context app = requireContext().getApplicationContext();
    ExecutorService worker = Executors.newSingleThreadExecutor();
    worker.execute(() -> {
      try {
        KnownTracks known = buildKnownTracks(app);
        List<YtTrack> tracks = cachedTracks != null ? cachedTracks : fetchSuggestions(app, known);
        List<YtTrack> filtered = filterExisting(tracks, known);
        MAIN.post(() -> {
          // Cache is only touched on the main thread.
          if (cachedTracks == null && tracks != null && !tracks.isEmpty()) {
            suggestionCache.put(playlistName, new CachedSuggestions(tracks));
          }
          if (!isAdded()) return;
          showResults(filtered);
          if (tracks == null) showLoadError(app);
        });
      } catch (Exception e) {
        Log.e(TAG, "Suggestions failed", e);
        MAIN.post(() -> {
          if (!isAdded()) return;
          setState(State.EMPTY);
          showLoadError(app);
        });
      }
    });
    worker.shutdown();
  }

  private void showLoadError(Context app) {
    Toast.makeText(app, "Could not load suggestions", Toast.LENGTH_SHORT).show();
  }

  // ── Loading ───────────────────────────────────────────────────────────────

  private List<YtTrack> fetchSuggestions(Context app, KnownTracks known)
      throws InterruptedException {
    List<YtTrack> seeds = resolveSeeds(pickSeeds(currentPlaylist, MAX_SEEDS));
    if (seeds.isEmpty()) return null;

    Map<String, Double> playlistArtists = new HashMap<>();
    for (Song song : currentPlaylist) {
      for (String a : KnownTracks.artistKeys(song.artist)) {
        playlistArtists.merge(a, 1.0, Double::sum);
      }
    }
    double max = 1;
    for (double v : playlistArtists.values()) max = Math.max(max, v);
    for (Map.Entry<String, Double> e : playlistArtists.entrySet()) e.setValue(e.getValue() / max);

    return new PlaylistSuggestionService().suggest(seeds, known, playlistArtists,
        TasteProfile.load(app).artists, MAX_SUGGESTIONS);
  }

  /**
   * Songs that already have a video ID are used directly. Others are searched, and a result
   * is only accepted if it really is that song, so a bad search hit can't skew the radio.
   */
  private List<YtTrack> resolveSeeds(List<Song> songs) throws InterruptedException {
    List<YtTrack> seeds = Collections.synchronizedList(new ArrayList<>());
    CountDownLatch latch = new CountDownLatch(songs.size());

    for (Song song : songs) {
      long seconds = parseSeconds(song.duration);
      if (song.videoId != null && !song.videoId.isEmpty()) {
        seeds.add(new YtTrack(song.videoId, song.title, song.artist, song.album,
            null, seconds, null));
        latch.countDown();
        continue;
      }

      KnownTracks wanted = new KnownTracks();
      wanted.add(null, song.title, song.artist, seconds);
      String artist = KnownTracks.artistKeys(song.artist).isEmpty() ? "" : song.artist;
      String query = ((song.title != null ? song.title : "") + " " + artist).trim();

      YtMusicService.get().search(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
          new YtMusicService.SearchCallback() {
            @Override
            public void onResults(List<YtTrack> tracks) {
              for (YtTrack t : tracks) {
                if (wanted.contains(null, t.title, t.artist, t.durationSeconds)) {
                  seeds.add(t);
                  break;
                }
              }
              latch.countDown();
            }

            @Override
            public void onError(Exception e) {
              latch.countDown();
            }
          });
    }

    latch.await(SEARCH_WAIT_SECONDS, TimeUnit.SECONDS);
    synchronized (seeds) {
      return new ArrayList<>(seeds);
    }
  }

  // ── Exclusion ─────────────────────────────────────────────────────────────

  /**
   * Everything in this playlist and in the library, whatever its source.
   * Must be called off the main thread.
   */
  private KnownTracks buildKnownTracks(Context app) {
    KnownTracks known = new KnownTracks();
    for (Song song : currentPlaylist) addSong(known, song);
    for (Song song : MusicLoader.loadSongs(app)) addSong(known, song);

    // Read the tables too: MusicLoader's cache can lag behind recent adds.
    AppDatabase db = AppDatabase.get(app);
    for (DownloadedSongEntity e : db.downloadedSongDao().getAll()) {
      known.add(e.videoId, e.title, e.artist, e.durationSeconds);
    }
    for (ImportedSongEntity e : db.importedSongDao().getAll()) {
      known.add(e.videoId, e.title, e.artist, e.durationSeconds);
    }
    for (RemoteSongEntity e : db.remoteSongDao().getAll()) {
      known.add(e.videoId, e.title, e.artist, e.durationSeconds);
    }
    return known;
  }

  private static void addSong(KnownTracks known, Song song) {
    known.add(song.videoId, song.title, song.artist, parseSeconds(song.duration));
  }

  /** "m:ss" or "h:mm:ss" to seconds; 0 if unknown. */
  private static long parseSeconds(String duration) {
    if (duration == null) return 0;
    try {
      long total = 0;
      for (String part : duration.split(":")) total = total * 60 + Long.parseLong(part.trim());
      return total;
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  private List<YtTrack> filterExisting(List<YtTrack> tracks, KnownTracks known) {
    List<YtTrack> result = new ArrayList<>();
    if (tracks == null) return result;
    for (YtTrack t : tracks) {
      if (t.videoId != null
          && !known.contains(t.videoId, t.title, t.artist, t.durationSeconds)) result.add(t);
    }
    return result;
  }

  // ── Add to playlist + auto-download ──────────────────────────────────────

  private enum State {LOADING, RESULTS, EMPTY}

  // ── Helpers ───────────────────────────────────────────────────────────────

  public interface OnSuggestionsAddedListener {
    void onSuggestionsAdded(List<YtTrack> addedTracks);
  }

  // ── Callback interface ────────────────────────────────────────────────────

  private static class CachedSuggestions {
    final List<YtTrack> tracks;
    final long fetchedAt;

    CachedSuggestions(List<YtTrack> tracks) {
      this.tracks = tracks;
      this.fetchedAt = System.currentTimeMillis();
    }

    boolean isExpired() {
      return System.currentTimeMillis() - fetchedAt > CACHE_TTL_MS;
    }
  }
}