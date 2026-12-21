package org.lingdong.keyboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.content.SharedPreferences;
import android.inputmethodservice.InputMethodService;
import android.media.AudioManager;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lingdong IME: a full-featured, fully offline input method. No
 * INTERNET permission, no accounts, no ads, no popups, no clickable
 * links and nothing that opens a browser. Features: 26-key and T9
 * nine-grid layouts, double pinyin (Xiaohe/Ziranma), fuzzy
 * pinyin, next-word association, simplified/traditional output, user
 * dictionary, English prediction/correction, local clipboard history,
 * common phrases, an editing panel (cursor/selection/copy/paste),
 * long-press symbols, space-bar cursor sliding and appearance options.
 * Clipboard history, phrases, learning and user words never leave
 * the device. Password fields disable prediction, learning and
 * clipboard recording.
 */
public final class ImeService extends InputMethodService
        implements KeyboardView.Listener {

    private static final int PANEL_NONE = 0;
    private static final int PANEL_CANDIDATES = 1;
    private static final int PANEL_CLIPBOARD = 2;
    private static final int PANEL_PHRASES = 3;
    private static final int PANEL_EDIT = 4;
    private static final int PANEL_KEYBOARDS = 5;

    private static final String[] BUILTIN_PHRASES = {
            "你好", "谢谢", "不好意思", "没问题", "好的", "知道了",
            "稍等一下", "我马上到", "在吗", "收到", "辛苦了", "恭喜",
            "祝你生日快乐", "晚安", "早上好", "请稍等", "没关系",
            "我先忙了，回头聊", "好的，就这么定", "麻烦你了",
            "^_^", "(*^_^*)", "(^o^)", "T_T", "orz",
    };

    private final Dict dict = new Dict();
    private final EnglishDict english = new EnglishDict();
    private final TradConverter trad = new TradConverter();

    private KeyboardView keyboard;
    private View inputFrame;
    private LinearLayout root;
    private TextView pinyinLabel;
    private LinearLayout candidateRow;
    private HorizontalScrollView candidateScroll;
    private ScrollView panelScroll;
    private LinearLayout panelInner;
    private View expandButton;
    private boolean expandUp = true;

    private final StringBuilder composing = new StringBuilder();
    private List<Dict.Candidate> candidates = Collections.emptyList();
    private boolean associationMode = false;
    private String t9SyllableFilter = null;
    private final java.util.List<String> t9Confirmed = new java.util.ArrayList<>();
    private int candidatePage = 0;
    private int panel = PANEL_NONE;
    private boolean selectMode = false;

    private boolean numericField = false;
    private boolean passwordField = false;
    private boolean noPredictField = false; // email / uri / password
    private boolean noLearning = false;

    private final Map<String, Integer> boost = new HashMap<>();
    private final Map<String, Integer> englishLearned = new HashMap<>();
    private final List<String> clipboardHistory = new ArrayList<>();
    private ClipboardManager clipboardManager;
    private ClipboardManager.OnPrimaryClipChangedListener clipListener;

    // ---- lifecycle ----

    @Override
    public void onCreate() {
        super.onCreate();
        loadBoost();
        loadEnglishLearned();
        loadClipboardHistory();
        dict.setBoost(boost);
        dict.setUserWords(loadUserWords());
        english.setLearned(englishLearned);
        new Thread(() -> {
            // small tables first so English 9-key / 简繁 work immediately;
            // the big Chinese dictionary loads after them
            english.load(getApplicationContext());
            trad.load(getApplicationContext());
            dict.load(getApplicationContext());
            if (composing.length() > 0) {
                new android.os.Handler(getMainLooper())
                        .post(() -> refreshCandidates());
            }
        }, "dict-load").start();

        clipboardManager = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboardManager != null) {
            clipListener = () -> {
                if (!Prefs.bool(this, Prefs.KEY_CLIPBOARD_RECORD, true)
                        || passwordField) {
                    return;
                }
                String text = currentClipText();
                if (text != null) addClipboard(text);
            };
            clipboardManager.addPrimaryClipChangedListener(clipListener);
        }
    }

    @Override
    public void onDestroy() {
        if (clipboardManager != null && clipListener != null) {
            clipboardManager.removePrimaryClipChangedListener(clipListener);
        }
        super.onDestroy();
    }

    private void loadBoost() {
        SharedPreferences sp = getSharedPreferences("learning", MODE_PRIVATE);
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getValue() instanceof Integer) {
                boost.put(e.getKey(), (Integer) e.getValue());
            }
        }
    }

    private void saveBoost(String word) {
        if (noLearning || passwordField) return;
        int v = boost.containsKey(word) ? boost.get(word) + 1 : 1;
        boost.put(word, v);
        getSharedPreferences("learning", MODE_PRIVATE)
                .edit().putInt(word, v).apply();
    }

    private void loadEnglishLearned() {
        SharedPreferences sp = getSharedPreferences("english_learning", MODE_PRIVATE);
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getValue() instanceof Integer) {
                englishLearned.put(e.getKey(), (Integer) e.getValue());
            }
        }
    }

    private void saveEnglishLearned(String word) {
        if (noLearning || passwordField) return;
        String w = word.toLowerCase();
        if (w.length() < 2) return;
        int v = englishLearned.containsKey(w) ? englishLearned.get(w) + 1 : 1;
        englishLearned.put(w, v);
        getSharedPreferences("english_learning", MODE_PRIVATE)
                .edit().putInt(w, v).apply();
    }

    /** User dictionary stored by MainActivity: pinyin -> words joined by \u0001. */
    private Map<String, List<String>> loadUserWords() {
        Map<String, List<String>> map = new HashMap<>();
        SharedPreferences sp = getSharedPreferences("userdict", MODE_PRIVATE);
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getValue() instanceof String) {
                List<String> words = new ArrayList<>();
                for (String w : ((String) e.getValue()).split("\u0001")) {
                    if (!w.isEmpty()) words.add(w);
                }
                if (!words.isEmpty()) map.put(e.getKey(), words);
            }
        }
        return map;
    }

    // ---- clipboard history (local only) ----

    private void loadClipboardHistory() {
        String json = getSharedPreferences("clipboard", MODE_PRIVATE)
                .getString("history", null);
        if (json == null) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length() && i < 30; i++) {
                clipboardHistory.add(arr.getString(i));
            }
        } catch (Exception e) {
        }
    }

    private void saveClipboardHistory() {
        JSONArray arr = new JSONArray();
        for (String s : clipboardHistory) arr.put(s);
        getSharedPreferences("clipboard", MODE_PRIVATE)
                .edit().putString("history", arr.toString()).apply();
    }

    private String currentClipText() {
        if (clipboardManager == null || !clipboardManager.hasPrimaryClip()) {
            return null;
        }
        ClipData clip = clipboardManager.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text == null) return null;
        String s = text.toString();
        if (s.trim().isEmpty() || s.length() > 2000) return null;
        return s;
    }

    private void addClipboard(String text) {
        clipboardHistory.remove(text);
        clipboardHistory.add(0, text);
        while (clipboardHistory.size() > 30) {
            clipboardHistory.remove(clipboardHistory.size() - 1);
        }
        saveClipboardHistory();
        if (panel == PANEL_CLIPBOARD) fillPanel();
    }

    private List<String> customPhrases() {
        List<String> out = new ArrayList<>();
        String json = getSharedPreferences("custom", MODE_PRIVATE)
                .getString("phrases", null);
        if (json == null) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) out.add(arr.getString(i));
        } catch (Exception e) {
        }
        return out;
    }

    // ---- input view ----

    @Override
    public View onCreateInputView() {
        boolean dark = Prefs.dark(this);
        float density = getResources().getDisplayMetrics().density;

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0x00000000);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        // 拼音透明行：叠在候选栏上方，不占额外一行（讯飞式）
        pinyinLabel = new TextView(this);
        pinyinLabel.setTextSize(16);
        pinyinLabel.setTextColor(dark ? 0x99CCCCCC : 0x99444444);
        pinyinLabel.setPadding((int) (20 * density), (int) (1 * density), 0, 0);
        pinyinLabel.setBackgroundColor(0x00000000);
        pinyinLabel.setVisibility(View.GONE);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (54 * density)));

        candidateScroll = new HorizontalScrollView(this);
        candidateScroll.setHorizontalScrollBarEnabled(false);
        candidateScroll.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        candidateRow = new LinearLayout(this);
        candidateRow.setOrientation(LinearLayout.HORIZONTAL);
        candidateRow.setGravity(Gravity.CENTER_VERTICAL);
        candidateScroll.addView(candidateRow);
        bar.addView(candidateScroll);

        expandButton = new View(this) {
            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                drawToolIcon(canvas, expandUp ? ICON_CHEVRON_UP
                        : ICON_CHEVRON_DOWN, getWidth() / 2f,
                        getHeight() / 2f, 11 * density,
                        Prefs.dark(ImeService.this)
                                ? 0xFFFFFFFF : 0xFF111111, null);
            }
        };
        expandButton.setLayoutParams(new LinearLayout.LayoutParams(
                (int) (40 * density), ViewGroup.LayoutParams.MATCH_PARENT));
        expandButton.setContentDescription("展开候选");
        expandButton.setOnClickListener(v -> {
            if (panel == PANEL_CANDIDATES) {
                showPanel(PANEL_NONE);
            } else {
                showPanel(PANEL_CANDIDATES);
            }
        });
        bar.addView(expandButton);

        // Always-visible hide button at the right end of the bar:
        // a small downward chevron (self-drawn, so it never depends
        // on a font glyph), as Bbb asked. Tapping it commits any
        // composing text, then slides the keyboard away.
        final boolean hideDark = dark;
        View hideButton = new View(this) {
            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setColor(hideDark ? 0xFFFFFFFF : 0xFF111111);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.5f * density);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                float cx = getWidth() / 2f;
                float cy = getHeight() / 2f;
                float w = 8 * density;
                float h = 5 * density;
                canvas.drawLine(cx - w, cy - h, cx, cy + h, paint);
                canvas.drawLine(cx, cy + h, cx + w, cy - h, paint);
            }
        };
        hideButton.setLayoutParams(new LinearLayout.LayoutParams(
                (int) (44 * density), ViewGroup.LayoutParams.MATCH_PARENT));
        hideButton.setContentDescription("隐藏键盘");
        hideButton.setOnClickListener(v -> hideKeyboard());
        bar.addView(hideButton);
        FrameLayout barWrap = new FrameLayout(this);
        barWrap.setBackgroundColor(dark ? 0xCC1C1C1E : 0xCCECECF0);
        barWrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        barWrap.addView(bar);
        barWrap.addView(pinyinLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.LEFT));
        root.addView(barWrap);

        panelScroll = new ScrollView(this);
        panelScroll.setBackgroundColor(dark ? 0xFF1C1C1E : 0xFFECECF0);
        panelScroll.setClipChildren(true);
        panelScroll.setClipToPadding(true);
        panelScroll.setFillViewport(true);
        panelScroll.setClipToOutline(true);
        panelScroll.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRect(0, 0, view.getWidth(), view.getHeight());
            }
        });
        panelScroll.setVisibility(View.GONE);
        panelScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (196 * density)));
        panelInner = new LinearLayout(this);
        panelInner.setOrientation(LinearLayout.VERTICAL);
        panelInner.setClipChildren(true);
        panelScroll.addView(panelInner);
        root.addView(panelScroll);

        keyboard = new KeyboardView(this);
        keyboard.setListener(this);
        root.addView(keyboard);

        // 全屏透明层：键盘上方区域的点击由输入法接住并收起，
        // 不穿透到应用界面；键盘内容贴底部（见 InputRootLayout）
        InputRootLayout frame = new InputRootLayout(this);
        inputFrame = frame;
        frame.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        View spacer = new View(this);
        spacer.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                hideKeyboard();
            }
            return true;
        });
        frame.addView(spacer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        KeyboardView.PreviewOverlay overlay =
                new KeyboardView.PreviewOverlay(this);
        keyboard.setPreviewOverlay(overlay);
        frame.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        applyPrefs();
        refreshCandidateBar();
        return frame;
    }

    private void applyPrefs() {
        if (keyboard == null) return;
        boolean dark = Prefs.dark(this);
        float heightScale;
        switch (Prefs.integer(this, Prefs.KEY_HEIGHT, 1)) {
            case 0:
                heightScale = 0.85f;
                break;
            case 2:
                heightScale = 1.15f;
                break;
            default:
                heightScale = 1f;
                break;
        }
        int layoutPref = Prefs.integer(this, Prefs.KEY_LAYOUT, 0);
        int zhLayout = Prefs.integer(this, Prefs.KEY_ZH_LAYOUT, 0);
        if (layoutPref == 1 && zhLayout != 1) {
            zhLayout = 1;
            Prefs.get(this).edit().putInt(Prefs.KEY_ZH_LAYOUT, 1).apply();
        } else if (layoutPref == 0 && zhLayout != 0) {
            zhLayout = 0;
            Prefs.get(this).edit().putInt(Prefs.KEY_ZH_LAYOUT, 0).apply();
        }
        keyboard.setZhReturnMode(zhLayout == 1
                ? KeyboardView.Mode.T9 : KeyboardView.Mode.ZH);
        keyboard.applyConfig(dark, Prefs.accentColor(this), heightScale,
                Prefs.integer(this, Prefs.KEY_ONE_HAND, 0),
                Prefs.bool(this, Prefs.KEY_NUMBER_ROW, false),
                Prefs.bool(this, Prefs.KEY_LONG_PRESS, true));
        if (root != null) {
            root.setBackgroundColor(0x00000000);
        }
        if (expandButton != null) expandButton.invalidate();
        // user dictionary may have been edited in settings
        dict.setUserWords(loadUserWords());
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        composing.setLength(0);
        candidates = Collections.emptyList();
        associationMode = false;
        panel = PANEL_NONE;
        selectMode = false;
        if (panelScroll != null) panelScroll.setVisibility(View.GONE);
        if (keyboard != null) keyboard.setVisibility(View.VISIBLE);
        expandUp = true;
        if (expandButton != null) expandButton.invalidate();

        int type = info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        numericField = type == InputType.TYPE_CLASS_NUMBER
                || type == InputType.TYPE_CLASS_PHONE
                || type == InputType.TYPE_CLASS_DATETIME;
        passwordField = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        noPredictField = passwordField
                || variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                || variation == InputType.TYPE_TEXT_VARIATION_URI;
        // IME_FLAG_NO_PERSONALIZED_LEARNING (API 26+)
        noLearning = (info.imeOptions & 0x01000000) != 0;

        applyPrefs();
        if (keyboard != null) {
            keyboard.setEnterLabel(enterLabelFor(info));
            if (numericField) {
                keyboard.setMode(KeyboardView.Mode.NUM);
            } else {
                switch (Prefs.integer(this, Prefs.KEY_LAYOUT, 0)) {
                    case 1:
                        keyboard.setMode(KeyboardView.Mode.T9);
                        break;
                    case 2:
                    case 3:
                        // 英文是临时切换，重新打开键盘回到中文形态
                        keyboard.setMode(Prefs.integer(this,
                                Prefs.KEY_ZH_LAYOUT, 0) == 1
                                ? KeyboardView.Mode.T9
                                : KeyboardView.Mode.ZH);
                        break;
                    default:
                        keyboard.setMode(KeyboardView.Mode.ZH);
                        break;
                }
            }
        }
        refreshCandidates();
    }

    /** Nine-grid enter key label from the editor's IME action. */
    private String enterLabelFor(EditorInfo info) {
        if (info.actionLabel != null && info.actionLabel.length() > 0
                && info.actionLabel.length() <= 4) {
            return info.actionLabel.toString();
        }
        switch (info.imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_SEARCH:
                return "搜索";
            case EditorInfo.IME_ACTION_SEND:
                return "发送";
            case EditorInfo.IME_ACTION_DONE:
                return "完成";
            case EditorInfo.IME_ACTION_NEXT:
                return "下一步";
            case EditorInfo.IME_ACTION_GO:
                return "前往";
            default:
                return "换行";
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        commitComposingRaw();
        super.onFinishInputView(finishingInput);
    }

    /** Commit any composing text and slide the keyboard away. */
    private void hideKeyboard() {
        commitComposingRaw();
        requestHideSelf(0);
    }

    @Override
    public void onComputeInsets(Insets outInsets) {
        super.onComputeInsets(outInsets);
        try {
            if (inputFrame == null || root == null) return;
            int top = inputFrame.getHeight() - root.getHeight();
            if (top < 0) top = 0;
            outInsets.contentTopInsets = top;
            outInsets.visibleTopInsets = top;
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME;
        } catch (Exception ignored) {
        }
    }

    private void feedback() {
        try {
            if (!Prefs.bool(this, Prefs.KEY_VIBRATE, true)) return;
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v == null) return;
            int strength = Prefs.integer(this, Prefs.KEY_VIBRATE_STRENGTH, 1);
            long ms = strength == 0 ? 8 : strength == 2 ? 30 : 16;
            v.vibrate(android.os.VibrationEffect.createOneShot(ms,
                    android.os.VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {
        }
    }

// ---- key handling ----

@Override
public void onKey(String code) {
feedback();
if (keyboard.handleInternal(code)) {
if (!code.equals("SHIFT") &&!code.equals("SYM_PAGE")) {
commitComposingRaw();
clearAssociation();
showPanel(PANEL_NONE);
// remember 26-key vs nine-grid choice
int layout = -1;
switch (keyboard.getMode()) {
case ZH: layout = 0; break;
case T9: layout = 1; break;
case EN: layout = 2; break;
case EN_T9: layout = 3; break;
default: break;
}
if (layout >= 0) {
Prefs.get(this).edit().putInt(Prefs.KEY_LAYOUT, layout).apply();
}
if (code.equals("MODE_ZH26")) {
Prefs.get(this).edit().putInt(Prefs.KEY_ZH_LAYOUT, 0).apply();
} else if (code.equals("MODE_T9")) {
Prefs.get(this).edit().putInt(Prefs.KEY_ZH_LAYOUT, 1).apply();
}
refreshCandidateBar();
}
return;
}
if (code.equals("PHRASES")) {
commitComposingRaw();
clearAssociation();
togglePanel(PANEL_PHRASES);
return;
}
InputConnection ic = getCurrentInputConnection();
if (ic == null) return;
KeyboardView.Mode mode = keyboard.getMode();

if (code.startsWith("T9SYL:")) {
String syl = code.substring(6);
if (syl.length() >= 2) {
t9Confirmed.add(syl);
t9SyllableFilter = String.join("", t9Confirmed);
} else {
t9SyllableFilter = String.join("", t9Confirmed) + syl;
}
refreshCandidates();
return;
}
if (code.equals("CLEAR_COMPOSING")) {
composing.setLength(0);
t9SyllableFilter = null;
t9Confirmed.clear();
ic.finishComposingText();
candidates = Collections.emptyList();
associationMode = false;
refreshCandidateBar();
keyboard.setT9SideOptions(null);
keyboard.setComposingActive(false);
return;
}
if (code.equals("T9_SEGMENT")) {
segmentT9Composing(ic);
return;
}
if (code.startsWith("T9:")) {
t9SyllableFilter = null;
composing.append(code.substring(3));
ic.setComposingText(composing.toString(), 1);
refreshCandidates();
return;
}

if (code.startsWith("LONGCHAR:")) {
commitThen(code.substring(9));
return;
}

if (code.startsWith("CHAR:")) {
String ch = code.substring(5);
if (mode == KeyboardView.Mode.ZH && ch.length() == 1
&& ch.charAt(0) >= 'a' && ch.charAt(0) <= 'z') {
composing.append(ch);
ic.setComposingText(composing.toString(), 1);
refreshCandidates();
} else if (mode == KeyboardView.Mode.ZH && ch.equals("'")
&& composing.length() > 0) {
composing.append('\'');
ic.setComposingText(composing.toString(), 1);
refreshCandidates();
} else if (mode == KeyboardView.Mode.EN && isEnglishWordChar(ch)
&& englishPredictOn()) {
composing.append(ch);
ic.setComposingText(composing.toString(), 1);
refreshCandidates();
} else if (mode == KeyboardView.Mode.EN && isEnglishWordChar(ch)) {
ic.commitText(autoCap(ch), 1);
keyboard.afterLetter();
} else {
commitThen(ch);
}
return;
}

switch (code) {
case "DEL":
t9SyllableFilter = null;
if (composing.length() > 0) {
composing.deleteCharAt(composing.length() - 1);
if (composing.length() == 0) {
ic.finishComposingText();
candidates = Collections.emptyList();
associationMode = false;
} else if (mode != KeyboardView.Mode.T9
&& mode != KeyboardView.Mode.EN_T9) {
ic.setComposingText(composing.toString(), 1);
}
refreshCandidates();
} else {
clearAssociation();
ic.deleteSurroundingTextInCodePoints(1, 0);
refreshCandidateBar();
}
break;
case "DEL_WORD":
if (composing.length() > 0) {
composing.setLength(0);
ic.finishComposingText();
candidates = Collections.emptyList();
associationMode = false;
refreshCandidateBar();
} else {
deleteWordBeforeCursor(ic);
}
break;
case "SPACE":
if ((mode == KeyboardView.Mode.ZH || mode == KeyboardView.Mode.T9)
&& composing.length() > 0 &&!candidates.isEmpty()) {
pickCandidate(0);
} else if (mode == KeyboardView.Mode.EN_T9
&& composing.length() > 0 &&!candidates.isEmpty()) {
pickCandidate(0);
ic.commitText(" ", 1);
refreshCandidateBar();
} else if (mode == KeyboardView.Mode.EN
&& composing.length() > 0) {
commitEnglishWord();
ic.commitText(" ", 1);
} else {
clearAssociation();
ic.commitText(" ", 1);
refreshCandidateBar();
}
break;
case "ENTER":
if ((mode == KeyboardView.Mode.ZH || mode == KeyboardView.Mode.T9
|| mode == KeyboardView.Mode.EN_T9)
&& composing.length() > 0 &&!candidates.isEmpty()) {
pickCandidate(0);
} else if (mode == KeyboardView.Mode.EN
&& composing.length() > 0) {
commitEnglishWord();
} else if (composing.length() > 0) {
commitComposingRaw();
} else {
clearAssociation();
sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
refreshCandidateBar();
}
break;
case "CURSOR_LEFT":
if (composing.length() == 0) {
sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT);
}
break;
case "CURSOR_RIGHT":
if (composing.length() == 0) {
sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_RIGHT);
}
break;
default:
break;
}
}

private boolean isEnglishWordChar(String ch) {
if (ch.length()!= 1) return false;
char c = ch.charAt(0);
return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
|| (c == '\'' && composing.length() > 0);
}

private boolean englishPredictOn() {
return Prefs.bool(this, Prefs.KEY_ENGLISH_PREDICT, true)
&&!noPredictField;
}

/** Capitalise at sentence start when the option is on. */
private String autoCap(String ch) {
if (!Prefs.bool(this, Prefs.KEY_AUTO_CAP, true)
|| keyboard.isCaps() || ch.length()!= 1
|| ch.charAt(0) < 'a' || ch.charAt(0) > 'z') {
return ch;
}
InputConnection ic = getCurrentInputConnection();
if (ic == null) return ch;
CharSequence before = ic.getTextBeforeCursor(3, 0);
if (before == null || before.length() == 0) {
return ch.toUpperCase();
}
String b = before.toString();
if (b.endsWith(". ") || b.endsWith("! ") || b.endsWith("? ")
|| b.endsWith("\n")) {
return ch.toUpperCase();
}
return ch;
}

/**
* Commit whatever is being composed (best candidate for Chinese,
* the word itself for English), then commit the given character.
*/
private void commitThen(String ch) {
InputConnection ic = getCurrentInputConnection();
if (ic == null) return;
KeyboardView.Mode mode = keyboard.getMode();
if ((mode == KeyboardView.Mode.ZH || mode == KeyboardView.Mode.T9)
&& composing.length() > 0 &&!candidates.isEmpty()) {
pickCandidate(0);
clearAssociation();
} else if (mode == KeyboardView.Mode.EN && composing.length() > 0) {
commitEnglishWord();
} else if (mode == KeyboardView.Mode.EN_T9
&& composing.length() > 0 &&!candidates.isEmpty()) {
pickCandidate(0);
} else {
commitComposingRaw();
clearAssociation();
}
ic.commitText(ch, 1);
if (mode == KeyboardView.Mode.EN) keyboard.afterLetter();
refreshCandidateBar();
}

private void commitEnglishWord() {
InputConnection ic = getCurrentInputConnection();
if (ic == null || composing.length() == 0) return;
String word = composing.toString();
ic.commitText(word, 1);
saveEnglishLearned(word);
composing.setLength(0);
candidates = Collections.emptyList();
associationMode = false;
keyboard.afterLetter();
}

private void commitComposingRaw() {
if (composing.length() == 0) return;
InputConnection ic = getCurrentInputConnection();
if (ic != null) {
KeyboardView.Mode m = keyboard.getMode();
if (m == KeyboardView.Mode.T9 || m == KeyboardView.Mode.EN_T9) {
// 九宫格编码串不上屏：有候选上最佳候选，没有就丢弃
if (!candidates.isEmpty()) {
ic.commitText(displayWord(candidates.get(0)), 1);
} else {
ic.finishComposingText();
}
} else {
ic.commitText(composing.toString(), 1);
}
}
composing.setLength(0);
candidates = Collections.emptyList();
associationMode = false;
refreshCandidateBar();
}

private void clearAssociation() {
if (associationMode) {
associationMode = false;
candidates = Collections.emptyList();
}
}

private void deleteWordBeforeCursor(InputConnection ic) {
CharSequence before = ic.getTextBeforeCursor(64, 0);
if (before == null || before.length() == 0) return;
String b = before.toString();
int i = b.length();
while (i > 0 && Character.isWhitespace(b.charAt(i - 1))) i--;
int end = i;
while (i > 0 &&!Character.isWhitespace(b.charAt(i - 1))
&&!isCjkPunct(b.charAt(i - 1))) {
i--;
// for Chinese text delete a short run, not the whole sentence
if (end - i >= 8 && isCjk(b.charAt(i))) break;
}
int count = b.length() - Math.max(i, end - 8);
if (count <= 0) count = 1;
ic.deleteSurroundingTextInCodePoints(count, 0);
clearAssociation();
refreshCandidateBar();
}

private boolean isCjk(char c) {
return c >= 0x4E00 && c <= 0x9FFF;
}

private boolean isCjkPunct(char c) {
return "，。？！、；：…—·“”‘’《》（）".indexOf(c) >= 0;
}

private void pickCandidate(int index) {
if (index < 0 || index >= candidates.size()) return;
Dict.Candidate c = candidates.get(index);
InputConnection ic = getCurrentInputConnection();
if (ic == null) return;
KeyboardView.Mode mode = keyboard.getMode();
boolean chinese = mode == KeyboardView.Mode.ZH
|| mode == KeyboardView.Mode.T9;
String text = c.commit;
if (chinese && Prefs.bool(this, Prefs.KEY_TRADITIONAL, false)) {
text = trad.convert(text);
}
ic.commitText(text, 1);
if (chinese) {
saveBoost(c.word);
} else if (mode == KeyboardView.Mode.EN
|| mode == KeyboardView.Mode.EN_T9) {
saveEnglishLearned(c.word);
keyboard.afterLetter();
}
composing.setLength(0);
ic.finishComposingText();

candidates = Collections.emptyList();
associationMode = false;
t9SyllableFilter = null;
t9Confirmed.clear();
keyboard.setT9SideOptions(null);
keyboard.setComposingActive(false);
if (pinyinLabel != null) pinyinLabel.setVisibility(View.GONE);
if (panel == PANEL_CANDIDATES) showPanel(PANEL_NONE);
refreshCandidateBar();
}

// ---- candidates ----

private void refreshCandidates() {
if (composing.length() == 0) {
if (!associationMode) candidates = Collections.emptyList();
t9SyllableFilter = null;
t9Confirmed.clear();
if (keyboard != null) {
keyboard.setT9SideOptions(null);
keyboard.setComposingActive(false);
}
refreshCandidateBar();
return;
}
associationMode = false;
KeyboardView.Mode mode = keyboard.getMode();
int limit = Math.max(Prefs.candidateLimit(this), 200);
String input = composing.toString();
if (mode == KeyboardView.Mode.T9) {
candidates = t9SyllableFilter != null
? dict.queryT9PinyinPrefix(input, t9SyllableFilter, limit)
: dict.queryT9(input, limit);
} else if (mode == KeyboardView.Mode.EN_T9) {
// 英文9键没有预测就只能出数字，所以不受「英文联想」开关影响；
// 密码/邮箱等字段仍不预测
candidates =!noPredictField
? english.queryT9(input, limit)
: Collections.<Dict.Candidate>emptyList();
} else if (mode == KeyboardView.Mode.EN) {
candidates = englishCandidates(input, limit);
} else {
String pinyin = input.replace("'", "");
int shuangpin = Prefs.integer(this, Prefs.KEY_SHUANGPIN, 0);
if (shuangpin!= Shuangpin.OFF) {
List<String> variants = Shuangpin.decode(pinyin, shuangpin);
candidates = variants.isEmpty()
? Collections.<Dict.Candidate>emptyList()
: dict.queryVariants(variants, limit, 0.4);
} else {
candidates = dict.queryFuzzy(pinyin, limit,
Prefs.bool(this, Prefs.KEY_FUZZY_ZCS, false),
Prefs.bool(this, Prefs.KEY_FUZZY_NL, false),
Prefs.bool(this, Prefs.KEY_FUZZY_FH, false),
Prefs.bool(this, Prefs.KEY_FUZZY_RL, false),
Prefs.bool(this, Prefs.KEY_FUZZY_NASAL, false));
}
// raw pinyin as a last candidate, for mixed Chinese/English
if (input.length() >= 2) {
List<Dict.Candidate> withRaw = new ArrayList<>(candidates);
boolean present = false;
for (Dict.Candidate c: withRaw) {
if (c.word.equals(input)) present = true;
}
if (!present) {
withRaw.add(new Dict.Candidate(input, input.length(), -10));
}
candidates = withRaw;
}
}
// 简体模式下词库里的繁体词条转成简体并去重；繁体模式反之。
// （如九宫格 6426 曾出现 麵/鳥/綿 等繁体候选）
if (mode == KeyboardView.Mode.ZH || mode == KeyboardView.Mode.T9) {
boolean traditional = Prefs.bool(this, Prefs.KEY_TRADITIONAL, false);
List<Dict.Candidate> normalized = new ArrayList<>();
java.util.HashSet<String> seenWords = new java.util.HashSet<>();
for (Dict.Candidate c: candidates) {
String w = traditional? trad.convert(c.word)
: trad.convertToSimplified(c.word);
String commit = traditional? trad.convert(c.commit)
: trad.convertToSimplified(c.commit);
if (seenWords.add(w)) {
normalized.add(new Dict.Candidate(w, commit, c.consumed, c.score));
}
}
candidates = normalized;
}
// 九宫格/英文9键：未选定前不把候选词填入输入框，
 // 拼音显示在候选栏上方（讯飞式）
if ((mode == KeyboardView.Mode.T9 || mode == KeyboardView.Mode.EN_T9)
&& composing.length() > 0) {
InputConnection ic = getCurrentInputConnection();
if (ic != null) {
ic.setComposingText("", 1);
}
}
if (mode == KeyboardView.Mode.T9) {
int used = 0;
for (String syl : t9Confirmed) used += Dict.toT9(syl).length();
String rest = used < input.length() ? input.substring(used) : "";
keyboard.setT9SideOptions(rest.isEmpty()
? dict.t9Syllables(input) : dict.t9Syllables(rest));
}
if (pinyinLabel != null) {
if (mode == KeyboardView.Mode.T9 && composing.length() > 0) {
StringBuilder py = new StringBuilder();
for (String syl : t9Confirmed) {
if (py.length() > 0) py.append('\'');
py.append(syl);
}
int usedPy = 0;
for (String syl : t9Confirmed) usedPy += Dict.toT9(syl).length();
String restPy = "";
if (!candidates.isEmpty()) {
String wp = dict.pinyinOf(candidates.get(0).word);
if (!wp.isEmpty()) restPy = wp;
}
if (restPy.isEmpty() && usedPy < composing.length()) {
restPy = dict.t9PinyinDisplay(composing.substring(usedPy));
}
if (restPy.length() > 0) {
if (py.length() > 0) py.append('\'');
py.append(restPy);
}
String pyText = py.toString();
pinyinLabel.setText(pyText.matches("[0-9']+") ? "" : pyText);
pinyinLabel.setVisibility(View.VISIBLE);
} else {
pinyinLabel.setVisibility(View.GONE);
}
}
keyboard.setComposingActive(composing.length() > 0);
refreshCandidateBar();
if (panel == PANEL_CANDIDATES) fillPanel();
}

/**
* 分词：confirm the first syllable of the nine-grid input and keep
* the remaining digits composing (ni'hao -> 你 + hao).
*/
private void segmentT9Composing(InputConnection ic) {
if (keyboard.getMode() != KeyboardView.Mode.T9
|| composing.length() < 3) return;
String digits = composing.toString();
String syllable = t9SyllableFilter;
if (syllable == null) {
List<String> options = dict.t9Syllables(digits);
for (String o: options) {
if (o.length() >= 2) { syllable = o; break; }
}
}
if (syllable == null) return;
int segLen = Dict.toT9(syllable).length();
if (segLen <= 0 || segLen >= digits.length()) return;
List<Dict.Candidate> first = dict.queryT9Syllable(
digits.substring(0, segLen), syllable, 1);
if (first.isEmpty()) return;
String text = first.get(0).word;
if (Prefs.bool(this, Prefs.KEY_TRADITIONAL, false)) {
text = trad.convert(text);
} else {
text = trad.convertToSimplified(text);
}
ic.commitText(text, 1);
saveBoost(first.get(0).word);
composing.delete(0, segLen);
t9SyllableFilter = null;
refreshCandidates();
}

private List<Dict.Candidate> englishCandidates(String input, int limit) {
List<Dict.Candidate> raw = english.query(input, limit);
boolean capitalised = input.length() > 0
&& Character.isUpperCase(input.charAt(0));
boolean allCaps = input.length() > 1
&& input.equals(input.toUpperCase());
if (!capitalised &&!allCaps) return raw;
List<Dict.Candidate> out = new ArrayList<>();
for (Dict.Candidate c: raw) {
String w = allCaps? c.word.toUpperCase()
: Character.toUpperCase(c.word.charAt(0))
+ c.word.substring(1);
out.add(new Dict.Candidate(w, w, c.consumed, c.score));
}
return out;
}

private String displayWord(Dict.Candidate c) {
KeyboardView.Mode mode = keyboard.getMode();
if ((mode == KeyboardView.Mode.ZH || mode == KeyboardView.Mode.T9)
&& Prefs.bool(this, Prefs.KEY_TRADITIONAL, false)
&& c.word.length() > 0 && isCjk(c.word.charAt(0))) {
return trad.convert(c.word);
}
return c.word;
}

private Button candidateButton(Dict.Candidate c, int index, boolean dark) {
Button b = new Button(this);
b.setText(displayWord(c));
b.setTextSize(20);
b.setAllCaps(false);
b.setBackgroundColor(0x00000000);
b.setTextColor(index == 0 && composing.length() > 0
? Prefs.accentColor(this)
: (dark? 0xFFFFFFFF: 0xFF111111));
float density = getResources().getDisplayMetrics().density;
// 候选间隔 2 个字符宽：每个词左右各留 1 个字宽
int pad = 20;
b.setPadding((int) (pad * density), 0, (int) (pad * density), 0);
b.setMinWidth(0);
b.setMinimumWidth(0);
b.setMinHeight(0);
b.setMinimumHeight(0);
b.setOnClickListener(v -> pickCandidate(index));
return b;
}

private Button toolButton(String label, boolean dark, View.OnClickListener l) {
Button b = new Button(this);
b.setText(label);
b.setTextSize(15);
b.setAllCaps(false);
b.setBackgroundColor(0x00000000);
b.setTextColor(dark? 0xFFFFFFFF: 0xFF111111);
float density = getResources().getDisplayMetrics().density;
b.setPadding((int) (10 * density), 0, (int) (10 * density), 0);
b.setMinWidth(0);
b.setMinimumWidth(0);
b.setMinHeight(0);
b.setMinimumHeight(0);
b.setOnClickListener(l);
return b;
}

private void refreshCandidateBar() {
if (candidateRow == null || keyboard == null) return;
if (composing.length() == 0 && pinyinLabel != null) {
pinyinLabel.setVisibility(View.GONE);
}
boolean dark = Prefs.dark(this);
expandButton.setVisibility(candidates.size() > 3
? View.VISIBLE: View.INVISIBLE);
expandUp = panel != PANEL_CANDIDATES;
expandButton.invalidate();
candidateRow.removeAllViews();

if (Prefs.bool(this, Prefs.KEY_SHOW_PINYIN, false)
&& composing.length() > 0
&& keyboard.getMode() == KeyboardView.Mode.ZH) {
TextView label = new TextView(this);
label.setText(composing.toString());
label.setTextSize(14);
label.setTextColor(dark? 0xFFAAAAAA: 0xFF777777);
float density = getResources().getDisplayMetrics().density;
label.setPadding((int) (8 * density), 0, (int) (4 * density), 0);
candidateRow.addView(label);
}

if (candidates.isEmpty() && composing.length() == 0) {
int screenW = getResources().getDisplayMetrics().widthPixels;
float d = getResources().getDisplayMetrics().density;
candidateRow.setMinimumWidth(screenW - (int) (84 * d));
} else {
candidateRow.setMinimumWidth(0);
}
if (candidates.isEmpty() && composing.length() == 0) {
// icon toolbar above the keyboard （图标展示功能）
candidateRow.addView(iconButton(ICON_KEYBOARD, "键盘选择", dark,
v -> togglePanel(PANEL_KEYBOARDS)));
candidateRow.addView(iconButton(ICON_CLIPBOARD, "剪贴板", dark,
v -> togglePanel(PANEL_CLIPBOARD)));
candidateRow.addView(iconButton(ICON_PHRASE, "常用语", dark,
v -> togglePanel(PANEL_PHRASES)));
candidateRow.addView(iconButton(ICON_EDIT, "编辑", dark,
v -> togglePanel(PANEL_EDIT)));

} else {
if (associationMode) {
TextView label = new TextView(this);
label.setText("联想");
label.setTextSize(12);
label.setTextColor(dark? 0xFFAAAAAA: 0xFF777777);
candidateRow.addView(label);
}
for (int i = 0; i < candidates.size(); i++) {
candidateRow.addView(candidateButton(candidates.get(i), i, dark));
}
}
candidateScroll.scrollTo(0, 0);
}

// ---- toolbar icons （输入法上方功能用图标展示）----

private static final int ICON_KEYBOARD = 0;
private static final int ICON_CLIPBOARD = 1;
private static final int ICON_PHRASE = 2;
private static final int ICON_EDIT = 3;
private static final int ICON_TRAD = 4;
private static final int ICON_CHEVRON_UP = 5;
private static final int ICON_CHEVRON_DOWN = 6;

/** One toolbar function shown as a drawn icon (no text label). */
private View iconButton(final int icon, String description,
boolean dark, View.OnClickListener l) {
float density = getResources().getDisplayMetrics().density;
final int color = dark? 0xFFFFFFFF: 0xFF333333;
final String tradChar = Prefs.bool(this, Prefs.KEY_TRADITIONAL, false)
? "繁": "简";
View v = new View(this) {
@Override
protected void onDraw(Canvas canvas) {
super.onDraw(canvas);
drawToolIcon(canvas, icon, getWidth() / 2f, getHeight() / 2f,
12 * density, color, tradChar);
}
};
v.setLayoutParams(new LinearLayout.LayoutParams(
0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
v.setContentDescription(description);
v.setOnClickListener(l);
return v;
}

/** Stroke-style line icons, centred at (cx, cy), half-size r. */
private void drawToolIcon(Canvas canvas, int icon, float cx, float cy,
float r, int color, String tradChar) {
float density = getResources().getDisplayMetrics().density;
Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
paint.setColor(color);
paint.setStyle(Paint.Style.STROKE);
paint.setStrokeWidth(1.8f * density);
paint.setStrokeCap(Paint.Cap.ROUND);
paint.setStrokeJoin(Paint.Join.ROUND);
switch (icon) {
case ICON_KEYBOARD: {
// keyboard outline with key dots
RectF rect = new RectF(cx - r * 1.25f, cy - r * 0.8f,
cx + r * 1.25f, cy + r * 0.8f);
canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, paint);
paint.setStyle(Paint.Style.FILL);
for (int row = 0; row < 2; row++) {
for (int col = 0; col < 4; col++) {
canvas.drawCircle(cx + (col - 1.5f) * r * 0.55f,
cy + (row - 0.5f) * r * 0.62f, 1.6f * density, paint);
}
}
canvas.drawRoundRect(new RectF(cx - r * 0.55f, cy + r * 0.42f,
cx + r * 0.55f, cy + r * 0.42f + 2.6f * density),
1.3f * density, 1.3f * density, paint);
break;
}
case ICON_CLIPBOARD: {
RectF rect = new RectF(cx - r * 0.75f, cy - r * 0.85f,
cx + r * 0.75f, cy + r);
canvas.drawRoundRect(rect, r * 0.25f, r * 0.25f, paint);
canvas.drawRoundRect(new RectF(cx - r * 0.38f, cy - r * 1.05f,
cx + r * 0.38f, cy - r * 0.55f),
r * 0.18f, r * 0.18f, paint);
for (int i = 0; i < 3; i++) {
float y = cy - r * 0.15f + i * r * 0.42f;
canvas.drawLine(cx - r * 0.45f, y, cx + r * 0.45f, y, paint);
}
break;
}
case ICON_PHRASE: {
// speech bubble with text lines
RectF rect = new RectF(cx - r * 1.05f, cy - r * 0.85f,
cx + r * 1.05f, cy + r * 0.55f);
canvas.drawRoundRect(rect, r * 0.4f, r * 0.4f, paint);
android.graphics.Path tail = new android.graphics.Path();
tail.moveTo(cx - r * 0.45f, cy + r * 0.55f);
tail.lineTo(cx - r * 0.45f, cy + r * 1.05f);
tail.lineTo(cx + r * 0.05f, cy + r * 0.55f);
canvas.drawPath(tail, paint);
for (int i = 0; i < 2; i++) {
float y = cy - r * 0.35f + i * r * 0.48f;
canvas.drawLine(cx - r * 0.65f, y,
cx + (i == 0? r * 0.65f: r * 0.25f), y, paint);
}
break;
}
case ICON_EDIT: {
// text cursor with side arrows: < I >
canvas.drawLine(cx, cy - r * 0.9f, cx, cy + r * 0.9f, paint);
canvas.drawLine(cx - r * 0.32f, cy - r * 0.9f,
cx + r * 0.32f, cy - r * 0.9f, paint);
canvas.drawLine(cx - r * 0.32f, cy + r * 0.9f,
cx + r * 0.32f, cy + r * 0.9f, paint);
canvas.drawLine(cx - r * 0.95f, cy, cx - r * 0.6f, cy - r * 0.35f, paint);
canvas.drawLine(cx - r * 0.95f, cy, cx - r * 0.6f, cy + r * 0.35f, paint);
canvas.drawLine(cx + r * 0.95f, cy, cx + r * 0.6f, cy - r * 0.35f, paint);
canvas.drawLine(cx + r * 0.95f, cy, cx + r * 0.6f, cy + r * 0.35f, paint);
break;
}
case ICON_TRAD: {
// 简/繁 both shown, current one enlarged (like 中/英 key),
// so the state is unambiguous
boolean tradActive = "繁".equals(tradChar);
String[] parts = {"简", "/", "繁"};
float[] sizes = {tradActive? 13f: 19f, 13f, tradActive? 19f: 13f};
paint.setStyle(Paint.Style.FILL);
paint.setTextAlign(Paint.Align.LEFT);
float total = 0;
float[] widths = new float[3];
for (int i = 0; i < 3; i++) {
paint.setTextSize(sizes[i] * density);
paint.setFakeBoldText(sizes[i] > 15f);
widths[i] = paint.measureText(parts[i]);
total += widths[i];
}
paint.setTextSize(19 * density);
Paint.FontMetrics fm = paint.getFontMetrics();
float ty = cy - (fm.ascent + fm.descent) / 2f;
float x = cx - total / 2f;
for (int i = 0; i < 3; i++) {
paint.setTextSize(sizes[i] * density);
paint.setFakeBoldText(sizes[i] > 15f);
canvas.drawText(parts[i], x, ty, paint);
x += widths[i];
}
paint.setFakeBoldText(false);
break;
}
case ICON_CHEVRON_UP:
canvas.drawLine(cx - r * 0.7f, cy + r * 0.35f, cx, cy - r * 0.4f, paint);
canvas.drawLine(cx, cy - r * 0.4f, cx + r * 0.7f, cy + r * 0.35f, paint);
break;
default: // chevron down
canvas.drawLine(cx - r * 0.7f, cy - r * 0.35f, cx, cy + r * 0.4f, paint);
canvas.drawLine(cx, cy + r * 0.4f, cx + r * 0.7f, cy - r * 0.35f, paint);
break;
}
}

/** 键盘选择 panel: grid of keyboard cards, current one highlighted. */
private void fillKeyboardsPanel(boolean dark) {
String[][] cards = {
{"拼音26键", "拼", "26", "MODE_ZH26"},
{"拼音9键", "拼", "9", "MODE_T9"},
{"英文26键", "EN", "26", "MODE_EN"},
{"英文9键", "EN", "9", "MODE_EN_T9"},
{"数字键盘", "123", "", "MODE_NUM"},
{"符号键盘", "符", "", "MODE_SYM"},
};
KeyboardView.Mode current = keyboard.getMode();
String currentCode;
switch (current) {
case T9: currentCode = "MODE_T9"; break;
case EN: currentCode = "MODE_EN"; break;
case EN_T9: currentCode = "MODE_EN_T9"; break;
case NUM: currentCode = "MODE_NUM"; break;
case SYM: currentCode = "MODE_SYM"; break;
default: currentCode = "MODE_ZH26"; break;
}
float density = getResources().getDisplayMetrics().density;
for (int start = 0; start < cards.length; start += 3) {
LinearLayout row = panelRow();
for (int i = start; i < Math.min(start + 3, cards.length); i++) {
final String[] card = cards[i];
final boolean selected = card[3].equals(currentCode);
LinearLayout cell = new LinearLayout(this);
cell.setOrientation(LinearLayout.VERTICAL);
cell.setGravity(Gravity.CENTER);
GradientDrawable bg = new GradientDrawable();
bg.setCornerRadius(12 * density);
bg.setColor(dark? 0xFF2C2C2E: 0xFFFFFFFF);
if (selected) {
bg.setStroke((int) (2 * density), 0xFF2F6FDE);
}
cell.setBackground(bg);
cell.setPadding(0, (int) (10 * density), 0, (int) (8 * density));
final int iconColor = selected? 0xFF2F6FDE
: (dark? 0xFFFFFFFF: 0xFF333333);
View icon = new View(this) {
@Override
protected void onDraw(Canvas canvas) {
super.onDraw(canvas);
float cx = getWidth() / 2f;
float cy = getHeight() / 2f;
float r = 17 * density;
Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
paint.setColor(iconColor);
paint.setStyle(Paint.Style.STROKE);
paint.setStrokeWidth(2f * density);
canvas.drawRoundRect(new RectF(cx - r * 1.25f, cy - r * 0.95f,
cx + r * 1.25f, cy + r * 0.95f),
r * 0.4f, r * 0.4f, paint);
paint.setStyle(Paint.Style.FILL);
paint.setTextAlign(Paint.Align.CENTER);
paint.setTextSize((card[1].length() > 1? 15: 19) * density);
Paint.FontMetrics fm = paint.getFontMetrics();
canvas.drawText(card[1], cx - (card[2].isEmpty()? 0: r * 0.35f),
cy - (fm.ascent + fm.descent) / 2f, paint);
if (!card[2].isEmpty()) {
paint.setTextSize(13 * density);
canvas.drawText(card[2], cx + r * 0.72f,
cy - (fm.ascent + fm.descent) / 2f, paint);
}
}
};
icon.setLayoutParams(new LinearLayout.LayoutParams(
(int) (64 * density), (int) (44 * density)));
cell.addView(icon);
TextView label = new TextView(this);
label.setText(card[0]);
label.setTextSize(14);
label.setGravity(Gravity.CENTER);
label.setTextColor(selected? 0xFF2F6FDE
: (dark? 0xFFFFFFFF: 0xFF333333));
cell.addView(label);
cell.setOnClickListener(v -> onKey(card[3]));
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
lp.setMargins((int) (5 * density), (int) (5 * density),
(int) (5 * density), (int) (5 * density));
cell.setLayoutParams(lp);
row.addView(cell);
}
panelInner.addView(row);
}
panelInner.addView(panelNote(
"手写与笔画需要识别引擎或笔画数据，与完全离线原则冲突，暂未加入。",
dark));
}

// ---- panels ----

private void togglePanel(int which) {
showPanel(panel == which? PANEL_NONE: which);
}

private void showPanel(int which) {
panel = which;
if (panelScroll == null) return;
float density = getResources().getDisplayMetrics().density;
if (which != PANEL_NONE) {
// 面板占键盘位置、与键盘同高，总高度不变，不溢出到应用
int kh = (int) (256 * density);
panelScroll.setLayoutParams(new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, kh));
if (keyboard != null) keyboard.setVisibility(View.GONE);
} else {
if (keyboard != null) keyboard.setVisibility(View.VISIBLE);
}
if (which == PANEL_NONE) {
panelScroll.setVisibility(View.GONE);
candidatePage = 0;
} else {
if (which == PANEL_CLIPBOARD &&!passwordField
&& Prefs.bool(this, Prefs.KEY_CLIPBOARD_RECORD, true)) {
String current = currentClipText();
if (current!= null) addClipboard(current);
}
panelScroll.setVisibility(View.VISIBLE);
fillPanel();
panelScroll.scrollTo(0, 0);
}
refreshCandidateBar();
}

private Button panelButton(String label, boolean dark, int textSize,
View.OnClickListener l) {
Button b = new Button(this);
b.setText(label);
b.setTextSize(textSize);
b.setAllCaps(false);
b.setBackgroundColor(dark? 0xFF2C2C2E: 0xFFFFFFFF);
b.setTextColor(dark? 0xFFFFFFFF: 0xFF111111);
float density = getResources().getDisplayMetrics().density;
b.setPadding((int) (8 * density), (int) (6 * density),
(int) (8 * density), (int) (6 * density));
b.setMinWidth(0);
b.setMinimumWidth(0);
b.setMinHeight(0);
b.setMinimumHeight(0);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.WRAP_CONTENT,
ViewGroup.LayoutParams.WRAP_CONTENT);
lp.setMargins((int) (3 * density), (int) (3 * density),
(int) (3 * density), (int) (3 * density));
b.setLayoutParams(lp);
b.setOnClickListener(l);
return b;
}

