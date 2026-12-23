package com.lynkco.npatch.cred;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.text.Layout;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Standalone UI for the credential extraction module.
 *
 * Visual language follows the LynkCo gallery theme (pure white cards,
 * neutral surfaces, ink text, LynkCo orange accent).
 */
public class MainActivity extends Activity {

    private static final int COLOR_BG = 0xFFF5F5F7;
    private static final int COLOR_CARD = 0xFFFFFFFF;
    private static final int COLOR_SURFACE = 0xFFF5F5F7;
    private static final int COLOR_BORDER = 0x14111113;
    private static final int COLOR_INK = 0xFF111113;
    private static final int COLOR_INK_SECONDARY = 0x8C111113;
    private static final int COLOR_INK_TERTIARY = 0x57111113;
    private static final int COLOR_ACCENT = 0xFFE8521A;
    private static final int COLOR_ACCENT_TINT = 0x17E8521A;
    private static final int COLOR_DANGER = 0xFFD93025;
    private static final int COLOR_OK = 0xFF18794E;
    private static final int COLOR_OK_TINT = 0x1418794E;
    private static final int COLOR_WARN = 0xFFB45309;
    private static final int COLOR_WARN_TINT = 0x14B45309;

    private static final int MAX_CONTENT_WIDTH_DP = 560;

    private Typeface mediumTypeface;

