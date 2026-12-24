package org.lingdong.keyboard;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Settings and enable guide for Lingdong IME.
 * Plain text, switches and buttons only: no links, no feedback
 * entries, no store entries, no dialogs. Everything is stored
 * locally; the app has no network permission at all.
 */
public final class MainActivity extends Activity {

    private SharedPreferences sp;
    private LinearLayout phraseList;
    private LinearLayout userDictList;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        sp = Prefs.get(this);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        // 返回/退出：全面屏手势之外，设置页顶部给明确的返回按钮
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button back = new Button(this);
        back.setText("‹ 返回");
        back.setTextSize(17);
        back.setAllCaps(false);
        back.setBackgroundColor(0x00000000);
        back.setPadding(0, 0, (int) (16 * density), 0);
        back.setMinWidth(0);
        back.setMinimumWidth(0);
        back.setOnClickListener(v -> finish());
        header.addView(back);
        TextView headerTitle = title("灵动输入法设置");
        header.addView(headerTitle);
        root.addView(header);

        root.addView(title("灵动输入法"));
        root.addView(body("适合小屏手机、功能完善、完全离线的中文输入法：26 键与九宫格、双拼、"
                + "模糊音、繁简转换、英文联想、剪贴板、常用语和编辑面板。\n"
                + "不联网、无账号、无广告、无弹窗、无任何可点击链接，"
                + "输入内容、剪贴板记录和学习数据只保存在本机。"));

        root.addView(title("启用方法"));
        root.addView(body("1. 点下面的按钮，打开系统输入法设置。\n"
                + "2. 在列表中找到「灵动输入法」并打开开关。\n"
                + "3. 回到任意输入框，长按空格或用系统键盘切换按钮，"
                + "把当前输入法换成「灵动输入法」。"));
        Button openSettings = new Button(this);
        openSettings.setText("打开系统输入法设置");
        openSettings.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        root.addView(openSettings);

        status = body("");
        root.addView(status);