private TextView panelNote(String text, boolean dark) {
TextView tv = new TextView(this);
tv.setText(text);
tv.setTextSize(14);
tv.setTextColor(dark? 0xFFAAAAAA: 0xFF666666);
float density = getResources().getDisplayMetrics().density;
tv.setPadding((int) (12 * density), (int) (10 * density),
(int) (12 * density), (int) (10 * density));
return tv;
}

private LinearLayout panelRow() {
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
row.setGravity(Gravity.CENTER_VERTICAL);
return row;
}

private void fillPanel() {
if (panelInner == null) return;
boolean dark = Prefs.dark(this);
panelInner.removeAllViews();
switch (panel) {
case PANEL_CANDIDATES:
fillCandidatesPanel(dark);
break;
case PANEL_CLIPBOARD:
fillClipboardPanel(dark);
break;
case PANEL_PHRASES:
fillPhrasesPanel(dark);
break;
case PANEL_EDIT:
fillEditPanel(dark);
break;
case PANEL_KEYBOARDS:
fillKeyboardsPanel(dark);
break;
default:
break;
}
}

private void fillCandidatesPanel(boolean dark) {
// 极简版分列方式：按字数流式排布（1 字 5 列、4 字 2 列），
// 右侧栏上/下翻页 + 蓝色返回，面板占键盘位置同高。
float density = getResources().getDisplayMetrics().density;
java.util.List<java.util.List<Integer>> rows =
new java.util.ArrayList<>();
java.util.List<Integer> row = new java.util.ArrayList<>();
double used = 0;
for (int i = 0; i < candidates.size(); i++) {
int len = displayWord(candidates.get(i)).length();
double w = len <= 1? 0.20: len == 2? 0.25: len == 3? 0.40
: len == 4? 0.50: len == 5? 0.62: len == 6? 0.75: 0.90;
if (used + w > 1.001 &&!row.isEmpty()) {
rows.add(row);
row = new java.util.ArrayList<>();
used = 0;
}
row.add(i);
used += w;
}
if (!row.isEmpty()) rows.add(row);

int panelH = panelScroll != null? panelScroll.getHeight(): 0;
int rowsPerPage = panelH > 0
? Math.max(2, panelH / (int) (54 * density)): 4;
int pages = Math.max(1, (rows.size() + rowsPerPage - 1) / rowsPerPage);
if (candidatePage >= pages) candidatePage = pages - 1;
if (candidatePage < 0) candidatePage = 0;

LinearLayout container = new LinearLayout(this);
container.setOrientation(LinearLayout.HORIZONTAL);

LinearLayout flow = new LinearLayout(this);
flow.setOrientation(LinearLayout.VERTICAL);
int from = candidatePage * rowsPerPage;
int to = Math.min(rows.size(), from + rowsPerPage);
for (int r = from; r < to; r++) {
LinearLayout rowView = panelRow();
for (int idx: rows.get(r)) {
int len = displayWord(candidates.get(idx)).length();
float w = len <= 1? 0.20f: len == 2? 0.25f: len == 3? 0.40f
: len == 4? 0.50f: len == 5? 0.62f: len == 6? 0.75f: 0.90f;
Button b = candidateButton(candidates.get(idx), idx, dark);
b.setTextSize(19);
b.setBackgroundColor(dark? 0xFF2C2C2E: 0xFFFFFFFF);
b.setPadding((int) (4 * density), 0, (int) (4 * density), 0);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
0, (int) (48 * density), w);
lp.setMargins((int) (3 * density), (int) (3 * density),
(int) (3 * density), (int) (3 * density));
b.setLayoutParams(lp);
rowView.addView(b);
}
flow.addView(rowView);
}
container.addView(flow, new LinearLayout.LayoutParams(
0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

LinearLayout side = new LinearLayout(this);
side.setOrientation(LinearLayout.VERTICAL);
Button up = panelButton("∧", dark, 18, v -> {
if (candidatePage > 0) { candidatePage--; fillPanel(); }
});
up.setAlpha(candidatePage > 0? 1f: 0.35f);
Button down = panelButton("∨", dark, 18, v -> {
candidatePage++;
fillPanel();
});
down.setAlpha(candidatePage < pages - 1? 1f: 0.35f);
Button back = panelButton("返回", dark, 15,
v -> showPanel(PANEL_NONE));
back.setBackgroundColor(0xFF2F6FDE);
back.setTextColor(0xFFFFFFFF);
for (Button b: new Button[]{up, down, back}) {
b.setLayoutParams(new LinearLayout.LayoutParams(
(int) (56 * density), (int) (52 * density)));
side.addView(b);
}
container.addView(side);
panelInner.addView(container);
}

private void fillClipboardPanel(boolean dark) {
if (passwordField) {
panelInner.addView(panelNote("密码输入框不显示剪贴板内容。", dark));
return;
}
if (!Prefs.bool(this, Prefs.KEY_CLIPBOARD_RECORD, true)) {
panelInner.addView(panelNote(
"剪贴板记录已关闭，可在设置中开启。记录只保存在本机。", dark));
}
if (clipboardHistory.isEmpty()) {
panelInner.addView(panelNote(
"暂无剪贴板记录。复制文字后会出现在这里，点按即可粘贴。", dark));
return;
}
LinearLayout header = panelRow();
header.addView(panelNote("剪贴板（仅本机保存）", dark));
header.addView(panelButton("清空", dark, 13, v -> {
clipboardHistory.clear();
saveClipboardHistory();
fillPanel();
}));
panelInner.addView(header);
for (String text: new ArrayList<>(clipboardHistory)) {
LinearLayout row = panelRow();
String shown = text.length() > 60
? text.substring(0, 60) + "…": text;
Button b = panelButton(shown.replace("\n", " "), dark, 15, v -> {
commitComposingRaw();
InputConnection ic = getCurrentInputConnection();
if (ic!= null) ic.commitText(text, 1);
showPanel(PANEL_NONE);
});
b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
b.setLayoutParams(new LinearLayout.LayoutParams(
0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
row.addView(b);
row.addView(panelButton("✕", dark, 13, v -> {
clipboardHistory.remove(text);
saveClipboardHistory();
fillPanel();
}));
panelInner.addView(row);
}
}

private void fillPhrasesPanel(boolean dark) {
List<String> all = new ArrayList<>();
all.addAll(customPhrases());
Collections.addAll(all, BUILTIN_PHRASES);
// 自适应排满：按短语长度打包一行，按钮按长度比例撑满整行
LinearLayout row = panelRow();
int rowChars = 0;
for (String phrase: all) {
int w = Math.max(2, phrase.length());
if (rowChars > 0 && rowChars + w > 16) {
panelInner.addView(row);
row = panelRow();
rowChars = 0;
}
Button b = panelButton(phrase, dark, 15, v -> {
commitComposingRaw();
InputConnection ic = getCurrentInputConnection();
if (ic != null) ic.commitText(phrase, 1);
showPanel(PANEL_NONE);
});
float d = getResources().getDisplayMetrics().density;
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
lp.setMargins((int) (3 * d), (int) (3 * d),
(int) (3 * d), (int) (3 * d));
b.setLayoutParams(lp);
row.addView(b);
rowChars += w;
}
if (rowChars > 0) panelInner.addView(row);
panelInner.addView(panelNote(
"自定义短语可在应用设置中添加。", dark));
}

private void fillEditPanel(boolean dark) {
// Editing panel modelled on iFlytek: 3 rows x 5 columns of
// large keys, grey function column on both sides, blue 返回.
String[][] labels = {
{"Tab", "复制", "∧", "粘贴", "⌫"},
{"开头", "‹", selectMode ? "选择·开" : "选择", "›", "Del"},
{"末尾", "全选", "∨", "剪切", "返回"},
};
float[] weights = {1f, 1.25f, 1.25f, 1.25f, 1f};
float density = getResources().getDisplayMetrics().density;
for (int r = 0; r < labels.length; r++) {
LinearLayout row = panelRow();
for (int c = 0; c < labels[r].length; c++) {
String label = labels[r][c];
int style = 0; // 0 white, 1 grey, 2 blue
if (c == 0 || c == 4) style = 1;
if (label.equals("返回")) style = 2;
if (label.startsWith("选择") && selectMode) style = 2;
Button b = editKey(label, dark, style);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
0, (int) (56 * density), weights[c]);
lp.setMargins((int) (3 * density), (int) (3 * density),
(int) (3 * density), (int) (3 * density));
b.setLayoutParams(lp);
row.addView(b);
}
panelInner.addView(row);
}
}

private Button editKey(String label, boolean dark, int style) {
Button b = new Button(this);
b.setText(label);
b.setTextSize(label.length() == 1 ? 24 : 17);
b.setAllCaps(false);
float density = getResources().getDisplayMetrics().density;
android.graphics.drawable.GradientDrawable bg =
new android.graphics.drawable.GradientDrawable();
bg.setCornerRadius(8 * density);
if (style == 2) {
bg.setColor(Prefs.accentColor(this));
b.setTextColor(0xFFFFFFFF);
} else if (style == 1) {
bg.setColor(dark ? 0xFF2C2C2E : 0xFFD8D8DE);
b.setTextColor(dark ? 0xFFFFFFFF : 0xFF111111);
} else {
bg.setColor(dark ? 0xFF3A3A3C : 0xFFFFFFFF);
b.setTextColor(dark ? 0xFFFFFFFF : 0xFF111111);
}
b.setBackground(bg);
b.setPadding(0, 0, 0, 0);
b.setMinWidth(0);
b.setMinimumWidth(0);
b.setMinHeight(0);
b.setMinimumHeight(0);
b.setOnClickListener(v -> editAction(label));
return b;
}

private void editAction(String label) {
feedback();
InputConnection ic = getCurrentInputConnection();
switch (label) {
case "Tab":
sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB);
break;
case "∧":
sendCursorKey(KeyEvent.KEYCODE_DPAD_UP);
break;
case "∨":
sendCursorKey(KeyEvent.KEYCODE_DPAD_DOWN);
break;
case "‹":
sendCursorKey(KeyEvent.KEYCODE_DPAD_LEFT);
break;
case "›":
sendCursorKey(KeyEvent.KEYCODE_DPAD_RIGHT);
break;
case "开头":
sendCursorKey(KeyEvent.KEYCODE_MOVE_HOME);
break;
case "末尾":
sendCursorKey(KeyEvent.KEYCODE_MOVE_END);
break;
case "⌫":
sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
break;
case "Del":
if (ic != null) ic.deleteSurroundingTextInCodePoints(0, 1);
break;
case "返回":
showPanel(PANEL_NONE);
break;
case "←":
sendCursorKey(KeyEvent.KEYCODE_DPAD_LEFT);
break;
case "→":
sendCursorKey(KeyEvent.KEYCODE_DPAD_RIGHT);
break;
case "↑":
sendCursorKey(KeyEvent.KEYCODE_DPAD_UP);
break;
case "↓":
sendCursorKey(KeyEvent.KEYCODE_DPAD_DOWN);
break;
case "行首":
sendCursorKey(KeyEvent.KEYCODE_MOVE_HOME);
break;
case "行尾":
sendCursorKey(KeyEvent.KEYCODE_MOVE_END);
break;
case "全选":
if (ic!= null) ic.performContextMenuAction(android.R.id.selectAll);
break;
case "复制":
if (ic!= null) ic.performContextMenuAction(android.R.id.copy);
break;
case "剪切":
if (ic!= null) ic.performContextMenuAction(android.R.id.cut);
break;
case "粘贴":
if (ic!= null) ic.performContextMenuAction(android.R.id.paste);
break;
case "⌦":
if (ic!= null) ic.deleteSurroundingTextInCodePoints(0, 1);
break;
case "撤销":
if (ic!= null) ic.performContextMenuAction(android.R.id.undo);
break;
case "重做":
if (ic!= null) ic.performContextMenuAction(android.R.id.redo);
break;
case "删词":
if (ic!= null) deleteWordBeforeCursor(ic);
break;
case "清空输入":
if (ic!= null) {
ic.performContextMenuAction(android.R.id.selectAll);
ic.commitText("", 1);
}
break;
case "收起键盘":
requestHideSelf(0);
break;
case "关闭":
showPanel(PANEL_NONE);
break;
default:
if (label.startsWith("选择") || label.startsWith("选字")) {
selectMode =!selectMode;
fillPanel();
}
break;
}
}

private void sendCursorKey(int keyCode) {
if (selectMode) {
long now = android.os.SystemClock.uptimeMillis();
InputConnection ic = getCurrentInputConnection();
if (ic == null) return;
ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN,
keyCode, 0, KeyEvent.META_SHIFT_ON));
ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP,
keyCode, 0, KeyEvent.META_SHIFT_ON));
} else {
sendDownUpKeyEvents(keyCode);
}
}

// ---- root layout (wrap-content height, overlay follows) ----

private static final class InputRootLayout extends FrameLayout {
InputRootLayout(Context ctx) {
super(ctx);
}

@Override
protected void onMeasure(int widthSpec, int heightSpec) {
int w = MeasureSpec.getSize(widthSpec);
int h = MeasureSpec.getSize(heightSpec);
getChildAt(0).measure(
MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
View content = getChildAt(1);
content.measure(widthSpec,
MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
if (getChildCount() > 2) {
getChildAt(2).measure(
MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
}
setMeasuredDimension(w, h);
}

@Override
protected void onLayout(boolean changed, int l, int t, int r, int b) {
int w = r - l;
int h = b - t;
getChildAt(0).layout(0, 0, w, h);
View content = getChildAt(1);
int ch = content.getMeasuredHeight();
content.layout(0, h - ch, w, h);
if (getChildCount() > 2) {
getChildAt(2).layout(0, 0, w, h);
}
}
}
}
