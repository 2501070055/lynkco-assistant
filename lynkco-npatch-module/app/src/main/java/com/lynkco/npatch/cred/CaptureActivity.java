package com.lynkco.npatch.cred;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Layout;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * List of captured OkHttp requests / responses. Each card opens a detail
 * dialog with per-section copy buttons and cURL export.
 */
public class CaptureActivity extends Activity {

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
    private static final int COLOR_DANGER_TINT = 0x12D93025;
    private static final int COLOR_OK = 0xFF18794E;
    private static final int COLOR_OK_TINT = 0x1418794E;
    private static final int COLOR_WARN = 0xFFB45309;
    private static final int COLOR_WARN_TINT = 0x14B45309;
    private static final int MAX_CONTENT_WIDTH_DP = 560;

    private Typeface mediumTypeface;
    private LinearLayout listContainer;
    private TextView tvCount;
    private ScrollView scrollView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(COLOR_BG);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        setContentView(buildUi());
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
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
        root.setPadding(dp(side), dp(16), dp(side), dp(24));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        Button btnBack = button("‹ 返回", 13.5f, COLOR_ACCENT, 0x00000000, 0, false);
        btnBack.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnBack.setPadding(0, 0, dp(12), 0);
        btnBack.setOnClickListener(v -> finish());
        topRow.addView(btnBack, new LinearLayout.LayoutParams(0, dp(32), 1f));
        tvCount = textView("0 条", 12, COLOR_INK_TERTIARY, mediumTypeface);
        tvCount.setLetterSpacing(0.02f);
        tvCount.setBackground(rounded(COLOR_SURFACE, 20));
        tvCount.setPadding(dp(9), dp(4), dp(9), dp(4));
        topRow.addView(tvCount);
        root.addView(topRow);

        TextView title = textView("请求抓包", 25, COLOR_INK,
                Typeface.create("sans-serif", Typeface.BOLD));
        title.setLetterSpacing(-0.01f);
        title.setPadding(0, dp(2), 0, 0);
        root.addView(title);

        TextView sub = textView("OkHttp 请求 / 响应记录 · 正文截断至 2 KB，最多保留 60 条",
                12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        sub.setLineSpacing(0, 1.35f);
        sub.setPadding(0, dp(4), 0, dp(16));
        root.addView(sub);

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(listContainer);

        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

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

        Button btnRefresh = accentButton("刷新");
        btnRefresh.setOnClickListener(v -> {
            refresh();
            if (scrollView != null) {
                scrollView.post(() -> scrollView.scrollTo(0, 0));
            }
        });
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(0, dp(48), 1.4f);
        refreshLp.rightMargin = dp(10);
        bar.addView(btnRefresh, refreshLp);

        Button btnClear = outlineButton("清空记录", 13.5f);
        btnClear.setTextColor(COLOR_DANGER);
        btnClear.setOnClickListener(v -> confirmClear());
        bar.addView(btnClear, new LinearLayout.LayoutParams(0, dp(48), 1f));

        wrap.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    // ---------------------------------------------------------------------
    // Data
    // ---------------------------------------------------------------------

    private void refresh() {
        JSONArray arr = new JSONArray();
        try {
            arr = new JSONArray(CredStore.getCapturesJson(this));
        } catch (Throwable ignored) {
        }
        tvCount.setText(arr.length() + " 条");
        tvCount.setTextColor(arr.length() > 0 ? COLOR_INK_SECONDARY : COLOR_INK_TERTIARY);
        listContainer.removeAllViews();
        if (arr.length() == 0) {
            listContainer.addView(emptyState("尚未捕获到请求",
                    "请在「LynkCo 凭证提取」首页开启「启用请求抓包」，然后操作 NPatch 打包版领克 App，返回本页点击「刷新」。"));
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) {
                continue;
            }
            listContainer.addView(buildCaptureCard(item));
        }
    }