        // ---- input method ----
        root.addView(title("中文输入"));
        root.addView(body("默认键盘（也可在键盘上方图标里切换）"));
        root.addView(selector(
                new String[]{"拼音26键", "拼音9键", "英文26键", "英文9键"},
                new int[]{0, 1, 2, 3}, Prefs.KEY_LAYOUT, 0));
        root.addView(body("双拼方案（仅 26 键布局生效，开启后按双拼键位输入）"));
        root.addView(selector(new String[]{"关闭（全拼）", "小鹤双拼", "自然码双拼"},
                new int[]{0, 1, 2}, Prefs.KEY_SHUANGPIN, 0));
        root.addView(switchRow("模糊音：平翘舌 zh/ch/sh ↔ z/c/s",
                Prefs.KEY_FUZZY_ZCS, false));
        root.addView(switchRow("模糊音：n ↔ l", Prefs.KEY_FUZZY_NL, false));
        root.addView(switchRow("模糊音：f ↔ h", Prefs.KEY_FUZZY_FH, false));
        root.addView(switchRow("模糊音：r ↔ l", Prefs.KEY_FUZZY_RL, false));
        root.addView(switchRow("模糊音：前后鼻音 an/ang、en/eng、in/ing",
                Prefs.KEY_FUZZY_NASAL, false));
        root.addView(switchRow("繁体输出",
                Prefs.KEY_TRADITIONAL, false));
        root.addView(switchRow("显示拼音行（候选栏上方，九键/26键）",
                Prefs.KEY_SHOW_PINYIN, true));
        root.addView(body("候选词个数（默认 15，可填 1–999 任意数字）"));
        LinearLayout candRow = new LinearLayout(this);
        candRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText candInput = new EditText(this);
        candInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        candInput.setText(String.valueOf(Prefs.candidateLimit(this)));
        candInput.setSelectAllOnFocus(true);
        candRow.addView(candInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button candSave = new Button(this);
        candSave.setText("保存");
        TextView candHint = body("");
        candSave.setOnClickListener(v -> {
            String text = candInput.getText().toString().trim();
            try {
                int n = Integer.parseInt(text);
                if (n < 1 || n > 999) throw new NumberFormatException();
                sp.edit().putInt(Prefs.KEY_CANDIDATES, n).apply();
                candHint.setText("已保存：候选词 " + n + " 个。");
            } catch (NumberFormatException e) {
                candHint.setText("请填 1–999 之间的数字。");
            }
        });
        candRow.addView(candSave);
        root.addView(candRow);
        root.addView(candHint);

        // ---- English ----
        root.addView(title("英文输入"));
        root.addView(switchRow("英文联想与纠错", Prefs.KEY_ENGLISH_PREDICT, true));
        root.addView(switchRow("句首自动大写", Prefs.KEY_AUTO_CAP, true));
        root.addView(body("密码、邮箱和网址输入框会自动关闭联想与学习。"));

        // ---- features ----
        root.addView(title("功能"));
        root.addView(switchRow("记录剪贴板历史（仅本机，最多 30 条）",
                Prefs.KEY_CLIPBOARD_RECORD, true));
        root.addView(switchRow("字母键长按选择大小写/数字符号",
                Prefs.KEY_LONG_PRESS, true));
        root.addView(switchRow("26 键键盘显示数字行",
                Prefs.KEY_NUMBER_ROW, false));

        // ---- appearance ----
        root.addView(title("外观与键盘"));
        root.addView(body("外观"));
        root.addView(selector(new String[]{"跟随系统", "浅色", "深色"},
                new int[]{0, 1, 2}, Prefs.KEY_THEME, 0));
        root.addView(body("主题色"));
        root.addView(selector(new String[]{"默认", "蓝", "绿", "紫", "橙"},
                new int[]{0, 1, 2, 3, 4}, Prefs.KEY_ACCENT, 0));
        root.addView(body("键盘高度"));
        root.addView(selector(new String[]{"小", "中", "大"},
                new int[]{0, 1, 2}, Prefs.KEY_HEIGHT, 1));
        root.addView(body("单手模式"));
        root.addView(selector(new String[]{"关闭", "靠左", "靠右"},
                new int[]{0, 1, 2}, Prefs.KEY_ONE_HAND, 0));

        // ---- feedback ----
        root.addView(title("按键反馈"));
        root.addView(switchRow("按键震动", Prefs.KEY_VIBRATE, true));
        root.addView(body("震动强度"));
        root.addView(selector(new String[]{"弱", "中", "强"},
                new int[]{0, 1, 2}, Prefs.KEY_VIBRATE_STRENGTH, 1));
        root.addView(switchRow("按键音", Prefs.KEY_SOUND, false));

        // ---- custom phrases ----
        root.addView(title("自定义短语"));
        root.addView(body("添加后出现在键盘「短语」面板最前面。"));
        EditText phraseInput = new EditText(this);
        phraseInput.setHint("输入短语，例如：我到家了");
        root.addView(phraseInput);
        Button addPhrase = new Button(this);
        addPhrase.setText("添加短语");
        addPhrase.setOnClickListener(v -> {
            String text = phraseInput.getText().toString().trim();
            if (text.isEmpty()) return;
            List<String> phrases = loadPhrases();
            phrases.remove(text);
            phrases.add(0, text);
            savePhrases(phrases);
            phraseInput.setText("");
            refreshPhraseList();
            setStatus("已添加短语：" + text);
        });
        root.addView(addPhrase);
        phraseList = new LinearLayout(this);
        phraseList.setOrientation(LinearLayout.VERTICAL);
        root.addView(phraseList);
        refreshPhraseList();

        // ---- user dictionary ----
        root.addView(title("用户词库"));
        root.addView(body("给生僻词、人名添加拼音，之后打拼音就能选到。"
                + "拼音用小写字母连写，例如 zhangsan。"));
        EditText pinyinInput = new EditText(this);
        pinyinInput.setHint("拼音（小写连写）");
        root.addView(pinyinInput);
        EditText wordInput = new EditText(this);
        wordInput.setHint("词语");
        root.addView(wordInput);
        Button addWord = new Button(this);
        addWord.setText("添加词语");
        addWord.setOnClickListener(v -> {
            String pinyin = pinyinInput.getText().toString().trim().toLowerCase();
            String word = wordInput.getText().toString().trim();
            if (pinyin.isEmpty() || word.isEmpty()) return;
            SharedPreferences dict = getSharedPreferences("userdict", MODE_PRIVATE);
            String existing = dict.getString(pinyin, "");
            List<String> words = new ArrayList<>();
            if (!existing.isEmpty()) {
                for (String w : existing.split("\u0001")) {
                    if (!w.isEmpty() && !w.equals(word)) words.add(w);
                }
            }
            words.add(0, word);
            StringBuilder sb = new StringBuilder();
            for (String w : words) {
                if (sb.length() > 0) sb.append('\u0001');
                sb.append(w);
            }
            dict.edit().putString(pinyin, sb.toString()).apply();
            pinyinInput.setText("");
            wordInput.setText("");
            refreshUserDictList();
            setStatus("已添加词语：" + word + "（" + pinyin + "）");
        });
        root.addView(addWord);
        userDictList = new LinearLayout(this);
        userDictList.setOrientation(LinearLayout.VERTICAL);
        root.addView(userDictList);
        refreshUserDictList();

        // ---- data ----
        root.addView(title("本机数据"));
        root.addView(body("学习记录、剪贴板历史都只存在本机，可以随时清除。"));
        root.addView(actionButton("清除中文学习记录", v -> {
            getSharedPreferences("learning", MODE_PRIVATE).edit().clear().apply();
            setStatus("中文学习记录已清除。");
        }));
        root.addView(actionButton("清除英文学习记录", v -> {
            getSharedPreferences("english_learning", MODE_PRIVATE)
                    .edit().clear().apply();
            setStatus("英文学习记录已清除。");
        }));
        root.addView(actionButton("清空剪贴板历史", v -> {
            getSharedPreferences("clipboard", MODE_PRIVATE).edit().clear().apply();
            setStatus("剪贴板历史已清空（系统剪贴板本身不受影响）。");
        }));

        // ---- help ----
        root.addView(title("使用说明"));
        root.addView(body(
                "中文 26 键：全拼输入，空格选第一个候选，支持连续拼音整句、"
                        + "简拼（如 nh → 你好），' 键可分词（如 xi'an）。\n"
                        + "九宫格：按数字键输入拼音所在键，候选自动匹配；英文9键同理匹配英文词；"
                        + "键盘上方图标里可切换键盘形态。\n"
                        + "双拼：在设置中开启小鹤或自然码后，每字两键。\n"
                        + "英文：打字时上方给出联想和纠错候选，空格确认整词。\n"
                        + "键盘上方图标：键盘选择 / 剪贴板 / 常用语 / 编辑，右侧小箭头收起键盘。\n"
                        + "编辑面板：移动光标、选择、全选、复制、剪切、粘贴。\n"
                        + "小技巧：滑动空格键移动光标；删除键左滑删词、长按连删；"
                        + "字母键长按出数字和符号（键面右上角有提示）。\n"
                        + "数字键进入数字键盘（带运算符号），「符」进入符号面板，按中文/英文分标签页。\n"
                        + "选词后拼音自动清空；拼音行显示在候选栏上方，可在设置中关闭。"));

        root.addView(title("关于"));
        root.addView(body("版本 1.1.10\n"
                + "本应用不申请联网权限，词库打包在应用内，输入内容只保存在本机。\n"
                + "中文词库来自开源项目雾凇拼音（rime-ice）的基础词库与通用规范汉字表，"
                + "按 GNU 通用公共许可证第 3 版（GPL-3.0）使用。\n"
                + "简繁转换表来自 Unicode Unihan 变体数据。\n"
                + "本应用代码为原创实现，按 GPL-3.0 发布。\n"
                + "未包含语音和手写：两者要么需要联网服务、要么需要外部识别引擎，"
                + "与完全离线的原则冲突；也未包含 emoji 面板。"));

        setContentView(scroll);
    }

