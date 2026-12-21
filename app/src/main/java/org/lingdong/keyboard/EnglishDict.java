package org.lingdong.keyboard;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Offline English word list (assets/english.txt, most frequent first)
 * with prefix completion, one-edit correction and user-learned words.
 */
public final class EnglishDict {

    private final Map<String, Integer> weights = new HashMap<>();
    private final List<String> sorted = new ArrayList<>();
    private Map<String, Integer> learned = new HashMap<>();
    private volatile boolean ready = false;

    public void setLearned(Map<String, Integer> learned) {
        this.learned = learned;
    }

    public synchronized void load(Context ctx) {
        try {
            load(ctx.getAssets().open("english.txt"));
        } catch (Exception e) {
        }
    }

    public synchronized void load(InputStream in) {
        if (ready) return;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int t = line.lastIndexOf('\t');
                if (t <= 0) continue;
                try {
                    weights.put(line.substring(0, t),
                            Integer.parseInt(line.substring(t + 1)));
                } catch (NumberFormatException e) {
                }
            }
        } catch (Exception e) {
        }
        sorted.addAll(weights.keySet());
        Collections.sort(sorted);
        ready = true;
    }

    private double scoreOf(String word) {
        Integer w = weights.get(word);
        double s = w == null ? 0 : Math.log(w + 1.0);
        Integer l = learned.get(word);
        if (l != null) s += 3.0 + Math.min(l, 20) * 0.3;
        return s;
    }

    /** Completions and corrections for the word being typed. */
    public List<Dict.Candidate> query(String input, int limit) {
        List<Dict.Candidate> out = new ArrayList<>();
        if (input == null || input.isEmpty()) return out;
        String lower = input.toLowerCase();
        HashSet<String> seen = new HashSet<>();
        List<Dict.Candidate> pool = new ArrayList<>();

        if (ready) {
            int start = Collections.binarySearch(sorted, lower);
            if (start < 0) start = -start - 1;
            for (int i = start; i < sorted.size(); i++) {
                String w = sorted.get(i);
                if (!w.startsWith(lower)) break;
                double s = scoreOf(w) + (w.equals(lower) ? 5.0 : 0);
                pool.add(new Dict.Candidate(w, input.length(), s));
            }
        }
        for (String w : learned.keySet()) {
            if (w.startsWith(lower)) {
                pool.add(new Dict.Candidate(w, input.length(),
                        scoreOf(w) + (w.equals(lower) ? 5.0 : 0)));
            }
        }

        // one-edit corrections when completions are thin
        if (pool.size() < 3 && lower.length() >= 3 && ready) {
            for (String variant : edits(lower)) {
                if (weights.containsKey(variant) || learned.containsKey(variant)) {
                    pool.add(new Dict.Candidate(variant, input.length(),
                            scoreOf(variant) - 1.0));
                }
            }
        }

        Collections.sort(pool, new Comparator<Dict.Candidate>() {
            public int compare(Dict.Candidate a, Dict.Candidate b) {
                return Double.compare(b.score, a.score);
            }
        });
        for (Dict.Candidate c : pool) {
            if (seen.add(c.word)) out.add(c);
            if (out.size() >= limit) break;
        }
        return out;
    }

    private static String t9Of(String w) {
        StringBuilder sb = new StringBuilder(w.length());
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c >= 'a' && c <= 'c') sb.append('2');
            else if (c >= 'd' && c <= 'f') sb.append('3');
            else if (c >= 'g' && c <= 'i') sb.append('4');
            else if (c >= 'j' && c <= 'l') sb.append('5');
            else if (c >= 'm' && c <= 'o') sb.append('6');
            else if (c >= 'p' && c <= 's') sb.append('7');
            else if (c >= 't' && c <= 'v') sb.append('8');
            else if (c >= 'w' && c <= 'z') sb.append('9');
            else return null;
        }
        return sb.toString();
    }

    /** English nine-grid: words whose T9 sequence starts with digits. */
    public List<Dict.Candidate> queryT9(String digits, int limit) {
        List<Dict.Candidate> pool = new ArrayList<>();
        if (digits == null || digits.isEmpty()) return pool;
        if (ready) {
            for (String w : sorted) {
                if (w.length() < digits.length()) continue;
                String t = t9Of(w);
                if (t != null && t.startsWith(digits)) {
                    double sc = scoreOf(w)
                            + (w.length() == digits.length() ? 5.0 : 0);
                    pool.add(new Dict.Candidate(w, digits.length(), sc));
                }
            }
        }
        for (String w : learned.keySet()) {
            String t = t9Of(w);
            if (t != null && t.startsWith(digits)) {
                pool.add(new Dict.Candidate(w, digits.length(),
                        scoreOf(w) + (w.length() == digits.length() ? 5.0 : 0)));
            }
        }
        Collections.sort(pool, new Comparator<Dict.Candidate>() {
            public int compare(Dict.Candidate a, Dict.Candidate b) {
                return Double.compare(b.score, a.score);
            }
        });
        List<Dict.Candidate> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        for (Dict.Candidate c : pool) {
            if (seen.add(c.word)) out.add(c);
            if (out.size() >= limit) break;
        }
        return out;
    }

    /** All strings one edit (delete/transpose/replace/insert) away. */
    private List<String> edits(String w) {
        HashSet<String> out = new HashSet<>();
        int n = w.length();
        for (int i = 0; i < n; i++) {
            out.add(w.substring(0, i) + w.substring(i + 1));
        }
        for (int i = 0; i + 1 < n; i++) {
            out.add(w.substring(0, i) + w.charAt(i + 1) + w.charAt(i)
                    + w.substring(i + 2));
        }
        for (int i = 0; i < n; i++) {
            for (char c = 'a'; c <= 'z'; c++) {
                if (c != w.charAt(i)) {
                    out.add(w.substring(0, i) + c + w.substring(i + 1));
                }
            }
        }
        for (int i = 0; i <= n; i++) {
            for (char c = 'a'; c <= 'z'; c++) {
                out.add(w.substring(0, i) + c + w.substring(i));
            }
        }
        return new ArrayList<>(out);
    }
}
