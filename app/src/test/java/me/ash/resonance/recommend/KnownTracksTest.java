package me.ash.resonance.recommend;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KnownTracksTest {

  private static KnownTracks with(String title, String artist, long seconds) {
    KnownTracks k = new KnownTracks();
    k.add("original", title, artist, seconds);
    return k;
  }

  @Test
  public void sameSongUnderAnotherUpload() {
    KnownTracks k = with("Halo", "Beyoncé", 261);
    assertTrue(k.contains("x", "Halo (Official Video)", "BeyonceVEVO", 224));
    assertTrue(k.contains("x", "Halo - Remastered 2011", "Beyonce - Topic", 261));
    assertTrue(k.contains("x", "Beyoncé - Halo [Lyrics]", "Beyoncé", 262));
  }

  @Test
  public void featuredArtistsAndBadTags() {
    assertTrue(with("Stay (feat. Justin Bieber)", "The Kid LAROI & Justin Bieber", 141)
        .contains("x", "Stay", "The Kid LAROI", 141));
    assertTrue(with("Daft Punk - One More Time", "<unknown>", 320)
        .contains("x", "One More Time", "Daft Punk", 320));
  }

  @Test
  public void differentSongsAndVersionsStaySeparate() {
    KnownTracks k = with("Halo", "Beyoncé", 261);
    assertFalse(k.contains("x", "Halo", "Depeche Mode", 270));
    assertFalse(k.contains("x", "Halo (Live)", "Beyoncé", 300));
    assertFalse(k.contains("x", "Halo (Kygo Remix)", "Beyoncé", 230));
  }

  @Test
  public void nonLatinTitles() {
    KnownTracks k = with("がらくた", "米津玄師", 200);
    assertTrue(k.contains("x", "がらくた (Official Audio)", "米津玄師", 200));
    assertFalse(k.contains("x", "からくた", "米津玄師", 200));
  }
}
