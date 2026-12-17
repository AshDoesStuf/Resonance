package me.ash.resonance.theme;

import android.content.Context;

import androidx.annotation.AttrRes;
import androidx.annotation.ColorInt;

import com.google.android.material.color.MaterialColors;

/** Resolves a Resonance theme attribute (e.g. R.attr.rsAccent) to a colour for the current theme. */
public final class ThemeColors {
  private ThemeColors() {}

  @ColorInt
  public static int get(Context ctx, @AttrRes int attr) {
    return MaterialColors.getColor(ctx, attr, 0xFFFF00FF);
  }
}
