package me.ash.resonance.playlist;

import android.app.Dialog;
import android.os.Bundle;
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
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import me.ash.resonance.R;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.DownloadedSongEntity;
import me.ash.resonance.db.ImportedSongEntity;
import me.ash.resonance.services.PlaylistSuggestionService;
import me.ash.resonance.song.Song;
import me.ash.resonance.search.SearchResultAdapter;
import me.ash.resonance.ui.SelectionManager;
import me.ash.resonance.ui.SheetInsets;
import me.ash.resonance.yt.YtMusicService;
import me.ash.resonance.yt.YtTrack;

public class SuggestSongsBottomSheet extends BottomSheetDialogFragment {

  private static final String ARG_PLAYLIST_NAME = "playlist_name";
  private static final int MAX_SEEDS = 5;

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

  private static <T> List<T> pickSample(List<T> list, int n) {
    if (list.size() <= n) return new ArrayList<>(list);
    List<T> sample = new ArrayList<>(n);
    double step = (double) list.size() / n;
    for (int i = 0; i < n; i++) sample.add(list.get((int) (i * step)));
    return sample;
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
   * The exclusion filter is always re-applied even on a cache hit so that songs
   * added since the last fetch are still hidden.
   */
  private void loadSuggestions() {
    CachedSuggestions cached = suggestionCache.get(playlistName);

    if (cached != null && !cached.isExpired()) {
      // Cache hit — still filter against the current playlist state in background
      Executors.newSingleThreadExecutor().execute(() -> {
        Set<String> excluded = buildExclusionSet();
        List<YtTrack> filtered = filterExisting(cached.tracks, excluded);
        if (getActivity() == null) return;
        getActivity().runOnUiThread(() -> {
          showResults(filtered);
        });
      });
      return;
    }

    // Cache miss — full resolve + suggest pipeline
    if (currentPlaylist.isEmpty()) {
      if (getActivity() != null) getActivity().runOnUiThread(() -> setState(State.EMPTY));
      return;
    }

    resolveAndSuggest();
  }

  // ── Loading ───────────────────────────────────────────────────────────────

  @OptIn(markerClass = UnstableApi.class)
  private void resolveAndSuggest() {
    ExecutorService pool = Executors.newFixedThreadPool(6);

    pool.submit(() -> {
      // Step 1: exclusion set (DB reads — must be off main thread)
      Set<String> excluded = buildExclusionSet();

      // Step 2: search YouTube for real video IDs to use as seeds
      List<Song> sample = pickSample(currentPlaylist, MAX_SEEDS);
      List<YtTrack> resolvedSeeds = new ArrayList<>();
      CountDownLatch latch = new CountDownLatch(sample.size());

      for (Song song : sample) {
        String query = ((song.title != null ? song.title : "") + " " +
            (song.artist != null ? song.artist : "")).trim();

        YtMusicService.get().search(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS, new YtMusicService.SearchCallback() {
          @Override
          public void onResults(List<YtTrack> tracks) {
            if (!tracks.isEmpty()) {
              synchronized (resolvedSeeds) {
                resolvedSeeds.add(tracks.get(0));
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

      try {
        latch.await();
      } catch (InterruptedException ignored) {
        Thread.currentThread().interrupt();
      }

      if (resolvedSeeds.isEmpty()) {
        if (getActivity() != null) getActivity().runOnUiThread(() -> setState(State.EMPTY));
        return;
      }

      // Step 3: get suggestions, cache them, then filter and show
      new PlaylistSuggestionService().suggest(resolvedSeeds, 50,
          new YtMusicService.SearchCallback() {
            @Override
            public void onResults(List<YtTrack> tracks) {
              if (getActivity() == null) return;

              // Cache the raw (unfiltered) results so re-opens are instant.
              // Filtering is cheap and always re-run against the live playlist.
              if (tracks != null && !tracks.isEmpty()) {
                suggestionCache.put(playlistName, new CachedSuggestions(tracks));
              }

              List<YtTrack> filtered = filterExisting(tracks, excluded);

              getActivity().runOnUiThread(() -> {
                showResults(filtered);
              });
            }

            @Override
            public void onError(Exception e) {
              if (getActivity() == null) return;
              getActivity().runOnUiThread(() -> {
                setState(State.EMPTY);
                Toast.makeText(requireContext(),
                    "Could not load suggestions", Toast.LENGTH_SHORT).show();
              });
            }
          });
    });

    pool.shutdown();
  }

  // ── Full fetch pipeline ───────────────────────────────────────────────────

  /**
   * Builds the set of YouTube video IDs that already exist in this playlist
   * in any form (direct video ID, downloaded mediaStoreId, or imported localId).
   * Must be called off the main thread (Room queries).
   */
  private Set<String> buildExclusionSet() {
    Set<String> excluded = new HashSet<>();

    List<String> playlistIds = PlaylistManager.get(requireContext())
        .getAllPlaylists()
        .getOrDefault(playlistName, new ArrayList<>());

    Set<String> playlistIdSet = new HashSet<>(playlistIds);

    // 1. Direct video ID matches (previously added suggestions)
    excluded.addAll(playlistIdSet);

    AppDatabase db = AppDatabase.get(requireContext());

    // 2. Downloaded songs stored in playlist by mediaStoreId
    for (DownloadedSongEntity e : db.downloadedSongDao().getAll()) {
      if (playlistIdSet.contains(String.valueOf(e.mediaStoreId)) && e.videoId != null) {
        excluded.add(e.videoId);
      }
    }

    // 3. Imported songs stored in playlist by localId
    for (ImportedSongEntity e : db.importedSongDao().getAll()) {
      if (playlistIdSet.contains(String.valueOf(e.localId)) && e.videoId != null) {
        excluded.add(e.videoId);
      }
    }

    return excluded;
  }

  // ── Exclusion set ─────────────────────────────────────────────────────────

  /**
   * Removes tracks whose videoId is in the exclusion set.
   */
  private List<YtTrack> filterExisting(List<YtTrack> tracks, Set<String> excluded) {
    List<YtTrack> result = new ArrayList<>();
    if (tracks == null) return result;
    for (YtTrack t : tracks) {
      if (t.videoId != null && !excluded.contains(t.videoId)) result.add(t);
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