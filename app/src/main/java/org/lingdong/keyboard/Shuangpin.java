package org.lingdong.keyboard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Double-pinyin (双拼) decoding: Xiaohe (小鹤) and Ziranma (自然码).
 * Each syllable is two keys: initial key + final key. zh/ch/sh sit on
 * v/i/u in both schemes. Decoding returns every full-pinyin reading
 * the key sequence can mean (a key can carry two finals, e.g. Xiaohe
 * "l" is iang or uang); the dictionary filters out readings that are
 * not real syllable sequences.
 */
public final class Shuangpin {

    public static final int OFF = 0;
    public static final int XIAOHE = 1;
    public static final int ZIRANMA = 2;

    // final key -> possible finals
    private static final Map<Character, String[]> XIAOHE_FINALS = new HashMap<>();
    private static final Map<Character, String[]> ZIRANMA_FINALS = new HashMap<>();
    // zero-initial syllables typed as a special pair
    private static final Map<String, String> ZERO = new HashMap<>();

    static {
        // Xiaohe: q=iu w=ei r=uan t=ue y=un o=o/uo p=ie s=ong/iong d=ai
        // f=en g=eng h=ang j=an k=ing/uai l=iang/uang z=ou x=ia/ua
        // c=ao v=ui/ü b=in n=iao m=ian, single vowels on their own keys
        put(XIAOHE_FINALS, 'q', "iu");
        put(XIAOHE_FINALS, 'w', "ei");
        put(XIAOHE_FINALS, 'e', "e");
        put(XIAOHE_FINALS, 'r', "uan", "van");
        put(XIAOHE_FINALS, 't', "ue", "ve");
        put(XIAOHE_FINALS, 'y', "un", "vn");
        put(XIAOHE_FINALS, 'u', "u");
        put(XIAOHE_FINALS, 'i', "i");
        put(XIAOHE_FINALS, 'o', "o", "uo");
        put(XIAOHE_FINALS, 'p', "ie");
        put(XIAOHE_FINALS, 'a', "a");
        put(XIAOHE_FINALS, 's', "ong", "iong");
        put(XIAOHE_FINALS, 'd', "ai");
        put(XIAOHE_FINALS, 'f', "en");
        put(XIAOHE_FINALS, 'g', "eng");
        put(XIAOHE_FINALS, 'h', "ang");
        put(XIAOHE_FINALS, 'j', "an");
        put(XIAOHE_FINALS, 'k', "ing", "uai");
        put(XIAOHE_FINALS, 'l', "iang", "uang");
        put(XIAOHE_FINALS, 'z', "ou");
        put(XIAOHE_FINALS, 'x', "ia", "ua");
        put(XIAOHE_FINALS, 'c', "ao");
        put(XIAOHE_FINALS, 'v', "ui", "v");
        put(XIAOHE_FINALS, 'b', "in");
        put(XIAOHE_FINALS, 'n', "iao");
        put(XIAOHE_FINALS, 'm', "ian");

        // Ziranma: q=iu w=ia/ua e=e/er r=uan t=ue y=ing/uai o=o/uo
        // p=un s=ong/iong d=iang/uang f=en g=eng h=ang j=an k=ao l=ai
        // z=ei x=ie c=iao v=ui/ü b=ou n=in m=ian
        put(ZIRANMA_FINALS, 'q', "iu");
        put(ZIRANMA_FINALS, 'w', "ia", "ua");
        put(ZIRANMA_FINALS, 'e', "e", "er");
        put(ZIRANMA_FINALS, 'r', "uan", "van");
        put(ZIRANMA_FINALS, 't', "ue", "ve");
        put(ZIRANMA_FINALS, 'y', "ing", "uai");
        put(ZIRANMA_FINALS, 'u', "u");
        put(ZIRANMA_FINALS, 'i', "i");
        put(ZIRANMA_FINALS, 'o', "o", "uo");
        put(ZIRANMA_FINALS, 'p', "un", "vn");
        put(ZIRANMA_FINALS, 'a', "a");
        put(ZIRANMA_FINALS, 's', "ong", "iong");
        put(ZIRANMA_FINALS, 'd', "iang", "uang");
        put(ZIRANMA_FINALS, 'f', "en");
        put(ZIRANMA_FINALS, 'g', "eng");
        put(ZIRANMA_FINALS, 'h', "ang");
        put(ZIRANMA_FINALS, 'j', "an");
        put(ZIRANMA_FINALS, 'k', "ao");
        put(ZIRANMA_FINALS, 'l', "ai");
        put(ZIRANMA_FINALS, 'z', "ei");
        put(ZIRANMA_FINALS, 'x', "ie");
        put(ZIRANMA_FINALS, 'c', "iao");
        put(ZIRANMA_FINALS, 'v', "ui", "v");
        put(ZIRANMA_FINALS, 'b', "ou");
        put(ZIRANMA_FINALS, 'n', "in");
        put(ZIRANMA_FINALS, 'm', "ian");

        ZERO.put("aa", "a");
        ZERO.put("oo", "o");
        ZERO.put("ee", "e");
        ZERO.put("ai", "ai");
        ZERO.put("ei", "ei");
        ZERO.put("ao", "ao");
        ZERO.put("ou", "ou");
        ZERO.put("an", "an");
        ZERO.put("en", "en");
        ZERO.put("er", "er");
        ZERO.put("ah", "ang");
        ZERO.put("eg", "eng");
    }

