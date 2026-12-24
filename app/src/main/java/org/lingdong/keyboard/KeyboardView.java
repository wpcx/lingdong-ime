package org.lingdong.keyboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
* Custom-drawn keyboard. Modes: Chinese 26-key, Chinese T9 nine-grid,
* English 26-key, number pad, symbol panel (3 pages). Letter keys
* long-press for numbers/symbols; sliding on the space bar moves the
* cursor; swiping left on delete removes the previous word.
*
* The enlarged key-preview bubble is drawn by PreviewOverlay, a
* transparent view layered over the whole input view in ImeService
* (not a PopupWindow: popup windows are unreliable inside the IME
* window on some devices and simply never appeared). Drawing the
* bubble in root coordinates keeps it inside the IME window, so
* first-row bubbles paint over the candidate-bar area instead of
* being clipped at this view's top edge (v1.4 drew it in this
* view's onDraw and first-row bubbles were clipped away). The
* bubble height (52dp) plus gap fits inside the 54dp candidate
* bar above the keyboard.
*
* Shift and Enter icons are drawn with Canvas paths, not font
* glyphs: the ⇧/⏎ glyphs are missing or faint in some device fonts.
*/
public final class KeyboardView extends View {

public enum Mode { ZH, T9, EN, EN_T9, NUM, SYM}

public interface Listener {
void onKey(String code);
}

static final class Key {
final String label;
final String code;
float x, y, w, h;
boolean accent;
boolean textLabel;
boolean noBackground; // side punctuation column segment
boolean selected;     // symbol tab / lock active state
boolean t9Letters;    // nine-grid letter key, larger label
String sublabel;   // small hint: T9 letters or long-press character
String longCode;   // code fired on long press, or null

Key(String label, String code) {
this.label = label;
this.code = code;
}

Key accent() {
accent = true;
return this;
}

/** Function/text label: drawn at the unified label size. */
Key textLabel() {
textLabel = true;
return this;
}

Key noBackground() {
noBackground = true;
return this;
}

Key selected() {
selected = true;
return this;
}

Key t9Letters() {
t9Letters = true;
return this;
}

Key sub(String sublabel) {
this.sublabel = sublabel;
return this;
}

Key longPress(String ch) {
this.longCode = "LONGCHAR:" + ch;
this.sublabel = ch;
return this;
}
}

private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
private final List<List<Key>> rows = new ArrayList<>();
private final List<Key> allKeys = new ArrayList<>();
// nine-grid left punctuation column (one tall key, five segments)
private final List<Key> sideKeys = new ArrayList<>();
private String enterLabel = "换行";
private Mode mode = Mode.ZH;
private Mode returnMode = Mode.ZH;
private Mode zhReturnMode = Mode.ZH; // 中文键盘形态：26键或九键
private boolean enNumRow; // ab 进入的带数字行英文界面
// nine-grid left column: syllable options while composing (null = punctuation)
private java.util.List<String> t9SideOptions = null;
private boolean composingActive = false;

public void setT9SideOptions(java.util.List<String> options) {
// Always rebuild, whatever the current mode: clearing the
// options while another keyboard is showing must not leave
// the old syllables baked into the nine-grid rows, ready to
// resurface when the user switches back to T9 (Bbb's
// screenshot: xiao/xian left column over a zhi'hui'
// composition). Copy the list so later mutation by the
// caller cannot change what is on screen either.
t9SideOptions = (options == null || options.isEmpty())
? null : new ArrayList<>(options);
buildRows();
invalidate();
}

public void setComposingActive(boolean active) {
if (composingActive != active) {
composingActive = active;
buildRows();
invalidate();
}
}
private boolean caps = false;
private boolean capsLock = false;
private int symbolPage = 0;
private int symbolTab = 1; // 0常用 1中文 2英文 3网址 4数学 5邮箱 6特殊
private boolean symbolLocked = false;
private boolean dark = false;
private Key pressed;
private Listener listener;
private int accentColor = 0xFF3A6EA5;
private int iconOverride = 0;
private float heightScale = 1f;
private int oneHanded = 0; // 0 off, 1 left, 2 right
private boolean numberRow = false;
private boolean longPressEnabled = true;
private float downX;
private float lastSwipeX;
private boolean longFired = false;
// long-press selection bubble: [lowercase, UPPERCASE, symbol]
private String[] longOptions;
private int longSelected = 1;
private boolean longActive = false;
private boolean swipeFired = false;
private Runnable longTask;
private PreviewOverlay previewOverlay;
private final Handler handler = new Handler(Looper.getMainLooper());
private Runnable repeatTask;
private boolean repeatFired = false;
// Multi-touch: each finger tracks its own key, so fast two-thumb typing
// does not let the second finger overwrite the first finger's key and
// swallow it on release (same bug fixed in the minimal IME v1.10.0-test2).
// The first finger down is the primary: it owns long-press, space/delete
// swipes and delete repeat. Later fingers are plain taps that fire on
// their own release; if the primary lifts first, the next finger is
// promoted to primary. `pressed` stays the most recent finger's key for
// the highlight/preview bubble.
private final java.util.LinkedHashMap<Integer, Key> activePointers =
new java.util.LinkedHashMap<>();
private final java.util.HashMap<Integer, Float> pointerDownX =
new java.util.HashMap<>();
private final java.util.HashSet<Integer> consumedPointers =
new java.util.HashSet<>();
private int primaryPointerId = -1;

// long-press character for each letter key (numbers / symbols)
private static final java.util.Map<String, String> LONG_PRESS =
new java.util.HashMap<>();
static {
String[][] pairs = {
{"q", "1"}, {"w", "2"}, {"e", "3"}, {"r", "4"}, {"t", "5"},
{"y", "6"}, {"u", "7"}, {"i", "8"}, {"o", "9"}, {"p", "0"},
{"a", "@"}, {"s", "#"}, {"d", "$"}, {"f", "%"}, {"g", "&"},
{"h", "-"}, {"j", "+"}, {"k", "("}, {"l", ")"},
{"z", "*"}, {"x", "\""}, {"c", "'"}, {"v", ":"}, {"b", ";"},
{"n", "!"}, {"m", "?"}};
for (String[] pair : pairs) LONG_PRESS.put(pair[0], pair[1]);
}

// Symbol panel (iFlytek-style tabs): 常用 / 中文 / 英文 / 网址 /
// 数学 / 邮箱 / 特殊. Chinese tab is full-width punctuation,
// English tab half-width; 常用 follows the current language.
// No emoji tab, no links. Grid is 4 columns x 4 rows per page,
// right rail: lock / page up / page down / blue 返回.
private static final String[] SYMBOL_TABS =
{"常用", "中文", "英文", "网址", "数学", "邮箱", "特殊"};
private static final String[] SYMBOLS_COMMON_ZH =
{"，", "。", "？", "！", "、", "；", "：", "“",
 "”", "‘", "’", "《", "》", "（", "）", "…"};
private static final String[] SYMBOLS_COMMON_EN =
{",", ".", "?", "!", ":", ";", "~", "_",
 "-", "\"", "'", "/", "@", "*", "+", "…"};
private static final String[][] SYMBOL_PAGES = {
null, // 常用 resolved by language
{"，", "。", "？", "！", "、", "；", "：", "…",
 "—", "·", "“", "”", "‘", "’", "《", "》",
 "〈", "〉", "（", "）", "【", "】", "〔", "〕",
 "「", "」", "『", "』", "％", "‰", "～", "＠"},
{",", ".", "?", "!", ":", ";", "…", "~",
 "_", "-", "\"", "'", "/", "@", "*", "+",
 "(", ")", "[", "]", "{", "}", "<", ">",
 "\\", "|", "^", "&", "`", "#", "$", "%"},
{".com", ".cn", ".net", ".org", "www.", "http://", "https://", "/",
 ":", "@", ".", "-", "_", "?", "=", "&",
 "#", ".com.cn", ".edu", ".gov", ".io", ".me", ".tv", ".cc"},
{"+", "-", "×", "÷", "=", "≠", "<", ">",
 "≤", "≥", "%", "‰", "√", "π", "∞", "±",
 "≈", "°", "℃", "α", "β", "γ", "θ", "λ",
 "μ", "σ", "ω", "Δ", "Σ", "Ω", "∏", "∫"},
{"@", ".com", ".cn", ".net", "163", "qq", "gmail", "sina",
 "126", "outlook", "hotmail", "yahoo", "foxmail", ".", "_", "-"},
{"¥", "$", "€", "£", "©", "®", "°", "℃",
 "§", "★", "☆", "●", "○", "■", "□", "▲",
 "△", "◆", "◇", "①", "②", "③", "④", "⑤",
 "⑥", "⑦", "⑧", "⑨", "⑩", "※", "†", "‡"},
};

public KeyboardView(Context ctx) {
super(ctx);
// Software layer so the preview bubble can paint above this
// view's top edge (hardware display lists clip to bounds).
setLayerType(View.LAYER_TYPE_SOFTWARE, null);
buildRows();
}

@Override
protected void onAttachedToWindow() {
super.onAttachedToWindow();
// Let the first-row preview bubble draw up into the candidate
// bar area: no ancestor may clip its children.
ViewParent p = getParent();
while (p instanceof ViewGroup) {
ViewGroup g = (ViewGroup) p;
g.setClipChildren(false);
g.setClipToPadding(false);
p = g.getParent();
}
}

public void setListener(Listener l) {
listener = l;
}

public void setPreviewOverlay(PreviewOverlay overlay) {
previewOverlay = overlay;
if (overlay != null) overlay.keyboard = this;
}

@Override
public void invalidate() {
super.invalidate();
// Keep the preview bubble in sync with pressed-state changes.
if (previewOverlay != null) previewOverlay.invalidate();
}

/**
* Transparent overlay covering the whole input view; draws the
* enlarged preview bubble above the pressed key in root
* coordinates so first-row bubbles are never clipped.
*/
public static final class PreviewOverlay extends View {
private KeyboardView keyboard;

public PreviewOverlay(Context ctx) {
super(ctx);
setClickable(false);
setFocusable(false);
}

@Override
protected void onDraw(Canvas canvas) {
if (keyboard == null || keyboard.pressed == null) return;
keyboard.layoutKeys();
int[] kbLoc = new int[2];
int[] myLoc = new int[2];
keyboard.getLocationInWindow(kbLoc);
getLocationInWindow(myLoc);
canvas.save();
canvas.translate(kbLoc[0] - myLoc[0], kbLoc[1] - myLoc[1]);
keyboard.drawPreviewBubble(canvas, keyboard.pressed);
canvas.restore();
}
}

public void setDark(boolean dark) {
this.dark = dark;
invalidate();
}

/** Apply appearance/behaviour settings; rebuilds rows if needed. */
public void applyConfig(boolean dark, int accentColor, float heightScale,
int oneHanded, boolean numberRow, boolean longPressEnabled) {
this.dark = dark;
this.accentColor = accentColor;
this.heightScale = heightScale;
this.oneHanded = oneHanded;
this.numberRow = numberRow;
this.longPressEnabled = longPressEnabled;
buildRows();
requestLayout();
invalidate();
}

public boolean isChineseMode() {
return mode == Mode.ZH || mode == Mode.T9;
}

public Mode getMode() {
return mode;
}

public boolean isCaps() {
return caps || capsLock;
}

public void setMode(Mode m) {
if (m == Mode.NUM || m == Mode.SYM) {
if (mode == Mode.ZH || mode == Mode.T9 || mode == Mode.EN
|| mode == Mode.EN_T9) returnMode = mode;
} else {
returnMode = m;
}
mode = m;
pressed = null;
// A mode switch always settles the old composition first
// (ImeService.onKey), so no syllable options or composing
// state may carry into the new keyboard. The service
// recomputes the left column for the live composition
// right after the switch (owner check in
// refreshCandidateBar); clearing here means a stale column
// can never be painted in between.
t9SideOptions = null;
composingActive = false;
buildRows();
requestLayout();
invalidate();
}

public void setZhReturnMode(Mode m) {
zhReturnMode = m;
}

public Mode getReturnMode() {
return returnMode;
}

/** Nine-grid enter key label follows the editor action (搜索/发送/…). */
public void setEnterLabel(String label) {
enterLabel = (label == null || label.isEmpty()) ? "换行" : label;
if (mode == Mode.T9 || mode == Mode.EN_T9) {
buildRows();
invalidate();
}
}

/** Returns true if the key was a mode/shift key handled internally. */
public boolean handleInternal(String code) {
if (code.startsWith("SYM_TAB:")) {
symbolTab = Integer.parseInt(code.substring(8));
symbolPage = 0;
buildRows();
invalidate();
return true;
}
switch (code) {
case "MODE_EN":
if (mode == Mode.T9) zhReturnMode = Mode.T9;
else if (mode == Mode.ZH) zhReturnMode = Mode.ZH;
enNumRow = false;
setMode(Mode.EN);
return true;
case "MODE_EN_NUM":
zhReturnMode = Mode.T9;
enNumRow = true;
setMode(Mode.EN);
return true;
case "MODE_ZH":
enNumRow = false;
// 切回中文形态以配置为准：九键配置回九键，26键配置回26键
zhReturnMode = Prefs.integer(getContext(), Prefs.KEY_ZH_LAYOUT, 0) == 1
? Mode.T9: Mode.ZH;
setMode(zhReturnMode);
return true;
case "MODE_ZH26":
enNumRow = false;
zhReturnMode = Mode.ZH;
setMode(Mode.ZH);
return true;
case "MODE_T9":
enNumRow = false;
zhReturnMode = Mode.T9;
setMode(Mode.T9);
return true;
case "MODE_EN_T9":
enNumRow = false;
setMode(Mode.EN_T9);
return true;
case "MODE_NUM":
setMode(Mode.NUM);
return true;
case "MODE_SYM":
// Default tab follows the current language: Chinese mode
// opens the 中文 (full-width) tab, English mode the 英文
// (half-width) tab, always on the first page.
symbolTab = (mode == Mode.EN || mode == Mode.EN_T9) ? 2 : 1;
symbolPage = 0;
setMode(Mode.SYM);
return true;
case "MODE_BACK":
setMode(returnMode);
return true;
case "SHIFT":
if (capsLock) {
capsLock = false;
caps = false;
} else if (caps) {
capsLock = true;
} else {
caps = true;
}
buildRows();
invalidate();
return true;
case "SYM_PAGE":
symbolPage = (symbolPage + 1) % symbolPageCount();
buildRows();
invalidate();
return true;
case "SYM_PREV":
if (symbolPage > 0) symbolPage--;
buildRows();
invalidate();
return true;
case "SYM_NEXT":
if (symbolPage < symbolPageCount() - 1) symbolPage++;
buildRows();
invalidate();
return true;
case "SYM_NONE":
return true;
case "SYM_LOCK":
symbolLocked = !symbolLocked;
buildRows();
invalidate();
return true;
default:
return false;
}
}

private String[] symbolItems() {
if (symbolTab == 0) {
return (returnMode == Mode.EN || returnMode == Mode.EN_T9)
? SYMBOLS_COMMON_EN : SYMBOLS_COMMON_ZH;
}
return SYMBOL_PAGES[symbolTab];
}

private int symbolPageCount() {
return Math.max(1, (symbolItems().length + 15) / 16);
}

/** Symbol panel lock: locked = stay in panel after picking. */
public boolean isSymbolLocked() {
return symbolLocked;
}

/** After typing a letter in English mode, drop one-shot shift. */
public void afterLetter() {
if (mode == Mode.EN && caps &&!capsLock) {
caps = false;
buildRows();
invalidate();
}
}

private void buildRows() {
rows.clear();
allKeys.clear();
sideKeys.clear();
switch (mode) {
case ZH:
addLetterRows(true);
break;
case T9:
addT9Rows(false);
break;
case EN_T9:
addT9Rows(true);
break;
case EN:
addLetterRows(false);
break;
case NUM:
addNumberRows();
break;
case SYM:
addSymbolRows();
break;
}
for (List<Key> row: rows) allKeys.addAll(row);
allKeys.addAll(sideKeys);
}

private List<Key> rowOf(String letters) {
List<Key> row = new ArrayList<>();
for (int i = 0; i < letters.length(); i++) {
String ch = letters.substring(i, i + 1);
// Chinese keyboard: key faces (and preview bubble, which draws the
// label) always show uppercase, but the code stays lowercase so
// pinyin composing/candidate lookup is unchanged.
// English keyboard: label and code follow caps state as before.
Key key;
if (mode == Mode.ZH) {
key = new Key(ch.toUpperCase(), "CHAR:" + ch);
} else {
String label = isCaps()? ch.toUpperCase(): ch;
key = new Key(label, "CHAR:" + label);
}
String lp = LONG_PRESS.get(ch);
if (lp != null && mode == Mode.ZH) {
    // 中文模式长按标点出全角，英文模式出半角
    switch (lp) {
        case ":": lp = "："; break;
        case ";": lp = "；"; break;
        case "!": lp = "！"; break;
        case "?": lp = "？"; break;
        case "\"": lp = "“"; break;
        case "'": lp = "‘"; break;
        case "(": lp = "（"; break;
        case ")": lp = "）"; break;
        default: break;
    }
}
if (lp != null) key.longPress(lp);
row.add(key);
}
return row;
}

private void addLetterRows(boolean zh) {
boolean enFromT9 = !zh && enNumRow;
if (numberRow || enFromT9) {
List<Key> numRow = new ArrayList<>();
for (String d : new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"}) {
numRow.add(new Key(d, "CHAR:" + d).noBackground().textLabel());
}
rows.add(numRow);
}
rows.add(rowOf("qwertyuiop"));
rows.add(rowOf("asdfghjkl"));
List<Key> r3 = new ArrayList<>();
if (zh) {
// apostrophe separates syllables, e.g. xi'an
r3.add(new Key("'", "CHAR:'").accent().textLabel());
} else {
// Label unused for drawing (icon is canvas-drawn); kept as
// a plain description of the key.
r3.add(new Key("SHIFT", "SHIFT").accent());
}
r3.addAll(rowOf("zxcvbnm"));
r3.add(new Key("⌫", "DEL").accent());
rows.add(r3);

List<Key> r4 = new ArrayList<>();
if (zh) {
r4.add(new Key("123", "MODE_NUM").accent().textLabel());
r4.add(new Key("中/英", "MODE_EN").accent().textLabel());
r4.add(new Key("，", "CHAR:，").textLabel());
r4.add(new Key("空格", "SPACE").textLabel());
r4.add(new Key("。", "CHAR:。").textLabel());
r4.add(new Key("符", "MODE_SYM").accent().textLabel());
} else if (enFromT9) {
// 讯飞式：123 符 @ 空格 . 回车 返回（蓝色，点返回回九键）
r4.add(new Key("123", "MODE_NUM").accent().textLabel());
r4.add(new Key("符", "MODE_SYM").accent().textLabel());
r4.add(new Key("@", "CHAR:@").textLabel());
r4.add(new Key("空格", "SPACE").textLabel());
r4.add(new Key(".", "CHAR:.").textLabel());
r4.add(new Key("ENTER", "ENTER").accent());
r4.add(new Key("返回", "MODE_ZH").accent().textLabel());
rows.add(r4);
return;
} else {
r4.add(new Key("123", "MODE_NUM").accent().textLabel());
r4.add(new Key("中/英", "MODE_ZH").accent().textLabel());
r4.add(new Key(",", "CHAR:,").textLabel());
r4.add(new Key("空格", "SPACE").textLabel());
r4.add(new Key(".", "CHAR:.").textLabel());
r4.add(new Key("符", "MODE_SYM").accent().textLabel());
}
r4.add(new Key("ENTER", "ENTER").accent());
rows.add(r4);
}

private void addNumberRows() {
// iFlytek-style number pad (Bbb's screenshot, measured):
// left symbol column + - / : @ (one tall column, 5 segments),
// main 3x3 digits + bottom row punct/0/punct, right column
// delete / space / enter / blue back. Punctuation follows the
// language we came from: Chinese full-width, English half-width.
boolean en = returnMode == Mode.EN || returnMode == Mode.EN_T9;
for (String sym : new String[]{"+", "-", "/", ":", "@"}) {
sideKeys.add(new Key(sym, "CHAR:" + sym).noBackground().textLabel());
}
String[][] grid = {
{"1", "2", "3"},
{"4", "5", "6"},
{"7", "8", "9"},
{en ? "," : "，", "0", en ? "." : "。"},
};
String[] railLabels = {"⌫", "空格", "ENTER", "返回"};
String[] railCodes = {"DEL", "SPACE", "ENTER", "MODE_BACK"};
for (int r = 0; r < 4; r++) {
List<Key> row = new ArrayList<>();
for (int c = 0; c < 3; c++) {
Key k = new Key(grid[r][c], "CHAR:" + grid[r][c]);
if (r == 3 && c != 1) k.textLabel();
row.add(k);
}
Key rail = new Key(railLabels[r], railCodes[r]).accent();
if (r == 1 || r == 3) rail.textLabel();
row.add(rail);
rows.add(row);
}
}

private void addT9Rows(boolean english) {
// Nine-grid layout modelled on the iFlytek screenshot Bbb sent:
// left column shows pinyin syllable options while composing
// (mi / ni / m / n / o), punctuation when idle; right column
// delete / 中/英 / 123 / 清除 (enter label when idle); bottom row
// ， 空格 。. Letter keys show no digits (long-press for digit).
if (!english && t9SideOptions != null) {
for (String syl: t9SideOptions) {
sideKeys.add(new Key(syl, "T9SYL:" + syl).noBackground().textLabel());
}
} else {
String[][] side = english? new String[][]{
{",", "CHAR:,"}, {".", "CHAR:."}, {"?", "CHAR:?"},
{"!", "CHAR:!"}, {"…", "MODE_SYM"},
}: new String[][]{
{"，", "CHAR:，"}, {"。", "CHAR:。"}, {"？", "CHAR:？"},
{"！", "CHAR:！"}, {"…", "MODE_SYM"},
};
for (String[] seg : side) {
sideKeys.add(new Key(seg[0], seg[1]).noBackground().textLabel());
}
}
String[][] letters = {
{"ABC", "2"}, {"DEF", "3"}, {"GHI", "4"}, {"JKL", "5"},
{"MNO", "6"}, {"PQRS", "7"}, {"TUV", "8"}, {"WXYZ", "9"},
};
int li = 0;
for (int r = 0; r < 3; r++) {
List<Key> row = new ArrayList<>();
if (r == 0) {
row.add(new Key("^_^", "PHRASES").t9Letters());
}
for (int c = 0; c < (r == 0 ? 2 : 3); c++) {
Key k = new Key(letters[li][0], "T9:" + letters[li][1]).t9Letters();
k.longCode = "LONGCHAR:" + letters[li][1];
row.add(k);
li++;
}
if (r == 0) {
row.add(new Key("⌫", "DEL").accent());
} else if (r == 1) {
if (composingActive && !english) {
row.add(new Key("分词", "T9_SEGMENT").accent().textLabel());
} else if (english) {
row.add(new Key("中文", "MODE_T9").accent().textLabel());
} else {
row.add(new Key("ab", "MODE_EN_NUM").accent().textLabel());
}
} else {
row.add(new Key("123", "MODE_NUM").accent().textLabel());
}
rows.add(row);
}
List<Key> r4 = new ArrayList<>();
if (composingActive) {
r4.add(new Key(english? ",": "，", english? "CHAR:,": "CHAR:，")
.textLabel());
r4.add(new Key("空格", "SPACE").textLabel());
r4.add(new Key(english? ".": "。", english? "CHAR:.": "CHAR:。")
.textLabel());
} else {
r4.add(new Key("符", "MODE_SYM").accent().textLabel());
r4.add(new Key("空格", "SPACE").textLabel());
r4.add(new Key("中/英", english? "MODE_T9": "MODE_EN")
.accent().textLabel());
}
r4.add(composingActive
? new Key("清除", "CLEAR_COMPOSING").accent().textLabel()
: new Key(enterLabel, "ENTER").accent().textLabel());
rows.add(r4);
}

private void addSymbolRows() {
// Tab row on top, then a 4x4 symbol grid with a right rail
// (lock / page up / page down / blue 返回), iFlytek-style.
List<Key> tabs = new ArrayList<>();
for (int i = 0; i < SYMBOL_TABS.length; i++) {
Key t = new Key(SYMBOL_TABS[i], "SYM_TAB:" + i).accent().textLabel();
if (i == symbolTab) t.selected();
tabs.add(t);
}
rows.add(tabs);
String[] items = symbolItems();
int base = symbolPage * 16;
String[][] rail = {
{symbolLocked ? "已锁" : "锁定", "SYM_LOCK"},
{"^", "SYM_PREV"},
{"v", "SYM_NEXT"},
{"返回", "MODE_BACK"},
};
for (int r = 0; r < 4; r++) {
List<Key> row = new ArrayList<>();
for (int c = 0; c < 4; c++) {
int idx = base + r * 4 + c;
if (idx < items.length) {
row.add(new Key(items[idx], "CHAR:" + items[idx]).textLabel());
} else {
row.add(new Key("", "SYM_NONE").textLabel());
}
}
Key railKey = new Key(rail[r][0], rail[r][1]).accent().textLabel();
if (r == 0 && symbolLocked) railKey.selected();
row.add(railKey);
rows.add(row);
}
}

private float rowHeightPx() {
float density = getResources().getDisplayMetrics().density;
// Row pitch: iFlytek screenshots measured 57dp pitch / 52dp
// keys / 5dp gaps (test6). Bbb then asked twice for a taller
// keyboard with bigger gaps between keys to cut mis-touches
// (test7: 62dp pitch / 8dp gap; test8: one step taller
// again): pitch was 67dp / keys area 268dp. test16 lowered
// the candidate bar 60 -> 48dp and gave the 12dp to the
// keys: pitch 70dp. test17 lowered the bar 48 -> 40dp
// (text back to 20sp) and gave the 8dp to the keys:
// pitch 72dp, 9dp gap, keys 63dp tall, keys area
// 4 x 72 = 288dp, total height unchanged. Symbol panel has an extra tab
// row and a 5th (number) row likewise, so their pitch is
// smaller to keep total height near the 4-row board.
// Height setting still scales all; the middle setting is this.
// Pitch comes from the ACTUAL row count, never from the
// numberRow/enNumRow flags: enNumRow stays set after the
// ab English layout, so flag-based pitch made every 4-row
// board switched to afterwards 4 x 57.6 = 230dp tall
// instead of 288dp (Bbb: 切换一次带数字的26键后变矮了).
// Keys area is always 264dp: 4 rows -> 66dp pitch
// (57dp keys, 9dp gap), 5 rows (number row / symbol
// tabs) -> 52.8dp pitch. test19 lowered the total
// 328 -> 304dp (Bbb: the height bug had masked the
// earlier raises, so it had crept too tall).
int n = Math.max(1, rows.size());
float base = 264f / n;
base *= heightScale;
return base * density;
}

@Override
protected void onMeasure(int widthSpec, int heightSpec) {
int w = MeasureSpec.getSize(widthSpec);
int h = (int) (rowHeightPx() * rows.size()) + getPaddingTop() + getPaddingBottom();
setMeasuredDimension(w, h);
}

private void layoutKeys() {
float density = getResources().getDisplayMetrics().density;
// Gap 9dp (5dp iFlytek-measured -> 8dp test7 -> 9dp test8)
// for fewer mis-touches; side margin 6dp, top/bottom margin
// 4dp so the first/last key rows sit symmetric inside the
// measured height.
float gap = 9f * density;
float pad = 6f * density;
float padY = 4f * density;
float rowH = rowHeightPx();
float fullW = getWidth() - pad * 2;
float availW = oneHanded == 0? fullW: fullW * 0.82f;
float offsetX = oneHanded == 2? fullW - availW: 0f;
for (int r = 0; r < rows.size(); r++) {
List<Key> row = rows.get(r);
float totalWeight = 0;
for (Key k: row) totalWeight += weightOf(k);
// Centre the short second letter row (asdfghjkl, 9 keys) inside the
// same 10-unit grid as the first row: reserve one extra unit so the
// half-key indent on each side cannot push the last key off-screen.
boolean indentRow = (mode == Mode.ZH || mode == Mode.EN)
&& r == rows.size() - 3;
if (indentRow) totalWeight += 1f;
boolean hasSide = mode == Mode.T9 || mode == Mode.EN_T9
|| mode == Mode.NUM;
if (hasSide) totalWeight += 0.98f; // side column
// Rows with a side column also have the gap between it and
// the first key; without it the row overflowed by one gap.
float gaps = gap * (row.size() - 1) + (hasSide ? gap : 0f);
float unit = (availW - gaps) / totalWeight;
float x = pad + offsetX;
if (hasSide) {
// left column (syllables/punctuation/symbols) + 4 columns
float sideW = unit * 0.98f;
float segH = (rowH * rows.size() - gap) / sideKeys.size();
for (int i = 0; i < sideKeys.size(); i++) {
Key sk = sideKeys.get(i);
sk.x = x;
sk.y = padY + i * segH;
sk.w = sideW;
sk.h = segH;
}
x += sideW + gap;
}
if (indentRow) x += unit * 0.5f;
for (Key k: row) {
k.w = unit * weightOf(k);
k.h = rowH - gap;
k.x = x;
k.y = padY + r * rowH;
x += k.w + gap;
}
}
}

private float weightOf(Key k) {
// Number pad measured like T9: side 51.5dp, digit keys 75.5dp,
// right rail 50.5dp on a 360dp screen -> weights 0.98/1.35/0.9
// (side weight is added in layoutKeys).
if (mode == Mode.NUM) {
switch (k.code) {
case "DEL":
case "SPACE":
case "ENTER":
case "MODE_BACK":
return 0.9f;   // right rail
default:
return 1.35f;  // digit grid + bottom punctuation
}
}
if (mode == Mode.T9 || mode == Mode.EN_T9) {
if ("中/英".equals(k.label) || "符".equals(k.label)
|| "SPACE".equals(k.code)) return 1.35f;
switch (k.code) {
case "DEL":
case "T9_SEGMENT":
case "MODE_EN_T9":
case "MODE_T9":
case "MODE_EN":
case "MODE_EN_NUM":
case "MODE_NUM":
case "ENTER":
case "CLEAR_COMPOSING":
return 0.9f; // right-hand column (measured 50.5dp vs 75.5dp grid)
default:
return 1.35f; // letter grid, ，, 空格, 。
}
}
if (mode == Mode.SYM) {
// tabs share the width evenly; symbol cells wider than rail
if (k.code.startsWith("SYM_TAB:")) return 1f;
switch (k.code) {
case "SYM_LOCK":
case "SYM_PREV":
case "SYM_NEXT":
case "MODE_BACK":
return 1f;   // right rail
default:
return 1.35f; // symbol grid
}
}
if (mode == Mode.EN && enNumRow) {
switch (k.code) {
case "SPACE": return 2.6f;
case "ENTER": return 1.5f;
case "MODE_ZH": return 1.5f;
case "MODE_NUM":
case "MODE_SYM": return 1.3f;
case "DEL":
case "SHIFT": return 1.5f;
default: return 1.0f;
}
}
switch (k.code) {
case "SPACE":
return 2.6f;
case "DEL":
case "SHIFT":
case "CHAR:'": // zh third-row left key, same width as shift/ab
case "ENTER":
case "MODE_EN":
case "MODE_ZH":
case "MODE_T9":
case "MODE_NUM":
case "MODE_SYM":
case "MODE_BACK":
case "SYM_PAGE":
return 1.5f;
default:
return 1f;
}
}

// ---- drawing ----

private int textColor() {
return dark? 0xFFFFFFFF: 0xFF111111;
}

/** Solid-icon colour: black on light theme, white on dark. */
private int solidColor() {
if (iconOverride != 0) return iconOverride;
return dark? 0xFFFFFFFF: 0xFF000000;
}

private int iconColor(Key k, float scale) {
if (scale == 1f && k == pressed) return 0xFFFFFFFF;
return solidColor();
}

@Override
protected void onDraw(Canvas canvas) {
layoutKeys();
float density = getResources().getDisplayMetrics().density;
int bg = dark? 0xFF1C1C1E: 0xFFECECF0;
int keyBg = dark? 0xFF3A3A3C: 0xFFFFFFFF;
int accentBg = dark? 0xFF2C2C2E: 0xFFD8D8DE;
int pressedBg = accentColor;
canvas.drawColor(bg);
if (oneHanded != 0) {
// shade the unused side strip in one-handed mode
paint.setStyle(Paint.Style.FILL);
paint.setColor(dark? 0xFF141416: 0xFFDCDCE2);
float stripW = getWidth() * 0.18f;
if (oneHanded == 1) {
canvas.drawRect(getWidth() - stripW, 0, getWidth(), getHeight(), paint);
} else {
canvas.drawRect(0, 0, stripW, getHeight(), paint);
}
}
RectF rect = new RectF();
if ((mode == Mode.T9 || mode == Mode.EN_T9 || mode == Mode.NUM)
&& !sideKeys.isEmpty()) {
// one tall rounded key behind the punctuation segments
Key first = sideKeys.get(0);
Key last = sideKeys.get(sideKeys.size() - 1);
rect.set(first.x, first.y, first.x + first.w, last.y + last.h);
paint.setStyle(Paint.Style.FILL);
paint.setColor(keyBg);
canvas.drawRoundRect(rect, 8f * density, 8f * density, paint);
}
for (Key k: allKeys) {
if (!k.noBackground) {
rect.set(k.x, k.y, k.x + k.w, k.y + k.h);
paint.setStyle(Paint.Style.FILL);
paint.setColor(k == pressed || k.selected? pressedBg: ("返回".equals(k.label) && (mode == Mode.EN || mode == Mode.SYM || mode == Mode.NUM) ? 0xFF5B8DEF : (k.accent? accentBg: keyBg)));
canvas.drawRoundRect(rect, 8f * density, 8f * density, paint);
} else if (k == pressed) {
rect.set(k.x, k.y, k.x + k.w, k.y + k.h);
paint.setStyle(Paint.Style.FILL);
paint.setColor(pressedBg);
canvas.drawRoundRect(rect, 8f * density, 8f * density, paint);
}
drawKeyContent(canvas, k, k.x + k.w / 2f, k.y + k.h / 2f, 1f);
}
// Preview bubble is drawn by PreviewOverlay (see above), not here:
// drawing it in this view clipped first-row bubbles at the top edge.
}

/**
* Draw a key's label or icon centred at (cx, cy).
* scale 1 = normal key size, larger for the preview bubble.
*/
private void drawKeyContent(Canvas canvas, Key k, float cx, float cy, float scale) {
float density = getResources().getDisplayMetrics().density;
if ("SHIFT".equals(k.code)) {
iconOverride = iconColor(k, scale);
drawShiftIcon(canvas, cx, cy, 26f * density * scale);
iconOverride = 0;
return;
}
if ("ENTER".equals(k.code) && !k.textLabel) {
iconOverride = iconColor(k, scale);
drawEnterIcon(canvas, cx, cy, 30f * density * scale);
iconOverride = 0;
return;
}
if ("中/英".equals(k.label)) {
drawZhEnLabel(canvas, k, cx, cy, scale);
return;
}
paint.setStyle(Paint.Style.FILL);
paint.setColor((k == pressed && scale == 1f) || k.selected || ("返回".equals(k.label) && (mode == Mode.EN || mode == Mode.SYM || mode == Mode.NUM)) ? 0xFFFFFFFF: textColor());
paint.setTextAlign(Paint.Align.CENTER);
if (scale == 1f && k.sublabel != null && longPressEnabled
&& (mode == Mode.ZH || mode == Mode.EN)) {
// long-press hint in the top-right corner
float density2 = getResources().getDisplayMetrics().density;
paint.setTextSize(10f * density2);
paint.setColor(k == pressed? 0xFFFFFFFF: (dark? 0xFF999999: 0xFF999999));
paint.setTextAlign(Paint.Align.RIGHT);
canvas.drawText(k.sublabel, k.x + k.w - 5f * density2,
k.y + 14f * density2, paint);
paint.setTextAlign(Paint.Align.CENTER);
paint.setColor(k == pressed? 0xFFFFFFFF: textColor());
}
// Single letters/digits/symbols: 23. All function/text labels
// (123, 中/英, 空格, 符, bottom punctuation, 中文/ABC, 更多/返回):
// one unified 18 so the bottom row looks consistent.
float size = (k.t9Letters? 21f: k.textLabel? (k.label.length() >= 6? 13f: k.label.length() >= 4? 15f: 18f): 23f) * scale;
paint.setTextSize(size * density);
Paint.FontMetrics fm = paint.getFontMetrics();
float ty = cy - (fm.ascent + fm.descent) / 2f;
canvas.drawText(k.label, cx, ty, paint);
}

/** Up-arrow outline path centred at (cx, cy), given total height. */
private Path shiftArrowPath(float cx, float cy, float height) {
float w = height * 0.82f; // head width
float shaft = height * 0.36f; // shaft width
float top = cy - height / 2f;
float headBottom = cy - height * 0.02f;
float bottom = cy + height / 2f;
Path p = new Path();
p.moveTo(cx, top);
p.lineTo(cx + w / 2f, headBottom);
p.lineTo(cx + shaft / 2f, headBottom);
p.lineTo(cx + shaft / 2f, bottom);
p.lineTo(cx - shaft / 2f, bottom);
p.lineTo(cx - shaft / 2f, headBottom);
p.lineTo(cx - w / 2f, headBottom);
p.close();
return p;
}

/**
* Shift icon, canvas-drawn:
* normal = hollow outline, one-shot caps = half-filled with an
* underline, caps lock = solid black (white in dark mode).
*/
private void drawShiftIcon(Canvas canvas, float cx, float cy, float height) {
float density = getResources().getDisplayMetrics().density;
Path arrow = shiftArrowPath(cx, cy, height);
if (capsLock) {
paint.setStyle(Paint.Style.FILL);
paint.setColor(solidColor());
canvas.drawPath(arrow, paint);
return;
}
if (caps) {
// Half-filled: fill the lower half, outline the whole
// arrow, and add an underline bar.
canvas.save();
canvas.clipRect(cx - height, cy, cx + height, cy + height);
paint.setStyle(Paint.Style.FILL);
paint.setColor(solidColor());
canvas.drawPath(arrow, paint);
canvas.restore();
paint.setStyle(Paint.Style.STROKE);
paint.setStrokeWidth(2f * density);
paint.setStrokeJoin(Paint.Join.ROUND);
paint.setColor(iconOverride != 0? iconOverride: textColor());
canvas.drawPath(arrow, paint);
float barW = height * 0.82f;
float barY = cy + height / 2f + 4f * density;
paint.setStyle(Paint.Style.FILL);
paint.setColor(solidColor());
canvas.drawRect(cx - barW / 2f, barY, cx + barW / 2f,
barY + 3f * density, paint);
return;
}
paint.setStyle(Paint.Style.STROKE);
paint.setStrokeWidth(2f * density);
paint.setStrokeJoin(Paint.Join.ROUND);
paint.setColor(iconOverride != 0? iconOverride: textColor());
canvas.drawPath(arrow, paint);
}

/**
* Solid return/enter icon, canvas-drawn: a filled arrow pointing
* left with its stem rising on the right (⏎ shape, filled).
* width = total icon width.
*/
private void drawEnterIcon(Canvas canvas, float cx, float cy, float width) {
float h = width * 0.72f;
float left = cx - width / 2f;
float right = cx + width / 2f;
float top = cy - h / 2f;
float bottom = cy + h / 2f;
float headX = left + width * 0.34f; // where arrow head meets shaft
float shaftTop = cy - h * 0.08f;
float shaftBottom = cy + h * 0.26f;
float stemLeft = right - width * 0.20f;
Path p = new Path();
p.moveTo(left, cy + h * 0.09f); // arrow tip (left)
p.lineTo(headX, shaftTop - h * 0.30f); // head top
p.lineTo(headX, shaftTop);
p.lineTo(stemLeft, shaftTop);
p.lineTo(stemLeft, top);
p.lineTo(right, top);
p.lineTo(right, shaftBottom);
p.lineTo(headX, shaftBottom);
p.lineTo(headX, shaftBottom + h * 0.30f); // head bottom
p.close();
paint.setStyle(Paint.Style.FILL);
paint.setColor(solidColor());
canvas.drawPath(p, paint);
}

/**
* 中/英 key: the current language's character is drawn larger
* and bold （中文输入时「中」放大，英文输入时「英」放大）.
*/
private void drawZhEnLabel(Canvas canvas, Key k, float cx, float cy,
float scale) {
float density = getResources().getDisplayMetrics().density;
boolean zhActive = mode == Mode.ZH || mode == Mode.T9;
int color = k == pressed && scale == 1f ? 0xFFFFFFFF : textColor();
String[] parts = {"中", "/", "英"};
float[] sizes = {
(zhActive ? 22f : 14f) * scale,
14f * scale,
(zhActive ? 14f : 22f) * scale,
};
paint.setStyle(Paint.Style.FILL);
paint.setTextAlign(Paint.Align.LEFT);
float total = 0;
float[] widths = new float[3];
for (int i = 0; i < 3; i++) {
paint.setTextSize(sizes[i] * density);
paint.setFakeBoldText(i != 1 && sizes[i] > 20f * scale);
widths[i] = paint.measureText(parts[i]);
total += widths[i];
}
paint.setTextSize(22f * scale * density);
Paint.FontMetrics fm = paint.getFontMetrics();
float ty = cy - (fm.ascent + fm.descent) / 2f;
float x = cx - total / 2f;
for (int i = 0; i < 3; i++) {
paint.setTextSize(sizes[i] * density);
paint.setFakeBoldText(i != 1 && sizes[i] > 20f * scale);
paint.setColor(color);
canvas.drawText(parts[i], x, ty, paint);
x += widths[i];
}
paint.setFakeBoldText(false);
paint.setTextAlign(Paint.Align.CENTER);
}

/**
* Enlarged preview bubble drawn directly above the pressed key.
* Height 52dp + 4dp gap fits in the 54dp candidate bar, so even
* first-row bubbles stay inside the IME window.
*/
private void drawPreviewBubble(Canvas canvas, Key k) {
float density = getResources().getDisplayMetrics().density;
float bubbleH = 52f * density;
float gap = 4f * density;

float contentW;
if (longActive && k == pressed && longOptions != null) {
contentW = 3 * 52f * density;
} else if ("SHIFT".equals(k.code)
|| ("ENTER".equals(k.code) && !k.textLabel)) {
contentW = 44f * density;
} else {
String bubbleText = k.label;
paint.setTextSize((bubbleText.length() > 2? 22f: 34f) * density);
contentW = paint.measureText(bubbleText) + 28f * density;
}
float bubbleW = Math.max(Math.max(k.w, 56f * density), contentW);
bubbleW = Math.min(bubbleW, getWidth() - 8f * density);

float cx = k.x + k.w / 2f;
float left = cx - bubbleW / 2f;
left = Math.max(4f * density,
Math.min(left, getWidth() - 4f * density - bubbleW));
float top = k.y - gap - bubbleH;
RectF rect = new RectF(left, top, left + bubbleW, top + bubbleH);

// soft shadow
paint.setStyle(Paint.Style.FILL);
paint.setColor(dark? 0x66000000: 0x33000000);
RectF shadow = new RectF(rect);
shadow.offset(0, 2f * density);
canvas.drawRoundRect(shadow, 12f * density, 12f * density, paint);
// bubble body + border
paint.setColor(dark? 0xFF48484A: 0xFFFFFFFF);
canvas.drawRoundRect(rect, 12f * density, 12f * density, paint);
paint.setStyle(Paint.Style.STROKE);
paint.setStrokeWidth(Math.max(1f, density));
paint.setColor(dark? 0xFF636366: 0xFFC7C7CC);
canvas.drawRoundRect(rect, 12f * density, 12f * density, paint);

// enlarged content (scale ~1.45 of normal key content)
float bcx = left + bubbleW / 2f;
float bcy = top + bubbleH / 2f;
if (longActive && k == pressed && longOptions != null) {
// selection segments: slide finger, release to input
float segW = bubbleW / 3f;
for (int i = 0; i < 3; i++) {
float segCx = left + segW * i + segW / 2f;
if (i == longSelected) {
RectF sel = new RectF(left + segW * i + 4f * density,
top + 4f * density,
left + segW * (i + 1) - 4f * density,
top + bubbleH - 4f * density);
paint.setStyle(Paint.Style.FILL);
paint.setColor(accentColor);
canvas.drawRoundRect(sel, 10f * density, 10f * density, paint);
}
paint.setStyle(Paint.Style.FILL);
paint.setColor(i == longSelected ? 0xFFFFFFFF : textColor());
paint.setTextAlign(Paint.Align.CENTER);
paint.setTextSize(30f * density);
Paint.FontMetrics fm = paint.getFontMetrics();
canvas.drawText(longOptions[i], segCx,
bcy - (fm.ascent + fm.descent) / 2f, paint);
}
} else if ("SHIFT".equals(k.code)) {
drawShiftIcon(canvas, bcx, bcy, 36f * density);
} else if ("中/英".equals(k.label)) {
drawZhEnLabel(canvas, k, bcx, bcy, 1.3f);
} else if ("ENTER".equals(k.code) && !k.textLabel) {
drawEnterIcon(canvas, bcx, bcy, 42f * density);
} else {
paint.setStyle(Paint.Style.FILL);
paint.setColor(textColor());
paint.setTextAlign(Paint.Align.CENTER);
String bubbleText = k.label;
paint.setTextSize((bubbleText.length() > 2? 22f: 34f) * density);
Paint.FontMetrics fm = paint.getFontMetrics();
float ty = bcy - (fm.ascent + fm.descent) / 2f;
canvas.drawText(bubbleText, bcx, ty, paint);
}
}

@Override
protected void onDetachedFromWindow() {
activePointers.clear();
pointerDownX.clear();
consumedPointers.clear();
primaryPointerId = -1;
pressed = null;
stopRepeat();
stopLongPress();
super.onDetachedFromWindow();
}

private Key keyAt(float x, float y) {
for (Key k: allKeys) {
if (x >= k.x && x <= k.x + k.w && y >= k.y && y <= k.y + k.h) return k;
}
return null;
}

@Override
public boolean onTouchEvent(MotionEvent e) {
float density = getResources().getDisplayMetrics().density;
switch (e.getActionMasked()) {
case MotionEvent.ACTION_DOWN:
case MotionEvent.ACTION_POINTER_DOWN: {
layoutKeys();
int idx = e.getActionIndex();
int id = e.getPointerId(idx);
Key k = keyAt(e.getX(idx), e.getY(idx));
boolean first = activePointers.isEmpty();
activePointers.put(id, k);
pointerDownX.put(id, e.getX(idx));
// Keep the long-press selection bubble on the primary key.
pressed = (longActive && !activePointers.isEmpty()
&& primaryPointerId != -1 && primaryPointerId != id)
? activePointers.get(primaryPointerId): k;
invalidate(); // pressed highlight + preview bubble
if (first) {
primaryPointerId = id;
downX = e.getX(idx);
lastSwipeX = downX;
longActive = false;
longOptions = null;
longFired = false;
swipeFired = false;
repeatFired = false;
schedulePressActions();
} else if (k != null && "DEL".equals(k.code)) {
// Second finger holding delete still repeats; the primary
// finger's own tap is unaffected (consumed is per finger).
startRepeat();
}
return true;
}
case MotionEvent.ACTION_MOVE: {
// Slide-to-correct for non-primary fingers: update only their
// own key, never the primary's long-press/swipe state.
for (int i = 0; i < e.getPointerCount(); i++) {
int id = e.getPointerId(i);
if (id == primaryPointerId || !activePointers.containsKey(id)) continue;
Key old = activePointers.get(id);
Key k = keyAt(e.getX(i), e.getY(i));
if (k != old) {
activePointers.put(id, k);
if (pressed == old) pressed = k;
if (k != null && "DEL".equals(k.code)) startRepeat();
}
}
int pIdx = e.findPointerIndex(primaryPointerId);
if (pIdx < 0) {
invalidate();
return true;
}
float px = e.getX(pIdx);
float py = e.getY(pIdx);
Key primaryKey = activePointers.get(primaryPointerId);
if (longActive && longOptions != null) {
float seg = 44f * density;
int sel = 1 + Math.round((px - downX) / seg);
sel = Math.max(0, Math.min(2, sel));
if (sel != longSelected) {
longSelected = sel;
invalidate();
}
return true;
}
if (primaryKey != null && "SPACE".equals(primaryKey.code)) {
// slide on the space bar to move the cursor
float step = 24f * density;
float dx = px - lastSwipeX;
while (dx >= step) {
if (listener != null) listener.onKey("CURSOR_RIGHT");
lastSwipeX += step;
dx -= step;
swipeFired = true;
}
while (dx <= -step) {
if (listener != null) listener.onKey("CURSOR_LEFT");
lastSwipeX -= step;
dx += step;
swipeFired = true;
}
if (swipeFired) {
consumedPointers.add(primaryPointerId);
return true;
}
}
if (primaryKey != null && "DEL".equals(primaryKey.code) && !swipeFired
&& px - downX < -48f * density) {
// swipe left on delete: delete the whole word
stopRepeat();
swipeFired = true;
consumedPointers.add(primaryPointerId);
if (listener != null) listener.onKey("DEL_WORD");
invalidate();
return true;
}
Key k = keyAt(px, py);
if (k != primaryKey) {
stopRepeat();
stopLongPress();
activePointers.put(primaryPointerId, k);
if (pressed == primaryKey) pressed = k;
downX = px;
lastSwipeX = downX;
invalidate();
schedulePressActions();
}
return true;
}
case MotionEvent.ACTION_UP:
case MotionEvent.ACTION_POINTER_UP: {
int idx = e.getActionIndex();
int id = e.getPointerId(idx);
Key down = activePointers.remove(id);
pointerDownX.remove(id);
boolean wasConsumed = consumedPointers.remove(id);
boolean wasPrimary = (id == primaryPointerId);
if (wasPrimary && longActive && longOptions != null) {
String chosen = longOptions[longSelected];
longActive = false;
longOptions = null;
longFired = false;
swipeFired = false;
stopRepeat();
stopLongPress();
promoteNextPointer();
invalidate();
if (listener != null) listener.onKey("LONGCHAR:" + chosen);
performClick();
return true;
}
Key k = keyAt(e.getX(idx), e.getY(idx));
Key target = (k != null && k == down)? k: down;
if (wasPrimary) {
stopLongPress();
// Keep delete repeating only if a remaining finger is on DEL.
boolean delHeld = false;
for (Key held: activePointers.values()) {
if (held != null && "DEL".equals(held.code)) delHeld = true;
}
if (!delHeld) stopRepeat();
promoteNextPointer();
} else {
if (down != null && "DEL".equals(down.code)) {
boolean delHeld = false;
for (Key held: activePointers.values()) {
if (held != null && "DEL".equals(held.code)) delHeld = true;
}
if (!delHeld) stopRepeat();
}
// Bubble/highlight returns to the finger still held down.
pressed = activePointers.get(primaryPointerId);
}
invalidate(); // bubble disappears or returns to the held key
if (target != null && listener != null && !wasConsumed) {
listener.onKey(target.code);
}
performClick();
return true;
}
case MotionEvent.ACTION_CANCEL: {
stopRepeat();
stopLongPress();
longActive = false;
longOptions = null;
activePointers.clear();
pointerDownX.clear();
consumedPointers.clear();
primaryPointerId = -1;
pressed = null;
invalidate();
return true;
}
default:
return super.onTouchEvent(e);
}
}

// After the primary finger lifts, the next held finger takes over
// long-press/swipe/repeat ownership; with none left, reset to idle.
private void promoteNextPointer() {
longFired = false;
swipeFired = false;
repeatFired = false;
if (activePointers.isEmpty()) {
primaryPointerId = -1;
pressed = null;
return;
}
primaryPointerId = activePointers.keySet().iterator().next();
pressed = activePointers.get(primaryPointerId);
Float dx = pointerDownX.get(primaryPointerId);
downX = (dx != null)? dx: 0f;
lastSwipeX = downX;
schedulePressActions();
}
private void schedulePressActions() {
Key primaryKey = activePointers.get(primaryPointerId);
if (primaryKey == null) return;
if ("DEL".equals(primaryKey.code)) {
// Do not restart (and re-delay) a repeat another finger started.
if (repeatTask == null) startRepeat();
} else if (longPressEnabled && primaryKey.longCode != null
&& (mode == Mode.ZH || mode == Mode.EN || mode == Mode.T9
|| mode == Mode.EN_T9)) {
final Key target = primaryKey;
longTask = new Runnable() {
@Override
public void run() {
if (activePointers.get(primaryPointerId) != target) return;
longFired = true;
consumedPointers.add(primaryPointerId);
if ((mode == Mode.ZH || mode == Mode.EN)
&& target.code.startsWith("CHAR:")
&& target.code.length() == 6
&& Character.isLetter(target.code.charAt(5))) {
// 气泡中增加大小写选择：小写 / 大写（默认）/ 符号，
// 左右滑动选择，松开上屏
String lower = target.code.substring(5).toLowerCase();
longOptions = new String[]{
lower,
lower.toUpperCase(),
target.longCode.substring(9),
};
longSelected = 1;
longActive = true;
} else if (listener != null) {
listener.onKey(target.longCode);
}
invalidate();
}
};
handler.postDelayed(longTask, 450);
}
}

private void stopLongPress() {
if (longTask != null) {
handler.removeCallbacks(longTask);
longTask = null;
}
}

@Override
public boolean performClick() {
return super.performClick();
}

private void startRepeat() {
stopRepeat();
repeatTask = new Runnable() {
@Override
public void run() {
boolean delHeld = false;
for (java.util.Map.Entry<Integer, Key> en: activePointers.entrySet()) {
if (en.getValue() != null && "DEL".equals(en.getValue().code)) {
delHeld = true;
consumedPointers.add(en.getKey());
}
}
if (delHeld && listener!= null) {
repeatFired = true;
listener.onKey("DEL");
handler.postDelayed(this, 60);
}
}
};
handler.postDelayed(repeatTask, 450);
}

private void stopRepeat() {
if (repeatTask!= null) {
handler.removeCallbacks(repeatTask);
repeatTask = null;
}
}
}
