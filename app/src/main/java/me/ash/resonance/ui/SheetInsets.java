package me.ash.resonance.ui;

import android.app.Dialog;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Makes a bottom sheet sit flush with the bottom of the screen.
 * <p>
 * The sheet's glass surface keeps extending behind the gesture/nav bar, and the
 * content is padded up by the nav bar height so nothing sits on top of the
 * gesture indicator. Same recipe {@code PlaylistPickerSheet} already used.
 */
public final class SheetInsets {

  private SheetInsets() {
  }

  /**
   * @param dialog  the sheet's dialog (a BottomSheetDialog, or a
   *                BottomSheetDialogFragment's getDialog())
   * @param content the root view of the sheet's layout (the one with the
   *                glass background); its existing bottom padding is kept
   */
  public static void apply(@Nullable Dialog dialog, View content) {
    if (dialog != null && dialog.getWindow() != null) {
      Window window = dialog.getWindow();
      window.setBackgroundDrawableResource(android.R.color.transparent);
      window.setNavigationBarColor(Color.TRANSPARENT);
      window.setNavigationBarContrastEnforced(false);
      WindowCompat.setDecorFitsSystemWindows(window, false);

      View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
      if (bottomSheet != null) bottomSheet.setBackground(null);

      android.view.WindowManager.LayoutParams params = window.getAttributes();
      params.setFitInsetsTypes(0); // don't reserve room for system bars
      window.setAttributes(params);
      window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);

      int[] wrappers = {
          com.google.android.material.R.id.container,
          com.google.android.material.R.id.coordinator
      };
      for (int id : wrappers) {
        View wrapper = dialog.findViewById(id);
        if (wrapper != null) {
          wrapper.setFitsSystemWindows(false);
          wrapper.setPadding(0, 0, 0, 0);
        }
      }
    }

    final int basePaddingBottom = content.getPaddingBottom();
    ViewCompat.setOnApplyWindowInsetsListener(content, (v, insets) -> {
      Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
      v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
          basePaddingBottom + bars.bottom);
      return WindowInsetsCompat.CONSUMED;
    });
    ViewCompat.requestApplyInsets(content);
  }
}