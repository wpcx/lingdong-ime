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
    private float[] logWeights = new float[0];
    private String[] initials = new String[0];
    private String[] t9 = new String[0];        // T9 digit code of pinyin
    private Integer[] byT9 = new Integer[0];    // indices sorted by T9 code
    private final Map<String, List<Integer>> byInitialsExact = new HashMap<>();
    private final Map<String, List<Integer>> byInitialsT9Exact = new HashMap<>();
    private final Map<String, List<Integer>> byFirstChar = new HashMap<>();
    private final Map<String, Integer> bestByT9 = new HashMap<>();
    // top-3 entries per short T9 code (<=4 digits, one syllable):
    // beam segmentation must see homophones （吧 vs 把）, not only
    // the single heaviest entry per digit substring.
    private final Map<String, int[]> topByT9Short = new HashMap<>();
    private final Map<String, Integer> bestByInitialsT9 = new HashMap<>();
    private final Map<String, String> charPinyin = new HashMap<>();
    private final Map<String, Integer> bigram = new HashMap<>();
    private final Map<String, Integer> trigram = new HashMap<>();
    // all pinyin syllables occurring in the dictionary (for the
    // nine-grid left-column syllable options, iFlytek style)
    private static final String SYLLABLES = "a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu ca cai can cang cao ce cei cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo";
    private final Map<String, Integer> syllableWeights = new HashMap<>();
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
        // Collocation tables first: t9Ready flips true inside the
        // dictionary load, and sentence segmentation reads these
        // maps from the main thread. Loading them afterwards left
        // a window of concurrent HashMap read/write.
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                ctx.getAssets().open("bigram.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] parts = line.split("\t");
                if (parts.length == 3) {
                    bigram.put(parts[0] + "\u0001" + parts[1],
                            Integer.parseInt(parts[2]));
                }
            }
        } catch (Exception e) {
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                ctx.getAssets().open("trigram.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] parts = line.split("\t");
                if (parts.length == 4) {
                    trigram.put(parts[0] + "\u0001" + parts[1] + "\u0001" + parts[2],
                            Integer.parseInt(parts[3]));
                }
            }
        } catch (Exception e) {
        }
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
        logWeights = new float[wt.size()];
        for (int i = 0; i < wt.size(); i++) {
            weights[i] = wt.get(i);
            logWeights[i] = (float) Math.log(weights[i] + 1.0);
        }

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
            if (t9[i].length() <= 4) {
                int[] top = topByT9Short.get(t9[i]);
                if (top == null) {
                    top = new int[]{-1, -1, -1};
                    topByT9Short.put(t9[i], top);
                }
                for (int k = 0; k < 3; k++) {
                    if (top[k] < 0 || weights[i] > weights[top[k]]) {
                        System.arraycopy(top, k, top, k + 1, 2 - k);
                        top[k] = i;
                        break;
                    }
                }
            }
            if (words[i].length() > 1) {
                addToIndex(byInitialsExact, initials[i], i);
                String iniCode = intern(intern, toT9(initials[i]));
                addToIndex(byInitialsT9Exact, iniCode, i);
                Integer bestIni = bestByInitialsT9.get(iniCode);
                if (bestIni == null || weights[i] > weights[bestIni]) {
                    bestByInitialsT9.put(iniCode, i);
                }
                addToIndex(byFirstChar, words[i].substring(0, 1), i);
            }
        }
        for (int i = 0; i < words.length; i++) {
            if (words[i].length() == 1) {
                String existing = charPinyin.get(words[i]);
                if (existing == null) charPinyin.put(words[i], pinyin[i]);
                Integer w = syllableWeights.get(pinyin[i]);
                if (w == null || weights[i] > w) {
                    syllableWeights.put(pinyin[i], weights[i]);
                }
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
        // Called for every prefix-scan hit (tens of thousands for a
        // one/two-digit T9 input): keep it allocation- and log-free
        // so a keystroke cannot stall the main thread and leave a
        // stale candidate frame on screen.
        double s = idx < logWeights.length ? logWeights[idx]
                : Math.log(weights[idx] + 1.0);
        if (!boost.isEmpty()) {
            Integer b = boost.get(words[idx]);
            if (b != null) s += Math.min(b, 50) * 0.35;
        }
        return s;
    }

    /** True if a candidate with this score would enter the queue. */
    private static boolean wouldEnter(PriorityQueue<Candidate> q,
                                      double score, int limit) {
        return q.size() < limit
                || (limit > 0 && score > q.peek().score);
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
        // 精确匹配和前缀匹配合并排序：没打完编码时高频词也能靠前，
        // 精确匹配带加分保持优先
        PriorityQueue<Candidate> exact = topQueue(limit);
        PriorityQueue<Candidate> prefix = exact;
        int start = lowerBound(input);
        for (int i = start; i < pinyin.length && pinyin[i].startsWith(input); i++) {
            double s = scoreOf(i);
            if (pinyin[i].length() == input.length()) {
                if (wouldEnter(exact, s + 3.0, limit)) {
                    offer(exact, new Candidate(words[i], input.length(), s + 3.0), limit);
                }
            } else {
                // prefer shorter completions slightly
                double ps = s - (pinyin[i].length() - input.length()) * 0.12;
                if (wouldEnter(prefix, ps, limit)) {
                    offer(prefix, new Candidate(words[i], input.length(), ps, 2), limit);
                }
            }
        }
        drain(exact, out, seen);

        // 4) initials (jianpin) matches, e.g. "nh" -> ni hao
        if (input.length() >= 2 && out.size() < limit) {
            PriorityQueue<Candidate> ini = topQueue(limit);
            // byInitialsExact is filled by the load thread; only
            // read it once the secondary indexes are complete.
            List<Integer> hits = t9Ready ? byInitialsExact.get(input) : null;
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

        // Scan exact/prefix matches first so sentence candidates can
        // be suppressed when a real word already matches the whole
        // digit string (e.g. 486943 或者, 5478 例如): glued-together
        // segmentations such as 或有很多 / 结构失调 only add noise
        // in front of the exact homophones.
        PriorityQueue<Candidate> exact = topQueue(limit);
        PriorityQueue<Candidate> exactLow = topQueue(limit);
        PriorityQueue<Candidate> prefix = topQueue(limit);
        boolean hasExactWord = false;
        int start = lowerBoundT9(digits);
        for (int j = start; j < byT9.length; j++) {
            int i = byT9[j];
            String code = t9[i];
            if (!code.startsWith(digits)) break;
            double s = scoreOf(i);
            if (code.length() == digits.length()) {
                if (words[i].length() >= 2 || weights[i] >= 1000) {
                    hasExactWord = true;
                }
                // Low-frequency / rare exact matches sink below the
                // relevant candidates instead of crowding the front
                // (e.g. 泥蚶 for 64426, 呒/㕶 for a single 6 key).
                // They stay in the list, reachable by expanding;
                // locking a syllable still lists every homophone.
                if (weights[i] >= 500 || boost.containsKey(words[i])) {
                    if (wouldEnter(exact, s + 3.0, limit)) {
                        offer(exact, new Candidate(words[i], digits.length(),
                                s + 3.0), limit);
                    }
                } else if (wouldEnter(exactLow, s + 3.0, limit)) {
                    offer(exactLow, new Candidate(words[i], digits.length(),
                            s + 3.0), limit);
                }
            } else {
                double ps = s - (code.length() - digits.length()) * 0.30;
                int longWord = words[i].length() - (digits.length() / 2 + 2);
                if (longWord > 0) ps -= longWord * 0.8;
                if (wouldEnter(prefix, ps, limit)) {
                    offer(prefix, new Candidate(words[i], digits.length(), ps, 2), limit);
                }
            }
        }

        if (digits.length() >= 4 && !hasExactWord) {
            // Initials-assembled sentences (one digit per
            // syllable initial) are only a fallback for pure
            // jianpin input. On short input with strong real
            // prefix words they are pure noise jumping the
            // queue: 94269 (xianz, wanting 现在) offered
            // 只会并没有 / 中关村没有 ahead of 消息/现在
            // (Bbb: 九键乱窜). Exact-syllable segmentation
            // stays; initials assembly needs a longer input
            // or no strong prefix candidate to compete with.
            double prefixTop = -1e9;
            for (Candidate c : prefix) {
                if (c.score > prefixTop) prefixTop = c.score;
            }
            boolean allowInitials = digits.length() >= 7
                    || prefixTop < 10.0;
            int sentenceCount = 0;
            for (Candidate sentence
                    : segmentT9Top(digits, 16, allowInitials)) {
                if (sentenceCount >= 3) break;
                if (seen.add(sentence.word)) {
                    out.add(sentence);
                    sentenceCount++;
                }
            }
        }
        addUserWords(digits, true, out, seen);

        // Initials (jianpin) matches: only words whose character
        // count matches the digit count (one digit per syllable)
        // and that are reasonably common, heavily penalised and
        // merged with prefix matches. Long phrases that merely
        // share initials with the input (结构失调 for 5478) must
        // not jump ahead of real candidates.
        if (digits.length() >= 2 && digits.length() <= 6) {
            List<Integer> hits = byInitialsT9Exact.get(digits);
            if (hits != null) {
                for (int i : hits) {
                    if (words[i].length() != digits.length()) continue;
                    if (weights[i] < 10000
                            && !boost.containsKey(words[i])) continue;
                    offer(prefix, new Candidate(words[i], digits.length(),
                            scoreOf(i) - 3.0, 3), limit);
                }
            }
        }
        drain(exact, out, seen);
        // Prefix/initials next, but reserve room so the demoted
        // low-frequency exact matches remain reachable by expanding.
        ArrayList<Candidate> merged = new ArrayList<>();
        drain(prefix, merged, seen);
        ArrayList<Candidate> low = new ArrayList<>();
        drain(exactLow, low, seen);
        int mergedFront = Math.min(merged.size(), 100);
        for (int i = 0; i < mergedFront; i++) out.add(merged.get(i));
        out.addAll(low);
        for (int i = mergedFront; i < merged.size(); i++) {
            out.add(merged.get(i));
        }
        if (out.size() > limit) return out.subList(0, limit);
        return out;
    }

    /**
     * Syllable options for the nine-grid left column: syllables whose
     * T9 code is a prefix of the input (e.g. 64426 -> ni, mi), plus
     * the single letters on the first key (m, n, o).
     */
    public List<String> t9Syllables(String digits) {
        List<String> out = new ArrayList<>();
        if (digits == null || digits.isEmpty()) return out;
        List<String> syl = new ArrayList<>();
        for (String s : SYLLABLES.split(" ")) {
            if (s.length() >= 2 && digits.startsWith(toT9(s))) syl.add(s);
        }
        Collections.sort(syl, new Comparator<String>() {
            public int compare(String a, String b) {
                if (a.length() != b.length()) {
                    return Integer.compare(b.length(), a.length());
                }
                int wa = t9Ready && syllableWeights.containsKey(a)
                        ? syllableWeights.get(a) : 0;
                int wb = t9Ready && syllableWeights.containsKey(b)
                        ? syllableWeights.get(b) : 0;
                return Integer.compare(wb, wa);
            }
        });
        out.addAll(syl);
        String first = "2abc 3def 4ghi 5jkl 6mno 7pqrs 8tuv 9wxyz";
        for (String group : first.split(" ")) {
            if (group.charAt(0) == digits.charAt(0)) {
                for (int i = 1; i < group.length(); i++) {
                    String letter = group.substring(i, i + 1);
                    if (!out.contains(letter)) out.add(letter);
                }
            }
        }
        return out.size() > 5 ? out.subList(0, 5) : out;
    }

    /** T9 candidates whose pinyin starts with the confirmed syllables. */
    public List<Candidate> queryT9PinyinPrefix(String digits,
            String pinyinPrefix, int limit) {
        ArrayList<Candidate> out = new ArrayList<>();
        if (!ready || digits.isEmpty()) return out;
        PriorityQueue<Candidate> q = topQueue(limit);
        if (t9Ready) {
            int start = lowerBoundT9(digits);
            for (int j = start; j < byT9.length; j++) {
                int i = byT9[j];
                if (!t9[i].startsWith(digits)) break;
                if (pinyin[i].startsWith(pinyinPrefix)) {
                    double sc = scoreOf(i)
                            + (t9[i].length() == digits.length() ? 3.0 : 0);
                    offer(q, new Candidate(words[i], digits.length(), sc),
                            limit);
                }
            }
        }
        drain(q, out, new HashSet<String>());
        return out;
    }

    /**
     * Pinyin for display is always plain letters plus the '
     * segment separator - never tone marks (Bbb: 拼音不用加声调
     * 符号). The bundled dictionary is already plain a-z, so
     * this is a defensive strip for any future data source:
     * toned vowels collapse to their base letter, ü to v
     * (the dictionary convention, e.g. nv for 女).
     */
    public static String plainPinyin(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case 'ā': case 'á': case 'ǎ': case 'à': case 'Ā':
                case 'Á': case 'Ǎ': case 'À': sb.append('a'); break;
                case 'ē': case 'é': case 'ě': case 'è': case 'Ē':
                case 'É': case 'Ě': case 'È': sb.append('e'); break;
                case 'ī': case 'í': case 'ǐ': case 'ì': case 'Ī':
                case 'Í': case 'Ǐ': case 'Ì': sb.append('i'); break;
                case 'ō': case 'ó': case 'ǒ': case 'ò': case 'Ō':
                case 'Ó': case 'Ǒ': case 'Ò': sb.append('o'); break;
                case 'ū': case 'ú': case 'ǔ': case 'ù': case 'Ū':
                case 'Ú': case 'Ǔ': case 'Ù': sb.append('u'); break;
                case 'ǖ': case 'ǘ': case 'ǚ': case 'ǜ': case 'ü':
                case 'Ǖ': case 'Ǘ': case 'Ǚ': case 'Ǜ': case 'Ü':
                    sb.append('v'); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    /** True if s is non-empty plain a-z pinyin letters. */
    private static boolean isPlainLetters(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') return false;
        }
        return true;
    }

    /** Pinyin of a word or phrase, for display above candidates. */
    public String pinyinOf(String word) {
        // byFirstChar/charPinyin are built by the load thread;
        // reading them mid-build is concurrent HashMap access.
        if (word == null || word.isEmpty() || !t9Ready) return "";
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        while (pos < word.length()) {
            String bestPy = null;
            int bestLen = 0;
            List<Integer> pool = byFirstChar.get(word.substring(pos, pos + 1));
            if (pool != null) {
                for (int i : pool) {
                    // The extended dictionary's entries carry
                    // "100" in the pinyin column (no real
                    // pinyin); longest-match must not pick
                    // them or the pinyin row shows e.g.
                    // 100'men'yi'qi for 明天我们一起.
                    if (words[i].length() > bestLen
                            && isPlainLetters(pinyin[i])
                            && word.startsWith(words[i], pos)) {
                        bestPy = pinyin[i];
                        bestLen = words[i].length();
                    }
                }
            }
            if (bestPy == null) {
                bestPy = charPinyin.get(word.substring(pos, pos + 1));
                if (bestPy == null || !isPlainLetters(bestPy)) break;
                bestLen = 1;
            }
            sb.append(segmentLetters(bestPy)).append('\'');
            pos += bestLen;
        }
        return pos == word.length()
                ? plainPinyin(sb.substring(0, sb.length() - 1)) : "";
    }

    /** Split a pinyin string into syllables with apostrophes. */
    public String segmentLetters(String py) {
        int n = py.length();
        double[] dp = new double[n + 1];
        int[] from = new int[n + 1];
        java.util.Arrays.fill(dp, -1e18);
        dp[0] = 0;
        for (int i = 0; i < n; i++) {
            if (dp[i] < -1e17) continue;
            for (int len = 1; len <= 6 && i + len <= n; len++) {
                String syl = py.substring(i, i + len);
                if (!SYLLABLES.contains(syl)) continue;
                double v = dp[i] + len * len - (len == 1 ? 4 : 0);
                if (v > dp[i + len]) { dp[i + len] = v; from[i + len] = i; }
            }
        }
        if (dp[n] < -1e17) return py;
        StringBuilder sb = new StringBuilder();
        int pos = n;
        java.util.List<String> parts = new java.util.ArrayList<>();
        while (pos > 0) { parts.add(0, py.substring(from[pos], pos)); pos = from[pos]; }
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('\'');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /** Segmented pinyin for display, e.g. 7487832 -> shu'ru'fa. */
    public String t9PinyinDisplay(String digits) {
        if (digits == null || digits.isEmpty()) return "";
        // syllableWeights is filled by the load thread; reading
        // it mid-build is concurrent HashMap access. Returning
        // the digits makes the service hide the pinyin row
        // until the indexes are ready.
        if (!t9Ready) return digits;
        int n = digits.length();
        double[] dp = new double[n + 1];
        int[] prev = new int[n + 1];
        String[] pick = new String[n + 1];
        Arrays.fill(dp, -1e18);
        dp[0] = 0;
        String[] syls = SYLLABLES.split(" ");
        for (int i = 0; i < n; i++) {
            if (dp[i] <= -1e17) continue;
            for (String syl : syls) {
                String code = toT9(syl);
                int j = i + code.length();
                if (j > n || !digits.startsWith(code, i)) continue;
                Integer w = syllableWeights.get(syl);
                double v = dp[i] + Math.log((w == null ? 0 : w) + 1.0) - 0.5
                        - (syl.length() == 1 ? 6.0 : 0);
                if (v > dp[j]) {
                    dp[j] = v;
                    prev[j] = i;
                    pick[j] = syl;
                }
            }
        }
        if (dp[n] <= -1e17) return digits;
        ArrayList<String> parts = new ArrayList<>();
        for (int pos = n; pos > 0; pos = prev[pos]) {
            parts.add(plainPinyin(pick[pos]));
        }
        StringBuilder sb = new StringBuilder();
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (sb.length() > 0) sb.append('\'');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /** T9 candidates restricted to words starting with a syllable. */
    public List<Candidate> queryT9Syllable(String digits, String syllable,
            int limit) {
        ArrayList<Candidate> out = new ArrayList<>();
        if (!ready || digits.isEmpty()) return out;
        PriorityQueue<Candidate> q = topQueue(limit);
        if (t9Ready) {
            int start = lowerBoundT9(digits);
            for (int j = start; j < byT9.length; j++) {
                int i = byT9[j];
                if (!t9[i].startsWith(digits)) break;
                if (pinyin[i].startsWith(syllable)) {
                    double sc = scoreOf(i)
                            + (t9[i].length() == digits.length() ? 3.0 : 0);
                    offer(q, new Candidate(words[i], digits.length(), sc),
                            limit);
                }
            }
        } else {
            for (int i = 0; i < words.length; i++) {
                if (toT9(pinyin[i]).startsWith(digits)
                        && pinyin[i].startsWith(syllable)) {
                    offer(q, new Candidate(words[i], digits.length(),
                            scoreOf(i)), limit);
                }
            }
        }
        drain(q, out, new HashSet<String>());
        return out;
    }

    private Candidate greedySegmentT9(String digits) {
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        while (pos < digits.length()) {
            Integer best = null;
            int bestLen = 0;
            int maxLen = Math.min(digits.length(), pos + 12);
            for (int j = pos + 2; j <= maxLen; j++) {
                Integer idx = bestByT9.get(digits.substring(pos, j));
                if (idx != null) {
                    best = idx;
                    bestLen = j - pos;
                }
            }
            if (best == null) {
                // 退到单音节最佳字
                for (int j = pos + 1; j <= Math.min(digits.length(), pos + 4); j++) {
                    Integer idx = bestByT9.get(digits.substring(pos, j));
                    if (idx != null) {
                        best = idx;
                        bestLen = j - pos;
                    }
                }
            }
            if (best == null) return sb.length() > 0
                    ? new Candidate(sb.toString(), pos, 40.0, 0) : null;
            sb.append(words[best]);
            pos += bestLen;
        }
        return sb.length() > 0
                ? new Candidate(sb.toString(), digits.length(), 40.0, 0)
                : null;
    }

    private List<Candidate> segmentT9Top(String digits, int topK,
                                         boolean allowInitials) {
        // Exact syllable segmentation first. Initials-based segments
        // (e.g. 结构+失调 for 5478, 或+有很多 for 486943) are only a
        // fallback for pure jianpin input that cannot be segmented
        // into real syllables at all; mixing them into the same beam
        // filled candidate slots 2-3 with unrelated glued phrases.
        List<Candidate> exact = segmentT9Beam(digits, topK, false);
        if (!exact.isEmpty()) return exact;
        if (!allowInitials) return exact;
        return segmentT9Beam(digits, topK, true);
    }

    private List<Candidate> segmentT9Beam(String digits, int topK,
                                          boolean allowInitials) {
        int n = digits.length();
        // beam search: keep topK partial sentences per position
        List<List<Object[]>> beam = new ArrayList<>();
        for (int i = 0; i <= n; i++) beam.add(new ArrayList<>());
        beam.get(0).add(new Object[]{0.0, "", "", ""});
        String func = "的了是在和有我他她它们这那不也就都而及与或但如果因为所以";
        for (int i = 0; i < n; i++) {
            if (beam.get(i).isEmpty()) continue;
            int maxLen = Math.min(n, i + 12);
            for (int j = i + 1; j <= maxLen; j++) {
                String sub = digits.substring(i, j);
                Integer bestIdx = bestByT9.get(sub);
                // Homophone alternatives only for the FINAL segment:
                // mid-sentence alternatives destabilise the beam
                // （我们的每一天 -> 我们得每一天）, while the final
                // syllable is where 把/吧-style mistakes happen and
                // bigram context can judge them.
                // Only rescue a grammatically impossible ending
                // （把/被/和...): introducing final homophones
                // unconditionally crowds the top-3 with variants
                // （我巴蜀给他/她/它 pushing out 我把书给他）.
                int[] altIdx = (j == n && sub.length() <= 4
                        && bestIdx != null
                        && cannotEndSentence(words[bestIdx]))
                        ? topByT9Short.get(sub) : null;
                Integer ini = allowInitials && j - i >= 2
                        ? bestByInitialsT9.get(sub) : null;
                if (ini != null && (words[ini].length() != j - i
                        || weights[ini] < 10000)) {
                    ini = null;
                }
                for (Object[] state : beam.get(i)) {
                    double base = (Double) state[0];
                    String text = (String) state[1];
                    String last = (String) state[2];
                    String prev = (String) state[3];
                    for (int alt = 0; alt < 3; alt++) {
                    Integer idx = altIdx != null
                            ? (altIdx[alt] >= 0 ? altIdx[alt] : null)
                            : (alt == 0 ? bestIdx : null);
                    if (idx != null) {
                        double v = base + Math.log((Math.min(weights[idx], 2000000) + 1.0) / 3.0e7)
                                - 2.0 + words[idx].length() * 1.6
                                - (words[idx].length() == 1 && !func.contains(words[idx]) ? 3.0 : 0)
                                - (words[idx].length() == 1 && weights[idx] < 1000
                                        && !func.contains(words[idx]) ? 4.0 : 0);
                        Integer bg = last.isEmpty() ? null
                                : bigram.get(last + "\u0001" + words[idx]);
                        if (bg != null) v += Math.log(bg + 1.0) * 0.6;
                        Integer tg = prev.isEmpty() ? null : trigram.get(
                                prev + "\u0001" + last + "\u0001" + words[idx]);
                        if (tg != null) v += Math.log(tg + 1.0) * 0.8;
                        v += sentenceEndAdjust(words[idx], last, j == n);
                        addBeam(beam.get(j), v, text + words[idx], words[idx], last, topK);
                    }
                    }
                    if (ini != null && !ini.equals(bestIdx)) {
                        double v = base + Math.log((Math.min(weights[ini], 2000000) + 1.0) / 3.0e7)
                                - 4.0 + words[ini].length() * 1.6
                                - (words[ini].length() == 1 && !func.contains(words[ini]) ? 3.0 : 0);
                        Integer bg2 = last.isEmpty() ? null
                                : bigram.get(last + "\u0001" + words[ini]);
                        if (bg2 != null) v += Math.log(bg2 + 1.0) * 0.6;
                        Integer tg2 = prev.isEmpty() ? null : trigram.get(
                                prev + "\u0001" + last + "\u0001" + words[ini]);
                        if (tg2 != null) v += Math.log(tg2 + 1.0) * 0.8;
                        v += sentenceEndAdjust(words[ini], last, j == n);
                        addBeam(beam.get(j), v, text + words[ini], words[ini], last, topK);
                    }
                }
            }
        }
        List<Candidate> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        for (Object[] state : beam.get(n)) {
            String text = (String) state[1];
            if (!text.isEmpty() && seen.add(text)) {
                out.add(new Candidate(text, n, 50.0 - out.size(), 0));
            }
        }
        return out;
    }

    // Words that cannot end a sentence: prepositions/conjunctions
    // that require a following complement （把/被/将/对/给/让/跟/和/与/
    // 及/或/但/因为/如果/所以/而且/但是/虽然）. A segmentation ending
    // in one of these is almost always a homophone mistake
    // (e.g. ...吃饭把 for ...吃饭吧, where 把 out-weighs 吧）.
    // Multi-character words ending in these characters （拖把）
    // are different segment words and are not penalised.
    private static boolean cannotEndSentence(String w) {
        switch (w) {
            case "\u628a": case "\u88ab": case "\u5c06": case "\u5bf9":
            case "\u7ed9": case "\u8ba9": case "\u8ddf": case "\u548c":
            case "\u4e0e": case "\u53ca": case "\u6216": case "\u4f46":
            case "\u56e0\u4e3a": case "\u5982\u679c": case "\u6240\u4ee5":
            case "\u800c\u4e14": case "\u4f46\u662f": case "\u867d\u7136":
                return true;
            default:
                return false;
        }
    }

    private static double sentenceEndAdjust(String word, String last,
                                            boolean atEnd) {
        double v = 0;
        if (atEnd && cannotEndSentence(word)) v -= 6.0;
        // Adjacent identical single characters from separate
        // segments （啊啊/的的） are almost always a segmentation
        // artefact; real reduplication （天天/妈妈） is a single
        // dictionary entry and arrives as one segment.
        if (word.length() == 1 && word.equals(last)) v -= 8.0;
        return v;
    }

    private void addBeam(List<Object[]> list, double score, String text,
                         String last, String prev, int topK) {
        for (Object[] e : list) {
            if (e[1].equals(text)) {
                if (score > (Double) e[0]) { e[0] = score; e[2] = last; e[3] = prev; }
                return;
            }
        }
        list.add(new Object[]{score, text, last, prev});
        list.sort((a, b) -> Double.compare((Double) b[0], (Double) a[0]));
        while (list.size() > topK) list.remove(list.size() - 1);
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
                // characters must not beat real words. The
                // cannot-end-sentence penalty applies to the
                // final segment （把 vs 吧）; homophone
                // alternatives are not introduced here because
                // this DP has no bigram context to judge them
                // （买个拖把 must not become 买个拖吧）.
                double v = dp[i] + Math.log((Math.min(weights[idx], 2000000) + 1.0) / 3.0e7) - 0.3
                        + sentenceEndAdjust(words[idx], "", j == n);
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
