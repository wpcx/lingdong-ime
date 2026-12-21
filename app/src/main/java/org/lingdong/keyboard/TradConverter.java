package org.lingdong.keyboard;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Simplified -> Traditional character conversion (assets/s2t.txt,
 * derived from the Unicode Unihan variant data). Character-level:
 * ambiguous characters follow the most common traditional form.
 */
public final class TradConverter {

    private final Map<Character, Character> map = new HashMap<>();
    private final Map<Character, Character> reverse = new HashMap<>();
    private volatile boolean ready = false;

    public synchronized void load(Context ctx) {
        try {
            load(ctx.getAssets().open("s2t.txt"));
        } catch (Exception e) {
        }
    }

    public synchronized void load(InputStream in) {
        if (ready) return;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.length() >= 2) {
                    map.put(line.charAt(0), line.charAt(1));
                    // traditional -> simplified (first mapping wins);
                    // the dictionary contains traditional entries that
                    // must not surface in simplified mode
                    if (!reverse.containsKey(line.charAt(1))) {
                        reverse.put(line.charAt(1), line.charAt(0));
                    }
                }
            }
        } catch (Exception e) {
        }
        ready = true;
    }

    /** Traditional -> simplified, for filtering dictionary entries. */
    public String convertToSimplified(String text) {
        if (text == null || text.isEmpty() || !ready) return text;
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character t = reverse.get(c);
            if (t != null && t != c) {
                if (sb == null) {
                    sb = new StringBuilder(text.length());
                    sb.append(text, 0, i);
                }
                sb.append(t.charValue());
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? text : sb.toString();
    }

    public String convert(String text) {
        if (text == null || text.isEmpty() || !ready) return text;
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character t = map.get(c);
            if (t != null && t != c) {
                if (sb == null) {
                    sb = new StringBuilder(text.length());
                    sb.append(text, 0, i);
                }
                sb.append(t.charValue());
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? text : sb.toString();
    }
}
