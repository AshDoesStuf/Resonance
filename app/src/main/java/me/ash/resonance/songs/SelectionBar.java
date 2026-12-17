package me.ash.resonance.songs;

import android.view.View;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import me.ash.resonance.R;

/**
 * Drives the shared multi-select action bar ({@code view_selection_bar.xml}).
 * <p>
 * Screens own the selection state (usually in their adapter); this class only
 * shows the bar with a count and forwards button taps, so any song list can
 * reuse it.
 */
public class SelectionBar {

  private final View bar;
  private final TextView tvCount;
  public SelectionBar(View bar, Actions actions) {
    this.bar = bar;
    this.tvCount = bar.findViewById(R.id.tvSelCount);

    bar.findViewById(R.id.btnSelClose).setOnClickListener(v -> actions.onClose());
    bar.findViewById(R.id.btnSelAddPlaylist).setOnClickListener(v -> actions.onAddToPlaylist());
    bar.findViewById(R.id.btnSelAddQueue).setOnClickListener(v -> actions.onAddToQueue());
    bar.findViewById(R.id.btnSelRemove).setOnClickListener(v -> actions.onRemove());
    bar.findViewById(R.id.btnSelDownload).setOnClickListener(v -> actions.onDownload());

    // Keep the bar's content clear of the gesture area while its surface
    // still runs flush to the bottom of the screen.
    final int basePaddingBottom = bar.getPaddingBottom();
    ViewCompat.setOnApplyWindowInsetsListener(bar, (v, insets) -> {
      Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
      v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
          basePaddingBottom + nav.bottom);
      return insets;
    });
  }

  /**
   * Screens that can't remove songs (e.g. the library) hide the remove button.
   */
  public void setRemoveVisible(boolean visible) {
    bar.findViewById(R.id.btnSelRemove).setVisibility(visible ? View.VISIBLE : View.GONE);
  }

  /**
   * Shows the bar for a positive count, hides it for zero.
   */
  public void setCount(int count) {
    if (count > 0) {
      tvCount.setText(count + " selected");
      if (bar.getVisibility() != View.VISIBLE) {
        bar.setVisibility(View.VISIBLE);
        ViewCompat.requestApplyInsets(bar);
      }
    } else {
      bar.setVisibility(View.GONE);
    }
  }

  public interface Actions {
    void onClose();

    void onAddToPlaylist();

    void onAddToQueue();

    void onRemove();

    /**
     * Downloads the selected streamed songs. Default is a no-op.
     */
    default void onDownload() {
    }
  }
}