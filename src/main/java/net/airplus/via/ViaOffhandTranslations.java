package net.airplus.via;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Classpath fallback for the native Controls screen, independent of the client's own UI language. */
public final class ViaOffhandTranslations {
    public static final String SWAP_OFFHAND = "key.airplus.swapOffhand";

    private ViaOffhandTranslations() { }

    /**
     * The client has no mod resource pack (it is started by a tweaker, or attached to a running
     * game), so the game's Locale cannot find assets/airplus/lang itself, and the offhand key is
     * there before the newer versions' resources are loaded. Fill only our missing key after normal pack
     * loading, in Minecraft's own fallback/selected-language order. A pack's translation wins.
     */
    public static void loadFallback(Map<String, String> translations, List<String> languageCodes) {
        if (translations.containsKey(SWAP_OFFHAND)) return;

        String text = "Swap Main Hand and Offhand";
        String english = read("en_US");
        if (english != null) text = english;
        for (String language : languageCodes) {
            String translated = read(language);
            if (translated != null) text = translated;
        }
        translations.put(SWAP_OFFHAND, text);
    }

    private static String read(String language) {
        // Keep this loader scoped to the three shipped translations, not arbitrary classpath paths.
        if (!"en_US".equals(language) && !"zh_CN".equals(language) && !"zh_TW".equals(language)) return null;
        InputStream stream = ViaOffhandTranslations.class.getResourceAsStream(
                "/assets/airplus/lang/" + language + ".lang");
        if (stream == null) return null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String prefix = SWAP_OFFHAND + "=";
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(prefix) && line.length() > prefix.length()) return line.substring(prefix.length());
            }
        } catch (IOException ignored) {
            // A missing/broken resource must leave a readable English control label.
        }
        return null;
    }
}
