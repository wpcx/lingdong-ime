package org.lingdong.keyboard;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Offline pinyin dictionary loaded from assets/dict.txt.
 * Line format: syllable'syllable TAB word TAB weight, sorted by joined pinyin.
 * Supports exact match, prefix match, initials (jianpin) match,
 * whole-sentence segmentation via dynamic programming, fuzzy pinyin,
 * T9 nine-grid codes, next-word association and user-added words.
 */
public final class Dict {

    public static final class Candidate {
        public final String word;   // shown in the candidate bar
        public final String commit; // text actually committed
        public final int consumed;  // input letters consumed
        public final double score;
        // 0 sentence segmentation, 1 exact/user, 2 prefix, 3 initials
        public final int kind;

        Candidate(String word, int consumed, double score) {
            this(word, word, consumed, score, 1);
        }

        Candidate(String word, String commit, int consumed, double score) {
            this(word, commit, consumed, score, 1);
        }

        Candidate(String word, int consumed, double score, int kind) {
            this(word, word, consumed, score, kind);
        }

        Candidate(String word, String commit, int consumed, double score,
                  int kind) {
            this.word = word;
            this.commit = commit;
            this.consumed = consumed;
            this.score = score;
            this.kind = kind;
        }
    }

    private String[] pinyin = new String[0];   // joined, no apostrophes
    private String[] words = new String[0];
    private int[] weights = new int[0];
    private String[] initials = new String[0];
    private String[] t9 = new String[0];        // T9 digit code of pinyin
    private Integer[] byT9 = new Integer[0];    // indices sorted by T9 code
    private final Map<String, List<Integer>> byInitialsExact = new HashMap<>();
    private final Map<String, List<Integer>> byInitialsT9Exact = new HashMap<>();
    private final Map<String, List<Integer>> byFirstChar = new HashMap<>();
    private final Map<String, Integer> bestByT9 = new HashMap<>();
    private volatile boolean ready = false;
    private volatile boolean t9Ready = false;

    // user learning: word -> boost count, supplied by the service
    private Map<String, Integer> boost = new HashMap<>();
    // user-added words: pinyin -> words
    private Map<String, List<String>> userWords = new HashMap<>();

    public boolean isReady() {
        return ready;
    }

    public int size() {
        return words.length;
    }

    public void setBoost(Map<String, Integer> boost) {
        this.boost = boost;
    }

    public void setUserWords(Map<String, List<String>> userWords) {
        this.userWords = userWords;
    }

    public synchronized void load(Context ctx) {
        try {
            load(ctx.getAssets().open("dict.txt"));
        } catch (Exception e) {
        }
    }

