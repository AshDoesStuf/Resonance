package me.ash.resonance.metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MetadataNormalizer {

    private static final Map<String, String> GENRE_MAPPING = new HashMap<>();
    private static final Set<String> JUNK_TAGS = new HashSet<>();

    static {
        // Normalization mappings
        GENRE_MAPPING.put("hip-hop", "hip hop");
        GENRE_MAPPING.put("hiphop", "hip hop");
        GENRE_MAPPING.put("hip hop", "hip hop");
        GENRE_MAPPING.put("rap", "hip hop");
        GENRE_MAPPING.put("r&b", "rnb");
        GENRE_MAPPING.put("r and b", "rnb");
        GENRE_MAPPING.put("r n b", "rnb");
        GENRE_MAPPING.put("rhythm and blues", "rnb");
        GENRE_MAPPING.put("rock n roll", "rock");
        GENRE_MAPPING.put("rock and roll", "rock");
        GENRE_MAPPING.put("prog rock", "progressive rock");
        GENRE_MAPPING.put("electronica", "electronic");
        GENRE_MAPPING.put("edm", "electronic");
        GENRE_MAPPING.put("indie rock", "indie rock");
        GENRE_MAPPING.put("alt rock", "alternative rock");
        GENRE_MAPPING.put("alt-rock", "alternative rock");

        // Junk tags to ignore
        JUNK_TAGS.addAll(Arrays.asList(
            "seen live", "favorite", "awesome", "male vocalist", "female vocalist",
            "my favorites", "love", "beautiful", "favorites", "best", "cool",
            "chill", "relax", "music", "songs", "tracks",
            "favorite songs", "favourite", "favourites", "favorite artists",
            "albums i own", "spotify", "all", "good", "amazing", "great",
            "usa", "american", "british", "uk", "english"
        ));
    }

    public static String normalizeGenre(String tag) {
        if (tag == null) return null;
        String lower = tag.toLowerCase().trim();
        if (lower.isEmpty()) return null;
        if (JUNK_TAGS.contains(lower)) return null;
        // Pure numbers (years etc.) are not genres
        if (lower.matches("\\d{4}")) return null;
        return GENRE_MAPPING.getOrDefault(lower, lower);
    }

    /**
     * Normalizes tags while KEEPING the order they came in (Last.fm returns tags ranked by
     * popularity, so the first entry is the best primary genre). Duplicates are dropped.
     */
    public static List<String> normalizeTags(List<String> tags) {
        if (tags == null) return Collections.emptyList();
        Set<String> normalized = new LinkedHashSet<>();
        for (String tag : tags) {
            String norm = normalizeGenre(tag);
            if (norm != null && !norm.isEmpty()) {
                normalized.add(norm);
            }
        }
        return new ArrayList<>(normalized);
    }

    /**
     * Merges extra genres into an existing comma-separated genre list, keeping existing order
     * first. Returns the merged, de-duplicated list (capped to {@code max}).
     */
    public static List<String> mergeGenres(String existingCsv, List<String> extra, int max) {
        Set<String> merged = new LinkedHashSet<>();
        if (existingCsv != null && !existingCsv.isEmpty()) {
            for (String g : existingCsv.split(",")) {
                String t = g.trim();
                if (!t.isEmpty()) merged.add(t);
            }
        }
        if (extra != null) {
            for (String g : normalizeTags(extra)) merged.add(g);
        }
        List<String> out = new ArrayList<>(merged);
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }
}