    private View buildCaptureCard(JSONObject item) {
        String method = item.optString("method", "GET").toUpperCase(Locale.ROOT);
        String host = item.optString("host", "");
        String path = item.optString("path", "/");
        int status = item.optInt("status", 0);
        String error = item.optString("error", "");
        long ts = item.optLong("ts", 0L);
        long duration = item.optLong("duration_ms", -1L);
        String process = processLabel(item.optString("process", ""));

        LinearLayout card = clickableCard();
        card.setPadding(dp(14), dp(13), dp(14), dp(8));
        card.setOnClickListener(v -> showDetail(item));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.addView(methodBadge(method));
        TextView hostView = textView(host.isEmpty() ? "—" : host, 13, COLOR_INK, mediumTypeface);
        hostView.setSingleLine(true);
        hostView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hostLp.leftMargin = dp(8);
        row1.addView(hostView, hostLp);
        TextView statusView = textView(statusText(status, error), 13,
                statusColor(status, error), mediumTypeface);
        statusView.setSingleLine(true);
        statusView.setPadding(dp(8), 0, 0, 0);
        row1.addView(statusView);
        card.addView(row1);

        TextView pathView = textView(path, 12, COLOR_INK_SECONDARY, Typeface.MONOSPACE);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.END);
        pathView.setPadding(0, dp(5), 0, 0);
        card.addView(pathView);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        row3.setPadding(0, dp(6), 0, 0);
        StringBuilder meta = new StringBuilder();
        if (ts > 0) {
            meta.append(formatShortTime(ts));
        }
        if (duration >= 0) {
            if (meta.length() > 0) {
                meta.append(" · ");
            }
            meta.append(duration).append(" ms");
        }
        if (!process.isEmpty()) {
            if (meta.length() > 0) {
                meta.append(" · ");
            }
            meta.append(process);
        }
        TextView metaView = textView(meta.toString(), 11.5f, COLOR_INK_TERTIARY, Typeface.DEFAULT);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        row3.addView(metaView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button detailBtn = button("详情", 12.5f, COLOR_ACCENT, 0x00000000, 0, false);
        detailBtn.setOnClickListener(v -> showDetail(item));
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        detailLp.leftMargin = dp(8);
        row3.addView(detailBtn, detailLp);
        card.addView(row3);
        return card;
    }

    // ---------------------------------------------------------------------
    // Detail dialog
    // ---------------------------------------------------------------------

    private void showDetail(JSONObject item) {
        String method = item.optString("method", "GET").toUpperCase(Locale.ROOT);
        String url = item.optString("url", "");
        String reqHeaders = item.optString("req_headers", "");
        String reqBody = item.optString("req_body", "");
        String respHeaders = item.optString("resp_headers", "");
        String respBody = item.optString("resp_body", "");
        String error = item.optString("error", "");
        int status = item.optInt("status", 0);
        long ts = item.optLong("ts", 0L);
        long duration = item.optLong("duration_ms", -1L);
        String process = processLabel(item.optString("process", ""));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        content.setPadding(pad, dp(6), pad, dp(6));

        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(Gravity.CENTER_VERTICAL);
        summaryRow.addView(methodBadge(method));
        TextView summaryView = textView(buildSummary(status, error, duration, ts, process),
                12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        summaryView.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sumLp.leftMargin = dp(8);
        summaryRow.addView(summaryView, sumLp);
        content.addView(summaryRow);

        addDetailSection(content, "请求 URL", url, "URL");
        if (!reqHeaders.isEmpty()) {
            addDetailSection(content, "请求头", reqHeaders, "请求头");
        }
        if (!reqBody.isEmpty()) {
            addDetailSection(content, "请求体", reqBody, "请求体");
        }
        if (!respHeaders.isEmpty()) {
            addDetailSection(content, "响应头", respHeaders, "响应头");
        }
        if (!respBody.isEmpty()) {
            addDetailSection(content, "响应体", respBody, "响应体");
        }
        if (!error.isEmpty()) {
            addDetailSection(content, "错误", error, "错误");
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("请求详情")
                .setView(scroll)
                .setPositiveButton("复制 cURL", (d, w) -> copyCurl(item))
                .setNegativeButton("关闭", null)
                .create();
        dialog.show();
        try {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setAllCaps(false);
        } catch (Throwable ignored) {
        }
    }

    private String buildSummary(int status, String error, long duration, long ts, String process) {
        StringBuilder first = new StringBuilder();
        if (status > 0) {
            first.append("状态 ").append(status);
        } else if (error != null && !error.isEmpty()) {
            first.append("请求失败");
        }
        if (duration >= 0) {
            if (first.length() > 0) {
                first.append("  ·  ");
            }
            first.append(duration).append(" ms");
        }
        StringBuilder second = new StringBuilder();
        if (ts > 0) {
            second.append(formatFullTime(ts));
        }
        if (process != null && !process.isEmpty()) {
            if (second.length() > 0) {
                second.append("  ·  ");
            }
            second.append(process);
        }
        if (second.length() == 0) {
            return first.toString();
        }
        if (first.length() == 0) {
            return second.toString();
        }
        return first + "\n" + second;
    }

    private void addDetailSection(LinearLayout parent, String label, String value, String copyLabel) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(12);
        TextView l = textView(label, 12, COLOR_INK_SECONDARY, mediumTypeface);
        l.setLetterSpacing(0.01f);
        header.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button copy = button("复制", 12.5f, COLOR_ACCENT, 0x00000000, 0, false);
        copy.setOnClickListener(v -> copyText(copyLabel, value));
        header.addView(copy, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));
        parent.addView(header, hLp);

        TextView tv = textView(value, 11.5f, COLOR_INK, Typeface.MONOSPACE);
        tv.setBackground(rounded(COLOR_SURFACE, 10));
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setLineSpacing(0, 1.3f);
        tv.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.topMargin = dp(6);
        parent.addView(tv, vLp);
    }