    public synchronized void load(java.io.InputStream in) {
        if (ready) return;
        ArrayList<String> py = new ArrayList<>(420000);
        ArrayList<String> wd = new ArrayList<>(420000);
        ArrayList<Integer> wt = new ArrayList<>(420000);
        ArrayList<String> ini = new ArrayList<>(420000);
        Map<String, String> intern = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int t1 = line.indexOf('\t');
                int t2 = line.lastIndexOf('\t');
                if (t1 <= 0 || t2 <= t1) continue;
                String syl = line.substring(0, t1);
                String word = line.substring(t1 + 1, t2);
                int weight;
                try {
                    weight = Integer.parseInt(line.substring(t2 + 1));
                } catch (NumberFormatException e) {
                    continue;
                }
                StringBuilder joined = new StringBuilder(syl.length());
                StringBuilder init = new StringBuilder();
                boolean start = true;
                for (int i = 0; i < syl.length(); i++) {
                    char c = syl.charAt(i);
                    if (c == '\'') {
                        start = true;
                    } else {
                        joined.append(c);
                        if (start) {
                            init.append(c);
                            start = false;
                        }
                    }
                }
                py.add(joined.toString());
                wd.add(word);
                wt.add(weight);
                ini.add(init.toString());
            }
        } catch (Exception e) {
            // dictionary missing: keyboard still works for English/numbers
        }
        pinyin = py.toArray(new String[0]);
        words = wd.toArray(new String[0]);
        initials = ini.toArray(new String[0]);
        weights = new int[wt.size()];
        for (int i = 0; i < wt.size(); i++) weights[i] = wt.get(i);

        // 26-key pinyin is usable from here; T9, initials and association indexes
        // are built afterwards in the same background thread so the
        // keyboard becomes useful as early as possible.
        ready = true;
        buildSecondaryIndexes(intern);
    }

    /** T9 digit for a pinyin letter: abc=2 def=3 ghi=4 jkl=5 mno=6 pqrs=7 tuv=8 wxyz=9 */
    public static String toT9(String letters) {
        StringBuilder sb = new StringBuilder(letters.length());
        for (int i = 0; i < letters.length(); i++) {
            char c = letters.charAt(i);
            if (c >= 'a' && c <= 'c') sb.append('2');
            else if (c >= 'd' && c <= 'f') sb.append('3');
            else if (c >= 'g' && c <= 'i') sb.append('4');
            else if (c >= 'j' && c <= 'l') sb.append('5');
            else if (c >= 'm' && c <= 'o') sb.append('6');
            else if (c >= 'p' && c <= 's') sb.append('7');
            else if (c >= 't' && c <= 'v') sb.append('8');
            else if (c >= 'w' && c <= 'z') sb.append('9');
        }
        return sb.toString();
    }

    private void buildSecondaryIndexes(Map<String, String> intern) {
        t9 = new String[words.length];
        for (int i = 0; i < words.length; i++) {
            t9[i] = intern(intern, toT9(pinyin[i]));
            Integer best = bestByT9.get(t9[i]);
            if (best == null || weights[i] > weights[best]) {
                bestByT9.put(t9[i], i);
            }
            if (words[i].length() > 1) {
                addToIndex(byInitialsExact, initials[i], i);
                addToIndex(byInitialsT9Exact,
                        intern(intern, toT9(initials[i])), i);
                addToIndex(byFirstChar, words[i].substring(0, 1), i);
            }
        }
        byT9 = new Integer[words.length];
        for (int i = 0; i < byT9.length; i++) byT9[i] = i;
        Arrays.sort(byT9, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return t9[a].compareTo(t9[b]);
            }
        });
        t9Ready = true;
    }

    private static String intern(Map<String, String> intern, String s) {
        String existing = intern.get(s);
        if (existing != null) return existing;
        intern.put(s, s);
        return s;
    }

    private static void addToIndex(Map<String, List<Integer>> index,
                                   String key, int value) {
        List<Integer> list = index.get(key);
        if (list == null) {
            list = new ArrayList<>();
            index.put(key, list);
        }
        list.add(value);
    }

    private double scoreOf(int idx) {
        double s = Math.log(weights[idx] + 1.0);
        Integer b = boost.get(words[idx]);
        if (b != null) s += Math.min(b, 50) * 0.35;
        return s;
    }

    /** first index with pinyin >= key */
    private int lowerBound(String key) {
        int lo = 0, hi = pinyin.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (pinyin[mid].compareTo(key) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private int lowerBoundT9(String key) {
        int lo = 0, hi = byT9.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (t9[byT9[mid]].compareTo(key) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    /**
     * Candidates for the composing pinyin string.
     * Order: sentence segmentation (long input), user words, exact
     * matches, prefix matches, initials matches; each group by score.
     */
    public List<Candidate> query(String input, int limit) {
        ArrayList<Candidate> out = new ArrayList<>();
        if (!ready || input.isEmpty()) return out;
        HashSet<String> seen = new HashSet<>();

        // 1) user-added words first: they are what the user asked for
        addUserWords(input, false, out, seen);

        // 2) whole-sentence segmentation for longer input
        if (input.length() >= 5) {
            Candidate sentence = segment(input);
            if (sentence != null && seen.add(sentence.word)) out.add(sentence);
        }

        // 3) exact + prefix matches over joined pinyin
        PriorityQueue<Candidate> exact = topQueue(limit);
        PriorityQueue<Candidate> prefix = topQueue(limit);
        int start = lowerBound(input);
        for (int i = start; i < pinyin.length && pinyin[i].startsWith(input); i++) {
            double s = scoreOf(i);
            if (pinyin[i].length() == input.length()) {
                offer(exact, new Candidate(words[i], input.length(), s + 3.0), limit);
            } else {
                // prefer shorter completions slightly
                double ps = s - (pinyin[i].length() - input.length()) * 0.12;
                offer(prefix, new Candidate(words[i], input.length(), ps, 2), limit);
            }
        }
        drain(exact, out, seen);
        drain(prefix, out, seen);

        // 4) initials (jianpin) matches, e.g. "nh" -> ni hao
        if (input.length() >= 2 && out.size() < limit) {
            PriorityQueue<Candidate> ini = topQueue(limit);
            List<Integer> hits = byInitialsExact.get(input);
            if (hits != null) {
                for (int i : hits) {
                    offer(ini, new Candidate(words[i], input.length(),
                            scoreOf(i) - 1.5, 3), limit);
                }
            } else if (!t9Ready) {
                // initials index still building: exact scan fallback
                for (int i = 0; i < words.length; i++) {
                    if (words[i].length() > 1 && initials[i].equals(input)) {
                        offer(ini, new Candidate(words[i], input.length(),
                                scoreOf(i) - 1.5, 3), limit);
                    }
                }
            }
            drain(ini, out, seen);
        }

        if (out.size() > limit) return out.subList(0, limit);
        return out;
    }

    private void addUserWords(String input, boolean t9Mode,
                              List<Candidate> out, HashSet<String> seen) {
        if (userWords.isEmpty()) return;
        List<Candidate> exact = new ArrayList<>();
        List<Candidate> prefix = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : userWords.entrySet()) {
            String code = t9Mode ? toT9(e.getKey()) : e.getKey();
            if (!code.startsWith(input)) continue;
            for (String w : e.getValue()) {
                Candidate c = new Candidate(w, input.length(),
                        code.equals(input) ? 30.0 : 25.0);
                if (code.equals(input)) exact.add(c);
                else prefix.add(c);
            }
        }
        for (Candidate c : exact) if (seen.add(c.word)) out.add(c);
        for (Candidate c : prefix) if (seen.add(c.word)) out.add(c);
    }

    private static int mergeGroup(Candidate c) {
        // exact dictionary words beat glued-together segmentation
        switch (c.kind) {
            case 1:
                return 0;
            case 0:
                return 1;
            case 2:
                return 2;
            default:
                return 3;
        }
    }

    private static final Comparator<Candidate> MERGE_ORDER =
            new Comparator<Candidate>() {
                public int compare(Candidate a, Candidate b) {
                    int g = mergeGroup(a) - mergeGroup(b);
                    if (g != 0) return g;
                    return Double.compare(b.score, a.score);
                }
            };

    /** Merge several query results (double-pinyin / fuzzy readings) by score. */
    public List<Candidate> queryVariants(List<String> inputs, int limit,
                                         double penaltyPerVariant) {
        Map<String, Candidate> best = new LinkedHashMap<>();
        for (int v = 0; v < inputs.size(); v++) {
            double penalty = v == 0 ? 0 : penaltyPerVariant;
            for (Candidate c : query(inputs.get(v), limit)) {
                Candidate adjusted = new Candidate(c.word, c.commit, c.consumed,
                        c.score - penalty, c.kind);
                Candidate old = best.get(c.word);
                if (old == null || adjusted.score > old.score) {
                    best.put(c.word, adjusted);
                }
            }
        }
        List<Candidate> out = new ArrayList<>(best.values());
        Collections.sort(out, MERGE_ORDER);
        if (out.size() > limit) return out.subList(0, limit);
        return out;
    }

    // ---- fuzzy pinyin ----

    /**
     * Query with fuzzy-sound variants of the input merged in.
     * Flags select which confusions to allow; variant readings are
     * penalised so exact readings still win on ties.
     */
    public List<Candidate> queryFuzzy(String input, int limit,
                                      boolean zcs, boolean nl, boolean fh,
                                      boolean rl, boolean nasal) {
        if (input.length() < 2 || !(zcs || nl || fh || rl || nasal)) {
            return query(input, limit);
        }
        Map<String, Integer> depth = new LinkedHashMap<>();
        depth.put(input, 0);
        List<String> frontier = new ArrayList<>();
        frontier.add(input);
        for (int d = 1; d <= 2 && depth.size() < 24; d++) {
            List<String> next = new ArrayList<>();
            for (String s : frontier) {
                for (String v : fuzzyVariants(s, zcs, nl, fh, rl, nasal)) {
                    if (!depth.containsKey(v)) {
                        depth.put(v, d);
                        next.add(v);
                        if (depth.size() >= 24) break;
                    }
                }
                if (depth.size() >= 24) break;
            }
            frontier = next;
            if (frontier.isEmpty()) break;
        }
        Map<String, Candidate> best = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : depth.entrySet()) {
            double penalty = e.getValue() * 1.2;
            for (Candidate c : query(e.getKey(), limit)) {
                Candidate adjusted = new Candidate(c.word, c.commit, c.consumed,
                        c.score - penalty, c.kind);
                Candidate old = best.get(c.word);
                if (old == null || adjusted.score > old.score) {
                    best.put(c.word, adjusted);
                }
            }
        }
        List<Candidate> out = new ArrayList<>(best.values());
        Collections.sort(out, MERGE_ORDER);
        if (out.size() > limit) return out.subList(0, limit);
        return out;
    }

    private List<String> fuzzyVariants(String s, boolean zcs, boolean nl,
                                       boolean fh, boolean rl, boolean nasal) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        if (zcs) {
            replaceAll(out, s, "zh", "z");
            replaceAll(out, s, "ch", "c");
            replaceAll(out, s, "sh", "s");
            // z/c/s not already followed by h -> zh/ch/sh
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if ((c == 'z' || c == 'c' || c == 's')
                        && (i + 1 >= s.length() || s.charAt(i + 1) != 'h')) {
                    out.put(s.substring(0, i) + c + "h" + s.substring(i + 1), true);
                }
            }
        }
        if (nl) {
            swapLetter(out, s, 'n', 'l');
            swapLetter(out, s, 'l', 'n');
        }
        if (fh) {
            swapLetter(out, s, 'f', 'h');
            swapLetter(out, s, 'h', 'f');
        }
        if (rl) {
            swapLetter(out, s, 'r', 'l');
            swapLetter(out, s, 'l', 'r');
        }
        if (nasal) {
            replaceAll(out, s, "ang", "an");
            replaceAll(out, s, "eng", "en");
            replaceAll(out, s, "ing", "in");
            for (String pair : new String[]{"an", "en", "in"}) {
                int from = 0;
                while (true) {
                    int i = s.indexOf(pair, from);
                    if (i < 0) break;
                    int after = i + pair.length();
                    if (after >= s.length() || s.charAt(after) != 'g') {
                        out.put(s.substring(0, after) + "g" + s.substring(after), true);
                    }
                    from = i + 1;
                }
            }
        }
        out.remove(s);
        return new ArrayList<>(out.keySet());
    }

    private void replaceAll(Map<String, Boolean> out, String s,
                            String from, String to) {
        int idx = 0;
        while (true) {
            int i = s.indexOf(from, idx);
            if (i < 0) break;
            out.put(s.substring(0, i) + to + s.substring(i + from.length()), true);
            idx = i + 1;
        }
    }

    private void swapLetter(Map<String, Boolean> out, String s, char from, char to) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == from) {
                // final -n of an/en/in/un is not an initial; skip it for n/l
                if (from == 'n' && i > 0 && "aeiu".indexOf(s.charAt(i - 1)) >= 0
                        && (i + 1 >= s.length() || s.charAt(i + 1) == 'g')) {
                    continue;
                }
                out.put(s.substring(0, i) + to + s.substring(i + 1), true);
            }
        }
    }

    // ---- T9 nine-grid ----

    /** Candidates for a T9 digit sequence, e.g. "64426" -> ni hao. */
    public List<Candidate> queryT9(String digits, int limit) {
        ArrayList<Candidate> out = new ArrayList<>();
        if (!ready || digits.isEmpty()) return out;
        if (!t9Ready) {
            // indexes still building (first seconds after install):
            // exact-code scan so nine-grid already works
            PriorityQueue<Candidate> q = topQueue(limit);
            for (int i = 0; i < words.length; i++) {
                if (toT9(pinyin[i]).equals(digits)) {
                    offer(q, new Candidate(words[i], digits.length(),
                            scoreOf(i) + 3.0), limit);
                }
            }
            drain(q, out, new HashSet<String>());
            return out;
        }
        HashSet<String> seen = new HashSet<>();

        if (digits.length() >= 4) {
            Candidate sentence = segmentT9(digits);
            if (sentence != null && seen.add(sentence.word)) out.add(sentence);
        }
        addUserWords(digits, true, out, seen);

        PriorityQueue<Candidate> exact = topQueue(limit);
        PriorityQueue<Candidate> prefix = topQueue(limit);
        int start = lowerBoundT9(digits);
        for (int j = start; j < byT9.length; j++) {
            int i = byT9[j];
            String code = t9[i];
            if (!code.startsWith(digits)) break;
            double s = scoreOf(i);
            if (code.length() == digits.length()) {
                offer(exact, new Candidate(words[i], digits.length(), s + 3.0), limit);
            } else {
                double ps = s - (code.length() - digits.length()) * 0.12;
                offer(prefix, new Candidate(words[i], digits.length(), ps, 2), limit);
            }
        }
        // initials matches compete with exact matches: typing 64 should
        // surface 你好, not only single characters with code 64
        if (digits.length() >= 2) {
            List<Integer> hits = byInitialsT9Exact.get(digits);
            if (hits != null) {
                for (int i : hits) {
                    offer(exact, new Candidate(words[i], digits.length(),
                            scoreOf(i) + 4.0), limit);
                }
            }
        }
        drain(exact, out, seen);
        drain(prefix, out, seen);
        if (out.size() > limit) return out.subList(0, limit);
        return out;
    }

    private Candidate segmentT9(String digits) {
        int n = digits.length();
        double[] dp = new double[n + 1];
        int[] prev = new int[n + 1];
        int[] pick = new int[n + 1];
        Arrays.fill(dp, -1e18);
        dp[0] = 0;
        for (int i = 0; i < n; i++) {
            if (dp[i] <= -1e17) continue;
            int maxLen = Math.min(n, i + 12);
            for (int j = i + 2; j <= maxLen; j++) {
                Integer idx = bestByT9.get(digits.substring(i, j));
                if (idx == null) continue;
                double v = dp[i] + Math.log((Math.min(weights[idx], 2000000) + 1.0) / 3.0e7) - 0.3;
                if (v > dp[j]) {
                    dp[j] = v;
                    prev[j] = i;
                    pick[j] = idx;
                }
            }
        }
        if (dp[n] <= -1e17 || prev[n] == 0) return null;
        StringBuilder sb = new StringBuilder();
        ArrayList<String> parts = new ArrayList<>();
        for (int pos = n; pos > 0; pos = prev[pos]) {
            parts.add(words[pick[pos]]);
        }
        for (int i = parts.size() - 1; i >= 0; i--) sb.append(parts.get(i));
        return new Candidate(sb.toString(), n, 50.0, 0);
    }

    // ---- association (next-word prediction) ----

    /**
     * Words that continue the just-committed text. The candidate shows
     * the full phrase but commits only the suffix.
     */
    public List<Candidate> queryAssociation(String committed, int limit) {
        ArrayList<Candidate> out = new ArrayList<>();
        if (!ready || committed == null || committed.isEmpty()) return out;
        PriorityQueue<Candidate> q = topQueue(limit);
        List<Integer> pool = byFirstChar.get(committed.substring(0, 1));
        if (pool == null) {
            if (t9Ready) return out;
            pool = new ArrayList<>();
            for (int i = 0; i < words.length; i++) pool.add(i);
        }
        for (int i : pool) {
            String w = words[i];
            if (w.length() > committed.length()
                    && w.length() <= committed.length() + 3
                    && w.startsWith(committed)) {
                offer(q, new Candidate(w, w.substring(committed.length()),
                        0, scoreOf(i)), limit);
            }
        }
        drain(q, out, new HashSet<String>());
        return out;
    }

    private PriorityQueue<Candidate> topQueue(int limit) {
        return new PriorityQueue<Candidate>(Math.max(1, limit), new Comparator<Candidate>() {
            public int compare(Candidate a, Candidate b) {
                return Double.compare(a.score, b.score);
            }
        });
    }

    private void offer(PriorityQueue<Candidate> q, Candidate c, int limit) {
        if (q.size() < limit) {
            q.offer(c);
        } else if (limit > 0 && c.score > q.peek().score) {
            q.poll();
            q.offer(c);
        }
    }

    private void drain(PriorityQueue<Candidate> q, List<Candidate> out, HashSet<String> seen) {
        ArrayList<Candidate> tmp = new ArrayList<>(q);
        Collections.sort(tmp, new Comparator<Candidate>() {
            public int compare(Candidate a, Candidate b) {
                return Double.compare(b.score, a.score);
            }
        });
        for (Candidate c : tmp) {
            if (seen.add(c.word)) out.add(c);
        }
    }

    /** Best exact-match entry for a substring, or -1. */
    private int bestExact(String sub) {
        int start = lowerBound(sub);
        int best = -1;
        double bestScore = -1;
        for (int i = start; i < pinyin.length && i < start + 24 && pinyin[i].equals(sub); i++) {
            double s = scoreOf(i);
            if (s > bestScore) {
                bestScore = s;
                best = i;
            }
        }
        return best;
    }

    /** DP segmentation of the full input into dictionary words. */
    private Candidate segment(String input) {
        int n = input.length();
        double[] dp = new double[n + 1];
        int[] prev = new int[n + 1];
        int[] pick = new int[n + 1];
        Arrays.fill(dp, -1e18);
        dp[0] = 0;
        for (int i = 0; i < n; i++) {
            if (dp[i] <= -1e17) continue;
            int maxLen = Math.min(n, i + 24);
            for (int j = i + 1; j <= maxLen; j++) {
                int idx = bestExact(input.substring(i, j));
                if (idx < 0) continue;
                // log-probability style score: splitting into single
                // characters must not beat real words
                double v = dp[i] + Math.log((Math.min(weights[idx], 2000000) + 1.0) / 3.0e7) - 0.3;
                if (v > dp[j]) {
                    dp[j] = v;
                    prev[j] = i;
                    pick[j] = idx;
                }
            }
        }
        if (dp[n] <= -1e17 || prev[n] == 0) return null; // single word: exact match covers it
        StringBuilder sb = new StringBuilder();
        ArrayList<String> parts = new ArrayList<>();
        for (int pos = n; pos > 0; pos = prev[pos]) {
            parts.add(words[pick[pos]]);
        }
        for (int i = parts.size() - 1; i >= 0; i--) sb.append(parts.get(i));
        return new Candidate(sb.toString(), n, 50.0, 0);
    }
}
