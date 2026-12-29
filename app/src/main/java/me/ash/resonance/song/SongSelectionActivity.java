package me.ash.resonance.song;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.session.MediaController;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import me.ash.resonance.MiniPlayerManager;
import me.ash.resonance.MusicLoader;
import me.ash.resonance.R;
import me.ash.resonance.ui.AlphabetSidebarHelper;

public class SongSelectionActivity extends AppCompatActivity {

  public static final String EXTRA_SELECTED_IDS = "selected_ids";
  private final List<Song> allSongs = new ArrayList<>();
  private final List<Song> displayedSongs = new ArrayList<>();
  private SortMode sortMode = SortMode.NAME;
  private boolean sortAscending = true;
  private MiniPlayerManager miniPlayerManager;
  private MediaController controller;
  private RecyclerView recyclerView;
  private SongAdapter adapter;
  private AlphabetSidebarHelper sidebarHelper;
  private CheckBox cbSelectAll;
  private TextView tvSelectionCount;
  private ImageButton btnDone;
  private LinearLayout searchBar;
  private EditText etSearch;
  private ImageView btnSearchClear;
  private ChipGroup chipGroupSort;
  private Chip chipSortDirection;
  private boolean searchOpen = false;
  private String currentQuery = "";

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_song_selection);

    miniPlayerManager = new MiniPlayerManager(this);
    ((me.ash.resonance.ResonanceApp) getApplication()).getSharedController(ctrl -> {
      controller = ctrl;
      miniPlayerManager.init(controller);
    });

    bindViews();
    setupRecycler();
    setupListeners();

    if (savedInstanceState != null) {
      searchOpen = savedInstanceState.getBoolean("search_open", false);
      currentQuery = savedInstanceState.getString("query", "");
      String savedSort = savedInstanceState.getString("sort_mode", SortMode.NAME.name());
      try {
        sortMode = SortMode.valueOf(savedSort);
      } catch (Exception ignored) {
      }
      sortAscending = savedInstanceState.getBoolean("sort_ascending", getDefaultAscending(sortMode));

      ArrayList<String> savedSelected = savedInstanceState.getStringArrayList("selected_ids");
      if (savedSelected != null) {
        for (String id : savedSelected) adapter.toggleSelection(id);
      }

      if (searchOpen) {
        searchBar.setVisibility(View.VISIBLE);
        etSearch.setText(currentQuery);
      }
    } else {
      sortAscending = getDefaultAscending(sortMode);
    }

    updateCheckedChip();
    updateDirectionChipLabel();
    loadSongs();
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    Set<String> selected = adapter.getSelectedIds();
    ArrayList<String> selectedStr = new ArrayList<>();
    for (String id : selected) selectedStr.add(String.valueOf(id));
    outState.putStringArrayList("selected_ids", selectedStr);
    outState.putBoolean("search_open", searchOpen);
    outState.putString("query", currentQuery);
    outState.putString("sort_mode", sortMode.name());
    outState.putBoolean("sort_ascending", sortAscending);
  }

  private void bindViews() {
    recyclerView = findViewById(R.id.rvSongs);
    cbSelectAll = findViewById(R.id.cbSelectAll);
    tvSelectionCount = findViewById(R.id.tvSelectionCount);
    btnDone = findViewById(R.id.btnDone);
    searchBar = findViewById(R.id.searchBar);
    etSearch = findViewById(R.id.etSearch);
    btnSearchClear = findViewById(R.id.btnSearchClear);
    chipGroupSort = findViewById(R.id.chipGroupSort);
    chipSortDirection = findViewById(R.id.chipSortDirection);
  }

  private void setupRecycler() {
    recyclerView.setLayoutManager(new LinearLayoutManager(this));
    adapter = new SongAdapter(song -> {
    }); // Click is handled by adapter in selection mode
    adapter.setSelectionMode(true);
    adapter.setOnSelectionChangedListener(count -> {
      tvSelectionCount.setText(count + " selected");
      if (count > 0) {
        btnDone.setImageTintList(
            ColorStateList.valueOf(
                me.ash.resonance.theme.ThemeColors.get(this, R.attr.rsAccent)
            )
        );
      } else
        btnDone.setImageTintList(ColorStateList.valueOf(me.ash.resonance.theme.ThemeColors.get(this, R.attr.rsTextDisabled)));

      // Re-check visible selection state for Select All checkbox
      int visibleSelectedCount = 0;
      Set<String> selectedIds = adapter.getSelectedIds();
      for (Song s : displayedSongs) {
        if (selectedIds.contains(s.id)) visibleSelectedCount++;
      }
      cbSelectAll.setChecked(!displayedSongs.isEmpty() && visibleSelectedCount == displayedSongs.size());
    });
    recyclerView.setAdapter(adapter);

    sidebarHelper = new AlphabetSidebarHelper(
        findViewById(R.id.alphaSidebar), recyclerView, displayedSongs);

    recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
      @Override
      public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
        sidebarHelper.updateFromScroll();
      }
    });
  }

  private void setupListeners() {
    cbSelectAll.setOnClickListener(v -> {
      if (cbSelectAll.isChecked()) {
        adapter.selectAll(displayedSongs);
      } else {
        adapter.deselectSongs(displayedSongs);
      }
    });

    findViewById(R.id.btnSearch).setOnClickListener(v -> toggleSearch());

    btnSearchClear.setOnClickListener(v -> etSearch.setText(""));

    etSearch.addTextChangedListener(new TextWatcher() {
      @Override
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {
      }

      @Override
      public void onTextChanged(CharSequence s, int start, int before, int count) {
        currentQuery = s.toString().trim();
        btnSearchClear.setVisibility(currentQuery.isEmpty() ? View.GONE : View.VISIBLE);
        applyFilter();
      }

      @Override
      public void afterTextChanged(Editable s) {
      }
    });

    chipSortDirection.setOnClickListener(v -> {
      sortAscending = !sortAscending;
      updateDirectionChipLabel();
      applyFilter();
    });

    View.OnClickListener chipClickListener = v -> {
      int id = v.getId();
      SortMode targetMode = sortMode;
      if (id == R.id.chipSortName) {
        targetMode = SortMode.NAME;
      } else if (id == R.id.chipSortRecentlyAdded) {
        targetMode = SortMode.RECENTLY_ADDED;
      } else if (id == R.id.chipSortArtist) {
        targetMode = SortMode.ARTIST;
      } else if (id == R.id.chipSortAlbum) {
        targetMode = SortMode.ALBUM;
      } else if (id == R.id.chipSortDuration) {
        targetMode = SortMode.DURATION;
      }

      if (targetMode == sortMode) {
        // Tapped the currently active sort chip again -> toggle ascending / descending
        sortAscending = !sortAscending;
      } else {
        // Switched to a new sort mode -> update mode and set default direction for that mode
        sortMode = targetMode;
        sortAscending = getDefaultAscending(sortMode);
      }
      updateDirectionChipLabel();
      applyFilter();
    };

    findViewById(R.id.chipSortName).setOnClickListener(chipClickListener);
    findViewById(R.id.chipSortRecentlyAdded).setOnClickListener(chipClickListener);
    findViewById(R.id.chipSortArtist).setOnClickListener(chipClickListener);
    findViewById(R.id.chipSortAlbum).setOnClickListener(chipClickListener);
    findViewById(R.id.chipSortDuration).setOnClickListener(chipClickListener);

    btnDone.setOnClickListener(v -> {
      Set<String> selectedIds = adapter.getSelectedIds();
      ArrayList<String> resultIds = new ArrayList<>();
      for (String id : selectedIds) resultIds.add(String.valueOf(id));

      Intent data = new Intent();
      data.putStringArrayListExtra(EXTRA_SELECTED_IDS, resultIds);
      setResult(RESULT_OK, data);
      finish();
    });
  }

  private boolean getDefaultAscending(SortMode mode) {
    switch (mode) {
      case RECENTLY_ADDED:
      case DURATION:
        return false; // Newest first / Longest first
      case NAME:
      case ARTIST:
      case ALBUM:
      default:
        return true;  // A to Z
    }
  }

  private void updateDirectionChipLabel() {
    if (chipSortDirection == null) return;
    String label;
    switch (sortMode) {
      case RECENTLY_ADDED:
        label = sortAscending ? "↑ Oldest first" : "↓ Newest first";
        break;
      case DURATION:
        label = sortAscending ? "↑ Shortest first" : "↓ Longest first";
        break;
      case ARTIST:
      case ALBUM:
      case NAME:
      default:
        label = sortAscending ? "↑ A → Z" : "↓ Z → A";
        break;
    }
    chipSortDirection.setText(label);
  }

  private void updateCheckedChip() {
    int chipId;
    switch (sortMode) {
      case RECENTLY_ADDED:
        chipId = R.id.chipSortRecentlyAdded;
        break;
      case ARTIST:
        chipId = R.id.chipSortArtist;
        break;
      case ALBUM:
        chipId = R.id.chipSortAlbum;
        break;
      case DURATION:
        chipId = R.id.chipSortDuration;
        break;
      case NAME:
      default:
        chipId = R.id.chipSortName;
        break;
    }
    chipGroupSort.check(chipId);
  }

  private void loadSongs() {
    new Thread(() -> {
      List<Song> loaded = MusicLoader.loadLibrary(this);
      runOnUiThread(() -> {
        if (loaded != null) {
          allSongs.clear();
          allSongs.addAll(loaded);
          applyFilter();
        }
      });
    }).start();
  }

  private void toggleSearch() {
    searchOpen = !searchOpen;
    if (searchOpen) {
      searchBar.setVisibility(View.VISIBLE);
      etSearch.requestFocus();
      InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
      if (imm != null) imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT);
    } else {
      etSearch.setText("");
      searchBar.setVisibility(View.GONE);
      InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
      if (imm != null) imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
    }
  }

  private void applyFilter() {
    displayedSongs.clear();
    if (currentQuery.isEmpty()) {
      displayedSongs.addAll(allSongs);
    } else {
      String q = currentQuery.toLowerCase();
      for (Song s : allSongs) {
        String title = s.title != null ? s.title.toLowerCase() : "";
        String artist = s.artist != null ? s.artist.toLowerCase() : "";
        String album = s.album != null ? s.album.toLowerCase() : "";
        if (title.contains(q) || artist.contains(q) || album.contains(q)) {
          displayedSongs.add(s);
        }
      }
    }
    applySortToDisplayed();
    adapter.update(displayedSongs);
    sidebarHelper.setup();

    // Update Select All state after filter
    int selectedCount = 0;
    Set<String> selectedIds = adapter.getSelectedIds();
    for (Song s : displayedSongs) {
      if (selectedIds.contains(s.id)) selectedCount++;
    }
    cbSelectAll.setChecked(!displayedSongs.isEmpty() && selectedCount == displayedSongs.size());
  }

  private void applySortToDisplayed() {
    switch (sortMode) {
      case RECENTLY_ADDED:
        displayedSongs.sort((a, b) -> {
          int cmp = Long.compare(a.dateAdded, b.dateAdded);
          return sortAscending ? cmp : -cmp;
        });
        break;
      case ARTIST:
        displayedSongs.sort((a, b) -> {
          String aa = a.artist != null ? a.artist : "";
          String ab = b.artist != null ? b.artist : "";
          int cmp = aa.compareToIgnoreCase(ab);
          if (cmp == 0) {
            String ta = a.title != null ? a.title : "";
            String tb = b.title != null ? b.title : "";
            cmp = ta.compareToIgnoreCase(tb);
          }
          return sortAscending ? cmp : -cmp;
        });
        break;
      case ALBUM:
        displayedSongs.sort((a, b) -> {
          String aa = a.album != null ? a.album : "";
          String ab = b.album != null ? b.album : "";
          int cmp = aa.compareToIgnoreCase(ab);
          if (cmp == 0) {
            String ta = a.title != null ? a.title : "";
            String tb = b.title != null ? b.title : "";
            cmp = ta.compareToIgnoreCase(tb);
          }
          return sortAscending ? cmp : -cmp;
        });
        break;
      case DURATION:
        displayedSongs.sort((a, b) -> {
          int da = parseDurationSecs(a.duration);
          int db = parseDurationSecs(b.duration);
          int cmp = Integer.compare(da, db);
          return sortAscending ? cmp : -cmp;
        });
        break;
      case NAME:
      default:
        displayedSongs.sort((a, b) -> {
          String ta = a.title != null ? a.title : "";
          String tb = b.title != null ? b.title : "";
          int cmp = ta.compareToIgnoreCase(tb);
          return sortAscending ? cmp : -cmp;
        });
        break;
    }
  }

  private int parseDurationSecs(String duration) {
    if (duration == null) return 0;
    String[] parts = duration.split(":");
    try {
      if (parts.length == 2) return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
      if (parts.length == 3)
        return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60 + Integer.parseInt(parts[2]);
    } catch (NumberFormatException ignored) {
    }
    return 0;
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    if (miniPlayerManager != null) {
      miniPlayerManager.detach();
    }
  }

  private enum SortMode {
    NAME,
    RECENTLY_ADDED,
    ARTIST,
    ALBUM,
    DURATION
  }
}
