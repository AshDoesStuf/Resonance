package me.ash.resonance;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentContainerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import me.ash.resonance.adapter.MusicPagerAdapter;
import me.ash.resonance.adapter.TabAdapter;
import me.ash.resonance.playlist.PlaylistSyncWorker;

public class MainActivity extends AppCompatActivity {

  private static final int PERMISSION_REQUEST_CODE = 101;
  private static final String PREF_LAST_TAB = "last_tab";

  private MiniPlayerManager miniPlayerManager;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
//    getSharedPreferences("playback_session", MODE_PRIVATE).edit().clear().apply();
    setContentView(R.layout.activity_main);
    setSupportActionBar(findViewById(R.id.toolbar));

    FragmentContainerView container = findViewById(R.id.fragmentContainer);
    container.setVisibility(View.GONE);
    requestPermissions();
  }

  @Override
  protected void onResume() {
    super.onResume();
    PlaylistSyncWorker.scheduleOneTime(this);
  }

  private void setupViewPager() {
    RecyclerView tabRecycler = findViewById(R.id.tabRecycler);
    ViewPager2 viewPager = findViewById(R.id.viewPager);

    List<TabItem> tabs = Arrays.asList(
        new TabItem("Songs"),
        new TabItem("Albums"),
        new TabItem("Artists"),
        new TabItem("Playlists")
    );

    // IMPORTANT
    viewPager.setAdapter(new MusicPagerAdapter(this));

    LinearLayoutManager layoutManager =
        new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false);

    tabRecycler.setLayoutManager(layoutManager);

    tabRecycler.setClipToPadding(false);
    tabRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);

    int screen = getResources().getDisplayMetrics().widthPixels;
    int step = (int) (screen * 0.28f) + 16; // tab width + margins
    int edge = (screen - step) / 2;
    tabRecycler.setPadding(edge, 0, edge, 0);

    float[] page = {getPreferences(MODE_PRIVATE).getInt(PREF_LAST_TAB, 0)};
    boolean[] fromTabs = {false}; // true while the strip is driving

    tabRecycler.setAdapter(new TabAdapter(tabs, p -> {
      fromTabs[0] = false;
      viewPager.setCurrentItem(p, true);
    }));

    androidx.recyclerview.widget.LinearSnapHelper snap =
        new androidx.recyclerview.widget.LinearSnapHelper();
    snap.attachToRecyclerView(tabRecycler);

    tabRecycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
      @Override
      public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
        if (!fromTabs[0] || rv.getChildCount() == 0) return;
        View child = rv.getChildAt(0);
        float childCenter = (child.getLeft() + child.getRight()) / 2f;
        page[0] = rv.getChildAdapterPosition(child) + (rv.getWidth() / 2f - childCenter) / step;
      }

      @Override
      public void onScrollStateChanged(@NonNull RecyclerView rv, int state) {
        if (state == RecyclerView.SCROLL_STATE_DRAGGING) fromTabs[0] = true;
        if (state != RecyclerView.SCROLL_STATE_IDLE || !fromTabs[0]) return;

        View centred = snap.findSnapView(layoutManager);
        if (centred == null) return;
        int[] left = snap.calculateDistanceToFinalSnap(layoutManager, centred);
        if (left != null && left[0] != 0) return; // still snapping

        int target = rv.getChildAdapterPosition(centred);
        if (target == viewPager.getCurrentItem()) fromTabs[0] = false;
        else viewPager.setCurrentItem(target, true);
      }
    });

    tabRecycler.getViewTreeObserver().addOnPreDrawListener(() -> {
      styleTabs(tabRecycler, page[0]);
      return true;
    });

    viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
      @Override
      public void onPageScrolled(int position, float offset, int offsetPixels) {
        if (fromTabs[0]) return;
        page[0] = position + offset;
        layoutManager.scrollToPositionWithOffset(position, -Math.round(offset * step));
      }

      @Override
      public void onPageScrollStateChanged(int state) {
        if (state != ViewPager2.SCROLL_STATE_SETTLING) fromTabs[0] = false;
      }

      @Override
      public void onPageSelected(int position) {
        getPreferences(MODE_PRIVATE).edit().putInt(PREF_LAST_TAB, position).apply();
      }
    });

    viewPager.setCurrentItem((int) page[0], false);
    
    miniPlayerManager = new MiniPlayerManager(this);
    ((ResonanceApp) getApplication()).getSharedController(controller ->
        miniPlayerManager.init(controller)
    );

    findViewById(R.id.btnSearch).setOnClickListener(v ->
        startActivity(new Intent(this, me.ash.resonance.search.SearchActivity.class)));

    findViewById(R.id.btnSettings).setOnClickListener(v ->
        startActivity(new Intent(this, me.ash.resonance.settings.SettingsActivity.class)));

    findViewById(R.id.btnStats).setOnClickListener(v -> startActivity(new Intent(this, StatsActivity.class)));
  }

  private void styleTabs(RecyclerView rv, float page) {
    int accent = ContextCompat.getColor(this, R.color.accent);
    int muted = ContextCompat.getColor(this, R.color.text_muted);

    for (int i = 0; i < rv.getChildCount(); i++) {
      android.widget.TextView tab = (android.widget.TextView) rv.getChildAt(i);
      float d = Math.min(Math.abs(rv.getChildAdapterPosition(tab) - page), 2f);
      float scale = d < 1 ? 1.3f - 0.3f * d : 1f - 0.2f * (d - 1);

      tab.setScaleX(scale);
      tab.setScaleY(scale);
      tab.setAlpha(d < 1 ? 1f : 1f - 0.5f * (d - 1));
      tab.setTextColor((int) new android.animation.ArgbEvaluator()
          .evaluate(Math.min(d, 1f), accent, muted));
    }
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    if (miniPlayerManager != null) miniPlayerManager.detach();
  }

  // ── Permissions ──────────────────────────────────────────────────────────

  private void requestPermissions() {
    List<String> needed = new ArrayList<>();

    if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO)
        != PackageManager.PERMISSION_GRANTED)
      needed.add(Manifest.permission.READ_MEDIA_AUDIO);

    if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED)
      needed.add(Manifest.permission.POST_NOTIFICATIONS);


    if (needed.isEmpty()) {
      setupViewPager();
    } else {
      ActivityCompat.requestPermissions(
          this, needed.toArray(new String[0]), PERMISSION_REQUEST_CODE);
    }
  }

  private void scrollTabToCenter(RecyclerView tabRecycler, int position) {
    tabRecycler.post(() -> {
      LinearLayoutManager lm = (LinearLayoutManager) tabRecycler.getLayoutManager();
      if (lm == null) return;

      View child = lm.findViewByPosition(position);
      if (child == null) {
        lm.scrollToPositionWithOffset(position, 0);
        tabRecycler.post(() -> scrollTabToCenter(tabRecycler, position));
        return;
      }

      int childCenter = child.getLeft() + child.getWidth() / 2;
      int rvCenter = tabRecycler.getWidth() / 2;
      tabRecycler.smoothScrollBy(childCenter - rvCenter, 0);
    });
  }

  @Override
  public void onRequestPermissionsResult(int requestCode,
                                         @NonNull String[] permissions,
                                         @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    if (requestCode == PERMISSION_REQUEST_CODE) setupViewPager();
  }
}