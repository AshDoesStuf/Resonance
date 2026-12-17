package me.ash.resonance.theme;

import androidx.annotation.StyleRes;
import androidx.appcompat.app.AppCompatDelegate;

import me.ash.resonance.R;

/** The selectable looks. */
public enum ThemeOption {
  FLAT_DARK("flat_dark", "Flat dark", R.style.ThemeOverlay_Resonance_FlatDark,
          AppCompatDelegate.MODE_NIGHT_YES, false),
  LIGHT("light", "Light and airy", R.style.ThemeOverlay_Resonance_Light,
          AppCompatDelegate.MODE_NIGHT_NO, false),
  MATERIAL_YOU("material_you", "Material You", R.style.ThemeOverlay_Resonance_MaterialYou,
          AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, true),
  GLASS("glass", "Lighter glass", R.style.ThemeOverlay_Resonance_Glass,
          AppCompatDelegate.MODE_NIGHT_YES, false);

  public final String key;
  public final String label;
  @StyleRes public final int overlay;
  public final int nightMode;
  public final boolean dynamic;

  ThemeOption(String key, String label, int overlay, int nightMode, boolean dynamic) {
    this.key = key;
    this.label = label;
    this.overlay = overlay;
    this.nightMode = nightMode;
    this.dynamic = dynamic;
  }

  public static ThemeOption fromKey(String key) {
    for (ThemeOption o : values()) if (o.key.equals(key)) return o;
    return FLAT_DARK;
  }
}