    private Shuangpin() {
    }

    private static void put(Map<Character, String[]> map, char key, String... finals) {
        map.put(key, finals);
    }

    private static String initialOf(char key) {
        switch (key) {
            case 'v':
                return "zh";
            case 'i':
                return "ch";
            case 'u':
                return "sh";
            default:
                return String.valueOf(key);
        }
    }

    /** Possible syllables for one key pair. */
    private static List<String> syllables(char first, char second, int scheme) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String zero = ZERO.get("" + first + second);
        if (zero != null) out.add(zero);
        Map<Character, String[]> finals =
                scheme == ZIRANMA ? ZIRANMA_FINALS : XIAOHE_FINALS;
        String[] fs = finals.get(second);
        if (fs == null) return new ArrayList<>(out);
        // a/e/o never carry an initial; those pairs are zero-initial only
        if (first == 'a' || first == 'e' || first == 'o') {
            return new ArrayList<>(out);
        }
        String initial = initialOf(first);
        for (String f : fs) {
            out.add(initial + f);
            // j/q/x/y + ü is written ju/qu/xu/yu in the dictionary
            if (f.equals("v") && "jqxy".indexOf(first) >= 0) {
                out.add(initial + "u");
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * Decode a double-pinyin key sequence into full-pinyin readings.
     * An odd trailing key is a bare initial (prefix search).
     */
    public static List<String> decode(String input, int scheme) {
        List<String> result = new ArrayList<>();
        if (input == null || input.isEmpty()) return result;
        result.add("");
        int i = 0;
        while (i + 1 < input.length()) {
            List<String> syl = syllables(input.charAt(i), input.charAt(i + 1), scheme);
            if (syl.isEmpty()) return new ArrayList<>();
            LinkedHashSet<String> next = new LinkedHashSet<>();
            for (String prefix : result) {
                for (String s : syl) {
                    next.add(prefix + s);
                    if (next.size() >= 32) break;
                }
                if (next.size() >= 32) break;
            }
            result = new ArrayList<>(next);
            i += 2;
        }
        if (i < input.length()) {
            char key = input.charAt(i);
            String initial = (key == 'a' || key == 'e' || key == 'o')
                    ? String.valueOf(key) : initialOf(key);
            List<String> next = new ArrayList<>();
            for (String prefix : result) next.add(prefix + initial);
            result = next;
        }
        return result;
    }
}