    private void setStatus(String text) {
        if (status != null) status.setText(text);
    }

    // ---- custom phrases storage ----

    private List<String> loadPhrases() {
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

    private void savePhrases(List<String> phrases) {
        JSONArray arr = new JSONArray();
        for (String s : phrases) arr.put(s);
        getSharedPreferences("custom", MODE_PRIVATE)
                .edit().putString("phrases", arr.toString()).apply();
    }

    private void refreshPhraseList() {
        if (phraseList == null) return;
        phraseList.removeAllViews();
        List<String> phrases = loadPhrases();
        if (phrases.isEmpty()) {
            phraseList.addView(body("暂无自定义短语。"));
            return;
        }
        for (String phrase : phrases) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView tv = body(phrase);
            tv.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(tv);
            Button del = new Button(this);
            del.setText("删除");
            del.setOnClickListener(v -> {
                List<String> current = loadPhrases();
                current.remove(phrase);
                savePhrases(current);
                refreshPhraseList();
            });
            row.addView(del);
            phraseList.addView(row);
        }
    }

    private void refreshUserDictList() {
        if (userDictList == null) return;
        userDictList.removeAllViews();
        SharedPreferences dict = getSharedPreferences("userdict", MODE_PRIVATE);
        Map<String, ?> all = dict.getAll();
        if (all.isEmpty()) {
            userDictList.addView(body("暂无用户词语。"));
            return;
        }
        List<String> keys = new ArrayList<>(all.keySet());
        java.util.Collections.sort(keys);
        for (String pinyin : keys) {
            Object value = all.get(pinyin);
            if (!(value instanceof String)) continue;
            for (String word : ((String) value).split("\u0001")) {
                if (word.isEmpty()) continue;
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                TextView tv = body(word + "（" + pinyin + "）");
                tv.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(tv);
                Button del = new Button(this);
                del.setText("删除");
                del.setOnClickListener(v -> {
                    SharedPreferences d =
                            getSharedPreferences("userdict", MODE_PRIVATE);
                    String existing = d.getString(pinyin, "");
                    List<String> words = new ArrayList<>();
                    for (String w : existing.split("\u0001")) {
                        if (!w.isEmpty() && !w.equals(word)) words.add(w);
                    }
                    if (words.isEmpty()) {
                        d.edit().remove(pinyin).apply();
                    } else {
                        StringBuilder sb = new StringBuilder();
                        for (String w : words) {
                            if (sb.length() > 0) sb.append('\u0001');
                            sb.append(w);
                        }
                        d.edit().putString(pinyin, sb.toString()).apply();
                    }
                    refreshUserDictList();
                });
                row.addView(del);
                userDictList.addView(row);
            }
        }
    }