    private void copyCurl(JSONObject item) {
        String method = item.optString("method", "GET").toUpperCase(Locale.ROOT);
        String url = item.optString("url", "");
        String reqHeaders = item.optString("req_headers", "");
        String reqBody = item.optString("req_body", "");
        StringBuilder sb = new StringBuilder();
        sb.append("curl -X ").append(method).append(" '").append(escapeSingle(url)).append("'");
        if (!reqHeaders.isEmpty()) {
            for (String line : reqHeaders.split("\n")) {
                String ln = line.trim();
                if (ln.isEmpty()) {
                    continue;
                }
                int colon = ln.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = ln.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                if (name.isEmpty() || name.startsWith(":")
                        || name.equals("host") || name.equals("content-length")
                        || name.equals("connection") || name.equals("accept-encoding")
                        || name.equals("transfer-encoding")) {
                    continue;
                }
                sb.append(" \\\n  -H '").append(escapeSingle(ln)).append("'");
            }
        }
        if (!reqBody.isEmpty()) {
            sb.append(" \\\n  --data-raw '").append(escapeSingle(reqBody)).append("'");
        }
        copyText("cURL", sb.toString());
    }

    private static String escapeSingle(String s) {
        return s == null ? "" : s.replace("'", "'\\''");
    }

    private void copyText(String label, String value) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText(label, value));
        Toast.makeText(this, "已复制：" + label, Toast.LENGTH_SHORT).show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空抓包记录")
                .setMessage("将删除本机保存的全部请求 / 响应记录。")
                .setPositiveButton("清空", (d, w) -> {
                    CredStore.clearCaptures(this);
                    Toast.makeText(this, "已清空抓包记录", Toast.LENGTH_SHORT).show();
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------------------------------------------------------------
    // Shared components
    // ---------------------------------------------------------------------

    private TextView methodBadge(String method) {
        int fg;
        int bg;
        switch (method) {
            case "POST":
                fg = COLOR_ACCENT;
                bg = COLOR_ACCENT_TINT;
                break;
            case "PUT":
            case "PATCH":
                fg = COLOR_WARN;
                bg = COLOR_WARN_TINT;
                break;
            case "DELETE":
                fg = COLOR_DANGER;
                bg = COLOR_DANGER_TINT;
                break;
            case "GET":
            default:
                fg = COLOR_OK;
                bg = COLOR_OK_TINT;
                break;
        }
        TextView tv = textView(method, 10.5f, fg, mediumTypeface);
        tv.setLetterSpacing(0.04f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(bg, 6));
        tv.setPadding(dp(7), dp(3), dp(7), dp(3));
        return tv;
    }

    private static String statusText(int status, String error) {
        if (status > 0) {
            return String.valueOf(status);
        }
        if (error != null && !error.isEmpty()) {
            return "ERR";
        }
        return "—";
    }

    private static int statusColor(int status, String error) {
        if (status >= 200 && status < 400) {
            return COLOR_OK;
        }
        return COLOR_DANGER;
    }

    private static String processLabel(String process) {
        if (process == null || process.isEmpty()) {
            return "";
        }
        if (process.equals("com.lynkco.customer")) {
            return "主进程";
        }
        if (process.startsWith("com.lynkco.customer:")) {
            return "进程 " + process.substring("com.lynkco.customer".length());
        }
        return process;
    }

    private LinearLayout clickableCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = rounded(COLOR_CARD, 14);
        bg.setStroke(1, COLOR_BORDER);
        c.setBackground(new RippleDrawable(ColorStateList.valueOf(0x14111113), bg, bg));
        c.setClickable(true);
        c.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    private View emptyState(String title, String body) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = rounded(COLOR_CARD, 14);
        bg.setStroke(1, COLOR_BORDER);
        box.setBackground(bg);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        box.addView(textView(title, 14, COLOR_INK, mediumTypeface));
        TextView b = textView(body, 12.5f, COLOR_INK_SECONDARY, Typeface.DEFAULT);
        b.setLineSpacing(0, 1.4f);
        b.setPadding(0, dp(4), 0, 0);
        box.addView(b);
        return box;
    }

    private TextView textView(String text, float sizeSp, int color, Typeface typeface) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTextColor(color);
        tv.setTypeface(typeface);
        return tv;
    }

    private Button accentButton(String label) {
        return button(label, 14, 0xFFFFFFFF, COLOR_ACCENT, 0, true);
    }

    private Button outlineButton(String label, float sizeSp) {
        return button(label, sizeSp, COLOR_INK, COLOR_CARD, COLOR_BORDER, false);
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

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int contentSideDp() {
        int screenWidthDp = getResources().getConfiguration().screenWidthDp;
        return Math.max(20, (screenWidthDp - MAX_CONTENT_WIDTH_DP) / 2);
    }

    private static String formatShortTime(long millis) {
        try {
            return new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                    .format(new Date(millis));
        } catch (Throwable t) {
            return String.valueOf(millis);
        }
    }

    private static String formatFullTime(long millis) {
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