    private TextView statusPill;
    private View statusDot;
    private TextView tvStatusTitle;
    private TextView tvStatusDesc;
    private LinearLayout statusFields;
    private LinearLayout credFields;
    private TextView tvCredCount;
    private TextView tvGuardInfo;
    private TextView tvCapturePill;
    private Switch swEnabled;
    private Switch swGuard;
    private Switch swCapture;
    private ScrollView scrollView;
    private boolean bindingSwitch = false;
    private boolean bindingGuard = false;
    private boolean bindingCapture = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(COLOR_BG);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        setContentView(buildUi());
        refreshUi();
        if (scrollView != null) {
            scrollView.post(() -> scrollView.scrollTo(0, 0));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scrollView = scroll;
        scroll.setBackgroundColor(COLOR_BG);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int side = contentSideDp();
        root.setPadding(dp(side), dp(20), dp(side), dp(24));

        // Header
        TextView title = textView("LynkCo 凭证提取", 25, COLOR_INK,
                Typeface.create("sans-serif", Typeface.BOLD));
        title.setLetterSpacing(-0.01f);
        root.addView(title);

        TextView sub = textView("NPatch / Xposed 模块 · 作用域 com.lynkco.customer",
                12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        sub.setPadding(0, dp(4), 0, dp(18));
        root.addView(sub);

        // Status card
        LinearLayout statusCard = card();
        LinearLayout statusHeader = new LinearLayout(this);
        statusHeader.setOrientation(LinearLayout.HORIZONTAL);
        statusHeader.setGravity(Gravity.CENTER_VERTICAL);
        statusHeader.addView(sectionTitle("模块状态"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusPill = pill("未加载", COLOR_WARN, COLOR_WARN_TINT);
        statusHeader.addView(statusPill);
        statusCard.addView(statusHeader);

        LinearLayout stateRow = new LinearLayout(this);
        stateRow.setOrientation(LinearLayout.HORIZONTAL);
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        stateRow.setPadding(0, dp(14), 0, 0);
        statusDot = new View(this);
        tintCircle(statusDot, COLOR_WARN);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(8);
        stateRow.addView(statusDot, dotLp);
        tvStatusTitle = textView("尚未在目标进程加载", 15, COLOR_INK, mediumTypeface);
        stateRow.addView(tvStatusTitle);
        statusCard.addView(stateRow);

        tvStatusDesc = textView("", 12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        tvStatusDesc.setLineSpacing(0, 1.35f);
        tvStatusDesc.setPadding(0, dp(4), 0, 0);
        statusCard.addView(tvStatusDesc);

        statusFields = new LinearLayout(this);
        statusFields.setOrientation(LinearLayout.VERTICAL);
        statusFields.setPadding(0, dp(6), 0, 0);
        statusCard.addView(statusFields);
        root.addView(statusCard);

        // Capture switch card
        LinearLayout captureCard = card();
        swEnabled = new Switch(this);
        styleSwitch(swEnabled);
        swEnabled.setContentDescription("启用凭证捕获");
        swEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitch) {
                return;
            }
            CredStore.setEnabled(this, isChecked);
            Toast.makeText(this, isChecked ? "已启用捕获" : "已停用捕获", Toast.LENGTH_SHORT).show();
            refreshUi();
        });
        captureCard.addView(switchRow("启用凭证捕获",
                "关闭后模块不再写入新凭证（目标 App 重启后完全生效）", swEnabled));
        root.addView(captureCard);

        // Credentials card
        LinearLayout credsCard = card();
        LinearLayout credsHeader = new LinearLayout(this);
        credsHeader.setOrientation(LinearLayout.HORIZONTAL);
        credsHeader.setGravity(Gravity.CENTER_VERTICAL);
        credsHeader.addView(sectionTitle("当前凭证"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvCredCount = textView("未捕获", 12, COLOR_INK_TERTIARY, mediumTypeface);
        credsHeader.addView(tvCredCount);
        credsCard.addView(credsHeader);

        credFields = new LinearLayout(this);
        credFields.setOrientation(LinearLayout.VERTICAL);
        credFields.setPadding(0, dp(4), 0, 0);
        credsCard.addView(credFields);
        root.addView(credsCard);

        // Secondary actions: destructive clear + manager
        LinearLayout secondaryRow = new LinearLayout(this);
        secondaryRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams secondaryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        secondaryLp.bottomMargin = dp(14);
        Button btnClear = outlineButton("清空");
        btnClear.setTextColor(COLOR_DANGER);
        btnClear.setOnClickListener(v -> {
            CredStore.clearSession(this);
            Toast.makeText(this, "已清空本机显示的凭证", Toast.LENGTH_SHORT).show();
            refreshUi();
        });
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        clearLp.rightMargin = dp(10);
        secondaryRow.addView(btnClear, clearLp);
        Button btnManager = outlineButton("打开 NPatch 管理器");
        btnManager.setOnClickListener(v -> openManager());
        secondaryRow.addView(btnManager, new LinearLayout.LayoutParams(0, dp(48), 1.5f));
        root.addView(secondaryRow, secondaryLp);

        // Request capture card
        LinearLayout requestCaptureCard = card();
        LinearLayout requestCaptureHeader = new LinearLayout(this);
        requestCaptureHeader.setOrientation(LinearLayout.HORIZONTAL);
        requestCaptureHeader.setGravity(Gravity.CENTER_VERTICAL);
        requestCaptureHeader.addView(sectionTitle("请求抓包"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvCapturePill = pill("0 条", COLOR_INK_TERTIARY, COLOR_SURFACE);
        requestCaptureHeader.addView(tvCapturePill);
        requestCaptureCard.addView(requestCaptureHeader);

        swCapture = new Switch(this);
        styleSwitch(swCapture);
        swCapture.setContentDescription("启用请求抓包");
        swCapture.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingCapture) {
                return;
            }
            CredStore.setRequestCaptureEnabled(this, isChecked);
            Toast.makeText(this, isChecked ? "已启用请求抓包" : "已停用请求抓包", Toast.LENGTH_SHORT).show();
            refreshUi();
        });
        LinearLayout requestCaptureRow = switchRow("启用请求抓包",
                "记录目标 App 的 OkHttp 请求与响应（最多保留 60 条，正文截断至 2 KB）",
                swCapture);
        requestCaptureRow.setPadding(0, dp(12), 0, 0);
        requestCaptureCard.addView(requestCaptureRow);

        LinearLayout requestCaptureActions = new LinearLayout(this);
        requestCaptureActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams requestCaptureActionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        requestCaptureActionsLp.topMargin = dp(12);
        Button btnViewCaptures = outlineButton("查看抓包记录", 13.5f);
        btnViewCaptures.setOnClickListener(v ->
                startActivity(new Intent(this, CaptureActivity.class)));
        LinearLayout.LayoutParams viewLp = new LinearLayout.LayoutParams(0, dp(44), 1.4f);
        viewLp.rightMargin = dp(10);
        requestCaptureActions.addView(btnViewCaptures, viewLp);
        Button btnClearCaptures = outlineButton("清空记录", 13.5f);
        btnClearCaptures.setTextColor(COLOR_DANGER);
        btnClearCaptures.setOnClickListener(v -> confirmClearCaptures());
        requestCaptureActions.addView(btnClearCaptures, new LinearLayout.LayoutParams(0, dp(44), 1f));
        requestCaptureCard.addView(requestCaptureActions, requestCaptureActionsLp);
        root.addView(requestCaptureCard);

        // Kiwi guard card
        LinearLayout guardCard = card();
        LinearLayout guardHeader = new LinearLayout(this);
        guardHeader.setOrientation(LinearLayout.HORIZONTAL);
        guardHeader.setGravity(Gravity.CENTER_VERTICAL);
        guardHeader.addView(sectionTitle("Kiwi 守卫"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        guardHeader.addView(pill("kiwi_guard.js", COLOR_INK_SECONDARY, COLOR_SURFACE));
        guardCard.addView(guardHeader);

        swGuard = new Switch(this);
        styleSwitch(swGuard);
        swGuard.setContentDescription("启用 Kiwi 守卫");
        swGuard.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingGuard) {
                return;
            }
            CredStore.setGuardEnabled(this, isChecked);
            Toast.makeText(this, isChecked ? "已启用 Kiwi 守卫" : "已停用 Kiwi 守卫", Toast.LENGTH_SHORT).show();
            refreshUi();
        });
        LinearLayout guardRow = switchRow("启用 Kiwi 守卫",
                "绕过 Kiwi UniverseSecNo2 启动自杀；关闭后领克 App 约 6 秒会被杀（重启领克 App 生效）",
                swGuard);
        guardRow.setPadding(0, dp(12), 0, 0);
        guardCard.addView(guardRow);

        LinearLayout infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setBackground(rounded(COLOR_SURFACE, 12));
        infoBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        tvGuardInfo = textView("", 12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        tvGuardInfo.setLineSpacing(0, 1.4f);
        infoBox.addView(tvGuardInfo);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.topMargin = dp(12);
        guardCard.addView(infoBox, infoLp);

        LinearLayout guardActions = new LinearLayout(this);
        guardActions.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams guardActionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        guardActionsLp.topMargin = dp(12);
        Button btnEditGuard = outlineButton("查看 / 编辑守卫脚本", 13.5f);
        btnEditGuard.setOnClickListener(v -> openGuardScriptEditor());
        guardActions.addView(btnEditGuard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        Button btnResetGuard = textButton("恢复内置默认脚本");
        btnResetGuard.setOnClickListener(v -> {
            CredStore.clearGuardScript(this);
            Toast.makeText(this, "已恢复内置默认 kiwi_guard.js", Toast.LENGTH_SHORT).show();
            refreshUi();
        });
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        resetLp.topMargin = dp(4);
        guardActions.addView(btnResetGuard, resetLp);
        guardCard.addView(guardActions, guardActionsLp);
        root.addView(guardCard);

        // Help card
        LinearLayout helpCard = card();
        helpCard.addView(sectionTitle("使用说明"));

        LinearLayout steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.VERTICAL);
        steps.setPadding(0, dp(10), 0, 0);
        addStep(steps, 1, "在 NPatch 管理器中启用「LynkCo凭证提取」，作用域勾选领克 App（com.lynkco.customer）。");
        addStep(steps, 2, "使用 NPatch 打包版领克 App 登录。模块会从网络请求、响应和会话对象中提取 UAA / GRIC 凭证。");
        addStep(steps, 3, "返回本界面点击「刷新数据」查看结果；字段右侧「复制」可单独复制该项，底部「复制 JSON」可按 .lynkco_session.json 格式整体复制。");
        addStep(steps, 4, "「Kiwi 守卫」卡片可开关守卫，并可查看/编辑 kiwi_guard.js 脚本（保存在本 APP 内，重启领克 App 后生效）。");
        addStep(steps, 5, "「请求抓包」卡片可开关 OkHttp 请求记录；点击「查看抓包记录」查看 URL、请求头、请求体与响应，支持单字段复制及 cURL 导出。");
        helpCard.addView(steps);

        helpCard.addView(helpLabel("写入位置"));
        helpCard.addView(codeBlock("/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json"));
        helpCard.addView(helpLabel("模块日志"));
        helpCard.addView(codeBlock("adb logcat -s LynkcoCred"));
        root.addView(helpCard);

        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Fixed bottom action bar keeps the primary actions reachable
        // regardless of how long the credential list grows.
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackgroundColor(COLOR_BG);
        container.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        container.addView(buildBottomBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return container;
    }

    private View buildBottomBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(COLOR_CARD);
        View topLine = new View(this);
        topLine.setBackgroundColor(COLOR_BORDER);
        wrap.addView(topLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int side = contentSideDp();
        bar.setPadding(dp(side), dp(12), dp(side), dp(12));

        Button btnCopy = accentButton("复制 JSON");
        btnCopy.setOnClickListener(v -> copyJson());
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, dp(48), 1.5f);
        copyLp.rightMargin = dp(10);
        bar.addView(btnCopy, copyLp);

        Button btnRefresh = outlineButton("刷新数据");
        btnRefresh.setOnClickListener(v -> refreshUi());
        bar.addView(btnRefresh, new LinearLayout.LayoutParams(0, dp(48), 1f));

        wrap.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private int contentSideDp() {
        int screenWidthDp = getResources().getConfiguration().screenWidthDp;
        return Math.max(20, (screenWidthDp - MAX_CONTENT_WIDTH_DP) / 2);
    }

    // ---------------------------------------------------------------------
    // Shared components
    // ---------------------------------------------------------------------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        c.setPadding(p, p, p, p);
        GradientDrawable bg = rounded(COLOR_CARD, 16);
        bg.setStroke(1, COLOR_BORDER);
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView sectionTitle(String text) {
        return textView(text, 15, COLOR_INK, mediumTypeface);
    }

    private TextView textView(String text, float sizeSp, int color, Typeface typeface) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTextColor(color);
        tv.setTypeface(typeface);
        return tv;
    }

    private TextView pill(String text, int fg, int bg) {
        TextView tv = textView(text, 11, fg, mediumTypeface);
        tv.setLetterSpacing(0.02f);
        tv.setBackground(rounded(bg, 20));
        tv.setPadding(dp(9), dp(4), dp(9), dp(4));
        return tv;
    }

    private LinearLayout switchRow(String title, String desc, Switch sw) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(textView(title, 15, COLOR_INK, mediumTypeface));
        TextView d = textView(desc, 12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        d.setLineSpacing(0, 1.35f);
        d.setPadding(0, dp(3), dp(12), 0);
        texts.addView(d);
        row.addView(texts);
        row.addView(sw);
        return row;
    }

    private void styleSwitch(Switch sw) {
        ColorStateList thumb = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{COLOR_ACCENT, 0xFFFFFFFF});
        ColorStateList track = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0x66E8521A, 0x1F111113});
        sw.setThumbTintList(thumb);
        sw.setTrackTintList(track);
    }

    private Button accentButton(String label) {
        return button(label, 14, 0xFFFFFFFF, COLOR_ACCENT, 0, true);
    }

    private Button outlineButton(String label) {
        return outlineButton(label, 14);
    }

    private Button outlineButton(String label, float sizeSp) {
        return button(label, sizeSp, COLOR_INK, COLOR_CARD, COLOR_BORDER, false);
    }

    private Button textButton(String label) {
        return button(label, 13, COLOR_INK_SECONDARY, 0x00000000, 0, false);
    }

    private Button button(String label, float sizeSp, int textColor,
                          int fillColor, int strokeColor, boolean lightRipple) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        b.setTypeface(mediumTypeface);
        b.setTextColor(textColor);
        b.setLetterSpacing(0.01f);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setStateListAnimator(null);
        GradientDrawable content = rounded(fillColor, 12);
        if (strokeColor != 0) {
            content.setStroke(1, strokeColor);
        }
        int rippleColor = lightRipple ? 0x33FFFFFF : 0x14111113;
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null));
        return b;
    }

    private void addStep(LinearLayout parent, int number, String text) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (parent.getChildCount() > 0) {
            rowLp.topMargin = dp(12);
        }
        TextView badge = textView(String.valueOf(number), 11, COLOR_ACCENT, mediumTypeface);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(rounded(COLOR_ACCENT_TINT, 11));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        badgeLp.rightMargin = dp(10);
        row.addView(badge, badgeLp);
        TextView body = textView(text, 13.5f, COLOR_INK, Typeface.DEFAULT);
        body.setLineSpacing(0, 1.4f);
        body.setPadding(0, dp(1), 0, 0);
        row.addView(body, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row, rowLp);
    }

    private TextView helpLabel(String text) {
        TextView tv = textView(text, 12, COLOR_INK_SECONDARY, mediumTypeface);
        tv.setLetterSpacing(0.02f);
        tv.setPadding(0, dp(14), 0, dp(6));
        return tv;
    }

    private TextView codeBlock(String text) {
        TextView tv = textView(text, 12, COLOR_INK, Typeface.MONOSPACE);
        tv.setBackground(rounded(COLOR_SURFACE, 10));
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setLineSpacing(0, 1.3f);
        tv.setTextIsSelectable(true);
        tv.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        return tv;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(COLOR_BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private void addKvRow(LinearLayout parent, String label, String value, int valueColor) {
        if (parent.getChildCount() > 0) {
            parent.addView(divider());
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(9), 0, dp(9));
        TextView l = textView(label, 12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        row.addView(l, new LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = textView(value, 13, valueColor, Typeface.DEFAULT);
        v.setLineSpacing(0, 1.3f);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
    }

    private View emptyState(String title, String body) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(COLOR_SURFACE, 12));
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.setLayoutParams(lp);
        box.addView(textView(title, 14, COLOR_INK, mediumTypeface));
        TextView b = textView(body, 12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        b.setLineSpacing(0, 1.4f);
        b.setPadding(0, dp(4), 0, 0);
        box.addView(b);
        return box;
    }

    private void tintCircle(View dot, int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        dot.setBackground(bg);
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    // ---------------------------------------------------------------------
    // Data binding
    // ---------------------------------------------------------------------

    private void refreshUi() {
        boolean enabled = CredStore.isEnabled(this);
        bindingSwitch = true;
        swEnabled.setChecked(enabled);
        bindingSwitch = false;

        boolean guardEnabled = CredStore.isGuardEnabled(this);
        bindingGuard = true;
        swGuard.setChecked(guardEnabled);
        bindingGuard = false;
        String customGuard = CredStore.getGuardScript(this);
        boolean hasCustom = customGuard != null && !customGuard.trim().isEmpty();
        String defaultGuard = readAssetText("frida/kiwi_guard.js");
        String scriptInfo = hasCustom
                ? "自定义（" + customGuard.length() + " 字符）"
                : "内置默认（" + defaultGuard.length() + " 字符）";
        tvGuardInfo.setText("守卫状态：" + (guardEnabled ? "已启用" : "已停用")
                + "  ·  脚本来源：" + scriptInfo
                + "\n修改脚本后需重启领克 App 生效");

        boolean captureEnabled = CredStore.isRequestCaptureEnabled(this);
        bindingCapture = true;
        swCapture.setChecked(captureEnabled);
        bindingCapture = false;
        refreshCapturePill();

        refreshStatus(enabled);
        refreshCreds();
    }

    private void refreshCapturePill() {
        int count = captureCount();
        tvCapturePill.setText(count + " 条");
        tvCapturePill.setTextColor(count > 0 ? COLOR_INK_SECONDARY : COLOR_INK_TERTIARY);
    }

    private int captureCount() {
        try {
            return new JSONArray(CredStore.getCapturesJson(this)).length();
        } catch (Throwable t) {
            return 0;
        }
    }

    private void confirmClearCaptures() {
        new AlertDialog.Builder(this)
                .setTitle("清空抓包记录")
                .setMessage("将删除本机保存的全部请求 / 响应记录。")
                .setPositiveButton("清空", (d, w) -> {
                    CredStore.clearCaptures(this);
                    Toast.makeText(this, "已清空抓包记录", Toast.LENGTH_SHORT).show();
                    refreshUi();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshStatus(boolean enabled) {
        String status = CredStore.getStatusJson(this);
        long statusAt = CredStore.getStatusAt(this);
        boolean loaded = false;
        String process = "";
        String hooks = "";
        if (status != null && !status.trim().isEmpty()) {
            try {
                JSONObject o = new JSONObject(status);
                loaded = o.optBoolean("loaded", false);
                process = o.optString("process", "");
                hooks = o.optString("hooks", "");
            } catch (Throwable ignored) {
            }
        }
        int tint = loaded ? COLOR_OK : COLOR_WARN;
        int tintBg = loaded ? COLOR_OK_TINT : COLOR_WARN_TINT;
        statusPill.setText(loaded ? "已加载" : "未加载");
        statusPill.setTextColor(tint);
        statusPill.setBackground(rounded(tintBg, 20));
        tintCircle(statusDot, tint);
        tvStatusTitle.setText(loaded ? "已加载到目标进程" : "尚未在目标进程加载");
        tvStatusDesc.setText(loaded
                ? "模块正在监听目标 App 的网络请求与会话对象。"
                : "请安装 NPatch 打包版领克 App 并在管理器中启用本模块、勾选作用域。");

        statusFields.removeAllViews();
        addKvRow(statusFields, "捕获开关", enabled ? "已启用" : "已停用", enabled ? COLOR_OK : COLOR_WARN);
        if (loaded) {
            if (!process.isEmpty()) {
                addKvRow(statusFields, "进程", process, COLOR_INK);
            }
            if (statusAt > 0) {
                addKvRow(statusFields, "最近心跳", formatTime(statusAt), COLOR_INK);
            }
            if (!hooks.isEmpty()) {
                addKvRow(statusFields, "Hook", hooks, COLOR_INK);
            }
        }
        long updated = CredStore.getUpdatedAt(this);
        addKvRow(statusFields, "最近写入", updated > 0 ? formatTime(updated) : "暂无",
                updated > 0 ? COLOR_INK : COLOR_INK_TERTIARY);
    }

    private void refreshCreds() {
        String session = CredStore.getSessionJson(this);
        credFields.removeAllViews();
        if (session == null || session.trim().isEmpty()) {
            tvCredCount.setText("未捕获");
            tvCredCount.setTextColor(COLOR_INK_TERTIARY);
            credFields.addView(emptyState("尚未捕获到凭证",
                    "请在 NPatch 管理器中启用本模块并勾选领克作用域，然后使用 NPatch 打包版领克 App 登录。"));
            return;
        }
        try {
            JSONObject o = new JSONObject(session);
            int count = 0;
            count += addCredField("UAA Token", o.optString("uaa_token", ""));
            count += addCredField("UAA Refresh Token", o.optString("uaa_refresh_token", ""));
            count += addCredField("UAA Device ID", o.optString("uaa_device_id", ""));
            count += addCredField("Account ID", o.optString("account_id", ""));
            count += addCredField("GRIC Access Token", o.optString("gric_access_token", ""));
            count += addCredField("GRIC Refresh Token", o.optString("gric_refresh_token", ""));
            count += addCredField("GRIC Device ID", o.optString("gric_device_id", ""));
            count += addCredField("GRIC User ID", o.optString("gric_user_id", ""));
            long gricExp = o.optLong("gric_expire_at", 0L);
            if (gricExp > 0) {
                boolean expired = gricExp < System.currentTimeMillis();
                addCredRow("GRIC 过期时间",
                        formatTime(gricExp) + (expired ? "  ·  已过期" : ""),
                        null, expired ? COLOR_DANGER : COLOR_INK);
                count++;
            }
            if (count == 0) {
                addRawBlock(session);
                tvCredCount.setText("原始 JSON");
                tvCredCount.setTextColor(COLOR_INK_TERTIARY);
            } else {
                tvCredCount.setText(count + " 个字段");
                tvCredCount.setTextColor(COLOR_INK_SECONDARY);
            }
        } catch (Throwable t) {
            addRawBlock(session);
            tvCredCount.setText("原始数据");
            tvCredCount.setTextColor(COLOR_INK_TERTIARY);
        }
    }

    private int addCredField(String label, String value) {
        String v = value == null ? "" : value.trim();
        boolean empty = v.isEmpty();
        addCredRow(label, empty ? "（空）" : v, empty ? null : v,
                empty ? COLOR_INK_TERTIARY : COLOR_INK);
        return 1;
    }

    private void addCredRow(String label, String display, String copyValue, int valueColor) {
        if (credFields.getChildCount() > 0) {
            View d = divider();
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1);
            dlp.topMargin = dp(10);
            d.setLayoutParams(dlp);
            credFields.addView(d);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, 0);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView l = textView(label, 12, COLOR_INK_SECONDARY, mediumTypeface);
        l.setLetterSpacing(0.01f);
        col.addView(l);

        // Single-line preview: long JWTs stay collapsed, the copy button
        // always hands out the complete value.
        TextView v = textView(display, 13, valueColor, Typeface.MONOSPACE);
        v.setPadding(0, dp(4), 0, 0);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(v);
        row.addView(col);

        if (copyValue != null && !copyValue.isEmpty()) {
            Button copy = textButton("复制");
            copy.setTextColor(COLOR_ACCENT);
            copy.setOnClickListener(view -> copyField(label, copyValue));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            clp.leftMargin = dp(8);
            row.addView(copy, clp);
        }
        credFields.addView(row);
    }

    private void copyField(String label, String value) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText(label, value));
        Toast.makeText(this, "已复制：" + label, Toast.LENGTH_SHORT).show();
    }

    private void addRawBlock(String raw) {
        TextView tv = textView(raw, 12.5f, COLOR_INK, Typeface.MONOSPACE);
        tv.setLineSpacing(0, 1.35f);
        tv.setPadding(0, dp(10), 0, 0);
        tv.setTextIsSelectable(true);
        tv.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        credFields.addView(tv);
    }

    // ---------------------------------------------------------------------
    // Actions
    // ---------------------------------------------------------------------

    private void copyJson() {
        String session = CredStore.getSessionJson(this);
        if (session == null || session.trim().isEmpty()) {
            Toast.makeText(this, "还没有可复制的凭证", Toast.LENGTH_SHORT).show();
            return;
        }
        String pretty = session;
        try {
            pretty = new JSONObject(session).toString(2);
        } catch (Throwable ignored) {
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("lynkco_session.json", pretty));
            Toast.makeText(this, "已复制 JSON 到剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    private void openGuardScriptEditor() {
        String custom = CredStore.getGuardScript(this);
        final boolean hasCustom = custom != null && !custom.trim().isEmpty();
        String current = hasCustom ? custom : readAssetText("frida/kiwi_guard.js");

        EditText edit = new EditText(this);
        edit.setText(current);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        edit.setTypeface(Typeface.MONOSPACE);
        edit.setTextColor(COLOR_INK);
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setHorizontallyScrolling(false);
        edit.setMinLines(12);
        edit.setMaxLines(18);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setBackground(rounded(COLOR_SURFACE, 12));
        int p = dp(12);
        edit.setPadding(p, p, p, p);

        ScrollView wrap = new ScrollView(this);
        wrap.addView(edit);
        int mp = dp(20);
        wrap.setPadding(mp, dp(12), mp, 0);

        new AlertDialog.Builder(this)
                .setTitle("kiwi_guard.js")
                .setView(wrap)
                .setPositiveButton("保存", (d, w) -> {
                    String text = edit.getText().toString();
                    String def = readAssetText("frida/kiwi_guard.js");
                    if (text != null && text.trim().equals(def.trim())) {
                        CredStore.clearGuardScript(this);
                    } else {
                        CredStore.setGuardScript(this, text);
                    }
                    Toast.makeText(this, "已保存，重启领克 App 后生效", Toast.LENGTH_LONG).show();
                    refreshUi();
                })
                .setNeutralButton("恢复默认", (d, w) -> {
                    CredStore.clearGuardScript(this);
                    Toast.makeText(this, "已恢复内置默认脚本，重启领克 App 后生效", Toast.LENGTH_LONG).show();
                    refreshUi();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String readAssetText(String name) {
        java.io.InputStream in = null;
        try {
            in = getAssets().open(name);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void openManager() {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage("top.nkbe.npatch");
            if (intent == null) {
                Toast.makeText(this, "未安装 NPatch 管理器", Toast.LENGTH_SHORT).show();
                return;
            }
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "打开 NPatch 管理器失败：" + t, Toast.LENGTH_SHORT).show();
        }
    }

    private static String formatTime(long millis) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                    .format(new Date(millis));
        } catch (Throwable t) {
            return String.valueOf(millis);
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