    // ---- small UI helpers ----

    private Switch switchRow(String label, String key, boolean def) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(16);
        float density = getResources().getDisplayMetrics().density;
        sw.setPadding(0, (int) (6 * density), 0, (int) (6 * density));
        sw.setChecked(sp.getBoolean(key, def));
        sw.setOnCheckedChangeListener((b, checked) ->
                sp.edit().putBoolean(key, checked).apply());
        return sw;
    }

    private LinearLayout selector(String[] names, int[] values,
                                  String key, int def) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button[] buttons = new Button[names.length];
        int current = sp.getInt(key, def);
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) selected = i;
        }
        for (int i = 0; i < names.length; i++) {
            final int value = values[i];
            final int index = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            b.setOnClickListener(v -> {
                android.content.SharedPreferences.Editor e =
                        sp.edit().putInt(key, value);
                if (key.equals(Prefs.KEY_LAYOUT) && value <= 1) {
                    e.putInt(Prefs.KEY_ZH_LAYOUT, value);
                }
                e.apply();
                markSelected(buttons, index);
            });
            buttons[i] = b;
            row.addView(b);
        }
        markSelected(buttons, selected);
        return row;
    }

    private Button actionButton(String label, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(l);
        return b;
    }

    private void markSelected(Button[] buttons, int selected) {
        for (int i = 0; i < buttons.length; i++) {
            buttons[i].setAlpha(i == selected ? 1.0f : 0.45f);
        }
    }

    private TextView title(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(20);
        float density = getResources().getDisplayMetrics().density;
        tv.setPadding(0, (int) (18 * density), 0, (int) (8 * density));
        return tv;
    }

    private TextView body(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setLineSpacing(0, 1.35f);
        float density = getResources().getDisplayMetrics().density;
        tv.setPadding(0, (int) (4 * density), 0, (int) (8 * density));
        return tv;
    }
}
