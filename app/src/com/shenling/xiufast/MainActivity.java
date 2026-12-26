package com.shenling.xiufast;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.OverrideOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    // Theme sampled from the app icon: deep navy base (#1C1C52) with a
    // cyan (#00D7FE) -> blue -> violet speed-stream gradient.
    static final int BG = 0xFF11112B;
    static final int CARD = 0xFF1D1D4D;
    static final int CARD2 = 0xFF262664;
    static final int ACCENT = 0xFF00D7FE;
    static final int ACCENT2 = 0xFF2979FF;
    static final int ACCENT3 = 0xFF7C4DFF;
    static final int TEXT = 0xFFF4F7FF;
    static final int SUB = 0xFF9AA3C7;
    static final int ON_ACCENT = 0xFF0A1030;

    static final String GROUP_ALL = "全部";
    static final String GROUP_NONE = "未分组";

    SharedPreferences prefs;
    JSONArray nodes = new JSONArray();
    JSONArray subs = new JSONArray();
    JSONArray groups = new JSONArray(); // custom group names (may be empty groups)
    String groupFilter = GROUP_ALL;
    List<JSONObject> shown = new ArrayList<>();
    NodeAdapter adapter;
    TextView statusTv, speedTv, subInfoTv, nodeTv, diagTv, emptyTv;
    TextView homeFlagTv, homeNodeNameTv, homeNodeSubTv, upSpeedTv, downSpeedTv;
    TextView statStatusTv, statDurTv, statUpTv, statDownTv, statUpTotalTv, statDownTotalTv;
    LinearLayout chipsRow;
    View[] pages = new View[4];
    TextView[] navIcons = new TextView[4];
    TextView[] navLabels = new TextView[4];
    int currentPage = 0;
    double curUpSpeed = 0, curDownSpeed = 0;
    long totalUpBytes = 0, totalDownBytes = 0;
    long lastProbeSeen = 0;
    long lastToggleAt = 0;
    final java.util.concurrent.atomic.AtomicBoolean subUpdating =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    final java.util.concurrent.atomic.AtomicBoolean pollInFlight =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    Button connectBtn;
    Button[] modeBtns = new Button[4];
    String[] uiModes = {"auto", "rule", "global", "direct"};
    String[] modes = {"rule", "global", "direct"};
    String[] modeNames = {"规则", "全局", "直连"};
    Handler handler = new Handler(Looper.getMainLooper());
    long lastUp = -1, lastDown = -1, lastTrafficAt = 0;
    boolean polling = false;

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    GradientDrawable gradRound(int radius) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{ACCENT, ACCENT2, ACCENT3});
        g.setCornerRadius(dp(radius));
        return g;
    }

    GradientDrawable gradSoftRound(int radius) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF0E3A5C, 0xFF1E2A6E, 0xFF33235E});
        g.setCornerRadius(dp(radius));
        return g;
    }

    TextView tv(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    Button btn(String s, int bg, int fg) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(14);
        b.setTextColor(fg);
        b.setBackground(round(bg, 12));
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = CoreConfig.prefs(this);
        loadData();
        CoreConfig.ensureAssets(this);
        buildUi();
        handleIntent(getIntent());
        refreshList();
        updateStatusUi();
        startPolling();
        // auto update subscriptions older than interval
        maybeAutoUpdateSubs();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    void handleIntent(Intent intent) {
        if (intent == null) return;
        // NOTE: widget toggle no longer routes through here. The old
        // TOGGLE_CONNECT intent was replayed by onCreate after rotation/
        // process recreation, auto-disconnecting; and any app could forge
        // it. ToggleReceiver (exported=false) handles the widget now.
        if (intent.getData() == null) return;
        Uri uri = intent.getData();
        String url = uri.getQueryParameter("url");
        if (url == null) url = uri.getQueryParameter("subscribe");
        if (url != null && url.length() > 0) {
            final String subUrl = url;
            new AlertDialog.Builder(this)
                    .setTitle("导入订阅")
                    .setMessage(subUrl)
                    .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { addSubscription(subUrl, ""); }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }
    }

    void loadData() {
        CoreConfig.refreshStoredNodes(this);
        try { nodes = new JSONArray(prefs.getString("nodes", "[]")); } catch (Exception e) { nodes = new JSONArray(); }
        try { subs = new JSONArray(prefs.getString("subs", "[]")); } catch (Exception e) { subs = new JSONArray(); }
        try { groups = new JSONArray(prefs.getString("groups", "[]")); } catch (Exception e) { groups = new JSONArray(); }
        groupFilter = prefs.getString("group_filter", GROUP_ALL);
        if (groupFilter == null || groupFilter.length() == 0) groupFilter = GROUP_ALL;
        migrateGroups();
    }

    /** Old nodes have no group field: infer from subscription name, else 未分组. */
    void migrateGroups() {
        boolean changed = false;
        int groupsBefore = groups.length();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String g = n.optString("group", "");
            if (g.length() == 0) {
                String subUrl = n.optString("sub", "");
                g = GROUP_NONE;
                if (subUrl.length() > 0) {
                    for (int j = 0; j < subs.length(); j++) {
                        JSONObject s = subs.optJSONObject(j);
                        if (s != null && subUrl.equals(s.optString("url", ""))) {
                            g = s.optString("group", "");
                            if (g.length() == 0) g = s.optString("name", GROUP_NONE);
                            break;
                        }
                    }
                }
                try { n.put("group", g); } catch (Exception ignored) {}
                changed = true;
            }
            if (!GROUP_NONE.equals(g)) ensureGroup(g);
        }
        if (changed || groups.length() != groupsBefore) saveData();
    }

    void saveData() {
        prefs.edit().putString("nodes", nodes.toString()).putString("subs", subs.toString())
                .putString("groups", groups.toString()).apply();
    }

    boolean ensureGroup(String name) {
        if (name == null || name.length() == 0 || GROUP_ALL.equals(name) || GROUP_NONE.equals(name)) return false;
        for (int i = 0; i < groups.length(); i++) {
            if (name.equals(groups.optString(i))) return false;
        }
        groups.put(name);
        return true;
    }

    /** Fresh group name for one paste import: 导入 MM-dd HH:mm, suffixed (2)(3)… on clash. */
    String newImportGroupName() {
        String base = "导入 " + new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date());
        java.util.Set<String> taken = new java.util.HashSet<>(groupNames());
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n != null) taken.add(nodeGroup(n));
        }
        for (int i = 0; i < subs.length(); i++) {
            JSONObject s = subs.optJSONObject(i);
            if (s != null) taken.add(s.optString("group", ""));
        }
        if (!taken.contains(base)) return base;
        for (int k = 2; ; k++) {
            String cand = base + " (" + k + ")";
            if (!taken.contains(cand)) return cand;
        }
    }

    List<String> groupNames() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < groups.length(); i++) {
            String g = groups.optString(i);
            if (g.length() > 0 && !out.contains(g)) out.add(g);
        }
        return out;
    }

    int groupCount(String g) {
        if (GROUP_ALL.equals(g)) return nodes.length();
        int c = 0;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n != null && g.equals(n.optString("group", GROUP_NONE))) c++;
        }
        return c;
    }

    String nodeGroup(JSONObject n) {
        String g = n.optString("group", "");
        return g.length() > 0 ? g : GROUP_NONE;
    }

    // ---------- v1.5.0 four-tab layout (home / nodes / stats / settings) ----------
    GradientDrawable gradOval() {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF00D7FE, 0xFF2979FF, 0xFF7C4DFF});
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(dp(3), 0xFF7FE9FF);
        return g;
    }

    GradientDrawable ovalRound(int color, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(dp(3), stroke);
        return g;
    }

    /** Locally drawn globe + orbit atmosphere behind the connect button. */
    class GlobeView extends View {
        GlobeView(Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f * 0.94f;
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            // stars
            p.setColor(0xFF9FD8FF);
            long seed = 42;
            for (int i = 0; i < 46; i++) {
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                float x = (float) ((seed >>> 33) % 1000) / 1000f * getWidth();
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                float y = (float) ((seed >>> 33) % 1000) / 1000f * getHeight();
                p.setAlpha(60 + (int) ((seed >>> 20) % 140));
                canvas.drawCircle(x, y, dp(1), p);
            }
            p.setAlpha(255);
            // globe fill
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setShader(new android.graphics.RadialGradient(cx - r * 0.35f, cy - r * 0.4f, r * 1.5f,
                    new int[]{0xFF1B4E8F, 0xFF0D1B4D, 0xFF070A2A}, null,
                    android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, p);
            p.setShader(null);
            // graticule
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(1) * 0.7f));
            p.setColor(0xFF2E7FD9);
            p.setAlpha(150);
            for (int i = -2; i <= 2; i++) {
                float h = r * (1f - Math.abs(i) * 0.34f);
                float yy = cy + i * r * 0.36f;
                canvas.drawOval(new android.graphics.RectF(cx - h, yy - r * 0.16f, cx + h, yy + r * 0.16f), p);
                float w = r * (1f - Math.abs(i) * 0.34f);
                canvas.drawOval(new android.graphics.RectF(cx - w * 0.42f, cy - r, cx + w * 0.42f, cy + r), p);
            }
            // rim with cyan->violet gradient
            p.setAlpha(255);
            p.setStrokeWidth(dp(2));
            p.setShader(new android.graphics.LinearGradient(cx - r, cy - r, cx + r, cy + r,
                    new int[]{0xFF00D7FE, 0xFF2979FF, 0xFF7C4DFF}, null,
                    android.graphics.Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, p);
            p.setShader(null);
            // orbit arcs
            p.setStrokeWidth(Math.max(1f, dp(1) * 0.8f));
            canvas.save();
            canvas.rotate(-18, cx, cy);
            p.setColor(0xFF00D7FE); p.setAlpha(170);
            canvas.drawOval(new android.graphics.RectF(cx - r * 1.18f, cy - r * 0.42f, cx + r * 1.18f, cy + r * 0.42f), p);
            canvas.restore();
            canvas.save();
            canvas.rotate(24, cx, cy);
            p.setColor(0xFF7C4DFF); p.setAlpha(150);
            canvas.drawOval(new android.graphics.RectF(cx - r * 1.12f, cy - r * 0.5f, cx + r * 1.12f, cy + r * 0.5f), p);
            canvas.restore();
            p.setAlpha(255);
        }
    }

    /** Signal bars by real latency level 0..4. */
    class SignalView extends View {
        int level = 0;
        SignalView(Context c) { super(c); }
        void setLevel(int l) { level = l; invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            float w = getWidth() / 4f;
            for (int i = 0; i < 4; i++) {
                float h = getHeight() * (0.3f + i * 0.23f);
                p.setColor(i < level ? 0xFF2EE59D : 0xFF3A3F6E);
                canvas.drawRoundRect(new android.graphics.RectF(
                        i * w + dp(1), getHeight() - h, (i + 1) * w - dp(1), getHeight()),
                        dp(2), dp(2), p);
            }
        }
    }

    /** Flag emoji guessed from the node name; globe when unknown. Local only. */
    static String flagOf(JSONObject n) {
        if (n == null) return "🌐";
        String type = n.optString("type");
        if ("urltest".equals(type)) return "⚡";
        if ("chain".equals(type)) return "🔗";
        String name = n.optString("name", "");
        String s = name.toLowerCase(Locale.US);
        String[][] map = {
                {"香港", "🇭🇰"}, {"hong kong", "🇭🇰"}, {"hk", "🇭🇰"},
                {"台湾", "🇹🇼"}, {"taiwan", "🇹🇼"}, {"台北", "🇹🇼"},
                {"澳门", "🇲🇴"}, {"macau", "🇲🇴"},
                {"新加坡", "🇸🇬"}, {"singapore", "🇸🇬"}, {"狮城", "🇸🇬"},
                {"日本", "🇯🇵"}, {"japan", "🇯🇵"}, {"东京", "🇯🇵"}, {"大阪", "🇯🇵"},
                {"韩国", "🇰🇷"}, {"korea", "🇰🇷"}, {"首尔", "🇰🇷"},
                {"美国", "🇺🇸"}, {"united states", "🇺🇸"}, {"纽约", "🇺🇸"}, {"洛杉矶", "🇺🇸"},
                {"圣何塞", "🇺🇸"}, {"西雅图", "🇺🇸"}, {"芝加哥", "🇺🇸"}, {"达拉斯", "🇺🇸"},
                {"德国", "🇩🇪"}, {"germany", "🇩🇪"}, {"法兰克福", "🇩🇪"},
                {"英国", "🇬🇧"}, {"london", "🇬🇧"}, {"伦敦", "🇬🇧"},
                {"加拿大", "🇨🇦"}, {"canada", "🇨🇦"}, {"多伦多", "🇨🇦"}, {"温哥华", "🇨🇦"},
                {"法国", "🇫🇷"}, {"france", "🇫🇷"}, {"巴黎", "🇫🇷"},
                {"荷兰", "🇳🇱"}, {"netherlands", "🇳🇱"}, {"阿姆斯特丹", "🇳🇱"},
                {"澳大利亚", "🇦🇺"}, {"australia", "🇦🇺"}, {"悉尼", "🇦🇺"}, {"澳洲", "🇦🇺"},
                {"俄罗斯", "🇷🇺"}, {"russia", "🇷🇺"}, {"莫斯科", "🇷🇺"},
                {"印度", "🇮🇳"}, {"india", "🇮🇳"},
                {"土耳其", "🇹🇷"}, {"turkey", "🇹🇷"},
                {"巴西", "🇧🇷"}, {"brazil", "🇧🇷"},
                {"西班牙", "🇪🇸"}, {"spain", "🇪🇸"},
                {"意大利", "🇮🇹"}, {"italy", "🇮🇹"},
                {"瑞士", "🇨🇭"}, {"switzerland", "🇨🇭"},
                {"瑞典", "🇸🇪"}, {"sweden", "🇸🇪"},
                {"芬兰", "🇫🇮"}, {"finland", "🇫🇮"},
                {"波兰", "🇵🇱"}, {"poland", "🇵🇱"},
                {"乌克兰", "🇺🇦"}, {"ukraine", "🇺🇦"},
                {"越南", "🇻🇳"}, {"vietnam", "🇻🇳"},
                {"泰国", "🇹🇭"}, {"thailand", "🇹🇭"},
                {"马来西亚", "🇲🇾"}, {"malaysia", "🇲🇾"}, {"吉隆坡", "🇲🇾"},
                {"印度尼西亚", "🇮🇩"}, {"印尼", "🇮🇩"}, {"indonesia", "🇮🇩"},
                {"菲律宾", "🇵🇭"}, {"philippines", "🇵🇭"},
                {"阿联酋", "🇦🇪"}, {"迪拜", "🇦🇪"}, {"dubai", "🇦🇪"},
                {"新西兰", "🇳🇿"}, {"new zealand", "🇳🇿"},
                {"爱尔兰", "🇮🇪"}, {"ireland", "🇮🇪"},
                {"奥地利", "🇦🇹"}, {"austria", "🇦🇹"},
                {"比利时", "🇧🇪"}, {"belgium", "🇧🇪"},
                {"捷克", "🇨🇿"}, {"czech", "🇨🇿"},
                {"中国", "🇨🇳"}, {"china", "🇨🇳"}, {"上海", "🇨🇳"}, {"北京", "🇨🇳"},
                {"广州", "🇨🇳"}, {"深圳", "🇨🇳"},
        };
        for (String[] e : map) {
            if (s.contains(e[0])) return e[1];
        }
        return "🌐";
    }

    static String protocolLabel(JSONObject n) {
        String t = n.optString("type", "");
        if ("urltest".equals(t)) return "自动最快";
        if ("chain".equals(t)) return "链式";
        if ("shadowsocks".equals(t)) return "Shadowsocks";
        if ("hysteria2".equals(t)) return "Hysteria2";
        if (t.length() == 0) return "节点";
        return t.toUpperCase(Locale.US);
    }

    static String transportLabel(JSONObject n) {
        try {
            JSONObject out = new JSONObject(n.optString("outbound", "{}"));
            JSONObject tr = out.optJSONObject("transport");
            if (tr != null && tr.optString("type").length() > 0) {
                return tr.optString("type").toUpperCase(Locale.US);
            }
            String net = out.optString("network", "");
            if (net.length() > 0) return net.toUpperCase(Locale.US);
        } catch (Exception ignored) {}
        String t = n.optString("type", "");
        if ("hysteria2".equals(t) || "tuic".equals(t) || "wireguard".equals(t)) return "UDP";
        return "TCP";
    }

    void showPage(int idx) {
        currentPage = idx;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            if (navIcons[i] != null) navIcons[i].setTextColor(i == idx ? ACCENT : SUB);
            if (navLabels[i] != null) {
                navLabels[i].setTextColor(i == idx ? ACCENT : SUB);
                navLabels[i].setTypeface(i == idx ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        }
        if (idx == 2) updateStatsUi();
    }

    LinearLayout sectionTitle(String s) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView t = tv(s, 13, SUB, true);
        t.setPadding(dp(4), dp(16), 0, dp(6));
        row.addView(t);
        return row;
    }

    /** Settings list row: icon + title + value + chevron, whole row tappable. */
    LinearLayout settingItem(String icon, String title, String value, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round(CARD, 14));
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(4), dp(2), dp(4));
        row.setLayoutParams(lp);
        TextView ic = tv(icon, 17, ACCENT, false);
        ic.setGravity(Gravity.CENTER);
        row.addView(ic, new LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(tv(title, 15, TEXT, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null && value.length() > 0) {
            TextView v = tv(value, 12, SUB, false);
            v.setSingleLine(true);
            row.addView(v);
        }
        TextView chev = tv("  ›", 16, SUB, false);
        row.addView(chev);
        row.setOnClickListener(click);
        return row;
    }

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        FrameLayout pageWrap = new FrameLayout(this);
        pages[0] = buildHomePage();
        pages[1] = buildNodesPage();
        pages[2] = buildStatsPage();
        pages[3] = buildSettingsPage();
        for (View pg : pages) {
            pageWrap.addView(pg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        root.addView(pageWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // bottom four-tab navigation: 首页 / 节点 / 统计 / 设置
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xFF14143A);
        nav.setPadding(dp(8), dp(6), dp(8), dp(8));
        String[] navIcon = {"⌂", "☷", "▥", "⚙"};
        String[] navName = {"首页", "节点", "统计", "设置"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            navIcons[i] = tv(navIcon[i], 20, SUB, false);
            navIcons[i].setGravity(Gravity.CENTER);
            navLabels[i] = tv(navName[i], 11, SUB, false);
            navLabels[i].setGravity(Gravity.CENTER);
            item.addView(navIcons[i]);
            item.addView(navLabels[i]);
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showPage(idx); }
            });
            nav.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(nav);

        setContentView(root);
        showPage(0);
        updateModeUi();
        updateSubInfo();
    }

    View buildHomePage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.addView(col);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = tv("XIU FAST", 30, TEXT, true);
        title.setTypeface(Typeface.create(Typeface.DEFAULT_BOLD, Typeface.ITALIC));
        titleCol.addView(title);
        titleCol.addView(tv("极速连接 · 畅享网络", 12, SUB, false));
        titleRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button gear = btn("⚙", CARD, TEXT);
        gear.setTextSize(18);
        gear.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(42)));
        gear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPage(3); }
        });
        titleRow.addView(gear);
        col.addView(titleRow);

        // globe atmosphere + big circular connect button
        FrameLayout stage = new FrameLayout(this);
        GlobeView globe = new GlobeView(this);
        stage.addView(globe, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        connectBtn = new Button(this);
        connectBtn.setText("⚡\n连接");
        connectBtn.setTextSize(20);
        connectBtn.setTextColor(0xFFFFFFFF);
        connectBtn.setTypeface(Typeface.DEFAULT_BOLD);
        connectBtn.setAllCaps(false);
        connectBtn.setBackground(gradOval());
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleConnect(); }
        });
        FrameLayout.LayoutParams cbLp = new FrameLayout.LayoutParams(dp(172), dp(172));
        cbLp.gravity = Gravity.CENTER;
        stage.addView(connectBtn, cbLp);
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
        stageLp.setMargins(0, dp(10), 0, 0);
        col.addView(stage, stageLp);

        // status capsule
        LinearLayout capRow = new LinearLayout(this);
        capRow.setOrientation(LinearLayout.HORIZONTAL);
        capRow.setGravity(Gravity.CENTER);
        statusTv = tv("● 未连接", 13, TEXT, false);
        statusTv.setBackground(round(CARD, 999));
        statusTv.setPadding(dp(18), dp(7), dp(18), dp(7));
        capRow.addView(statusTv);
        col.addView(capRow);

        diagTv = tv("", 12, 0xFFFFC857, false);
        diagTv.setGravity(Gravity.CENTER);
        diagTv.setPadding(dp(8), dp(8), dp(8), 0);
        diagTv.setVisibility(View.GONE);
        col.addView(diagTv);

        // upload / download speed cards
        LinearLayout speedRow = new LinearLayout(this);
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.setMargins(0, dp(14), 0, 0);
        speedRow.setLayoutParams(srLp);
        upSpeedTv = tv("0 B/s", 17, TEXT, true);
        downSpeedTv = tv("0 B/s", 17, TEXT, true);
        speedRow.addView(speedCard("↑", "上传", upSpeedTv));
        speedRow.addView(speedCard("↓", "下载", downSpeedTv));
        col.addView(speedRow);

        // current node card -> nodes page
        LinearLayout nodeCard = new LinearLayout(this);
        nodeCard.setOrientation(LinearLayout.HORIZONTAL);
        nodeCard.setGravity(Gravity.CENTER_VERTICAL);
        nodeCard.setBackground(round(CARD, 16));
        nodeCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams ncLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ncLp.setMargins(dp(2), dp(12), dp(2), 0);
        nodeCard.setLayoutParams(ncLp);
        homeFlagTv = tv("🌐", 26, TEXT, false);
        nodeCard.addView(homeFlagTv, new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout nodeCol = new LinearLayout(this);
        nodeCol.setOrientation(LinearLayout.VERTICAL);
        homeNodeNameTv = tv("还没有节点", 15, TEXT, true);
        homeNodeNameTv.setSingleLine(true);
        nodeCol.addView(homeNodeNameTv);
        homeNodeSubTv = tv("点这里去节点页导入", 12, SUB, false);
        homeNodeSubTv.setSingleLine(true);
        nodeCol.addView(homeNodeSubTv);
        nodeCard.addView(nodeCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nodeCard.addView(tv("›", 20, SUB, false));
        nodeCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPage(1); }
        });
        col.addView(nodeCard);
        return scroll;
    }

    LinearLayout speedCard(String arrow, String label, TextView valueTv) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(round(CARD, 16));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(4), 0, dp(4), 0);
        card.setLayoutParams(lp);
        TextView ar = tv(arrow, 20, ACCENT, true);
        card.addView(ar, new LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.addView(tv(label, 12, SUB, false));
        c.addView(valueTv);
        card.addView(c);
        return card;
    }

    View buildNodesPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(14), dp(14), dp(8));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(tv("节点选择", 22, TEXT, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button refresh = btn("⟳", CARD, TEXT);
        refresh.setTextSize(18);
        refresh.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(42)));
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { updateAllSubs(true); }
        });
        titleRow.addView(refresh);
        col.addView(titleRow);

        // group tabs (no search module, per user)
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setPadding(dp(2), dp(10), dp(2), dp(4));
        chipsScroll.addView(chipsRow);
        col.addView(chipsScroll);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        Button pasteBtn = btn("粘贴导入", CARD, TEXT);
        pasteBtn.setTextSize(13);
        pasteBtn.setSingleLine(true);
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPasteImport(); }
        });
        Button subBtn = btn("＋订阅", CARD, TEXT);
        subBtn.setTextSize(13);
        subBtn.setSingleLine(true);
        subBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showImportSub(); }
        });
        Button speedBtn = btn("全部测速", CARD, TEXT);
        speedBtn.setTextSize(13);
        speedBtn.setSingleLine(true);
        speedBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { testAllLatency(); }
        });
        Button moreBtn = btn("更多功能", CARD, TEXT);
        moreBtn.setTextSize(13);
        moreBtn.setSingleLine(true);
        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMore(); }
        });
        actRow.addView(pasteBtn); actRow.addView(subBtn);
        actRow.addView(speedBtn); actRow.addView(moreBtn);
        col.addView(actRow);

        FrameLayout listWrap = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        adapter = new NodeAdapter();
        list.setAdapter(adapter);
        listWrap.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyTv = tv("", 15, SUB, false);
        emptyTv.setGravity(Gravity.CENTER);
        emptyTv.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyTv.setVisibility(View.GONE);
        listWrap.addView(emptyTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(listWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return col;
    }

    LinearLayout statCard(String label, TextView valueTv) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 16));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        card.setLayoutParams(lp);
        card.addView(tv(label, 12, SUB, false));
        valueTv.setPadding(0, dp(4), 0, 0);
        card.addView(valueTv);
        return card;
    }

    View buildStatsPage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(14), dp(14), dp(16));
        scroll.addView(col);
        col.addView(tv("统计", 22, TEXT, true));

        statStatusTv = tv("未连接", 16, TEXT, true);
        statDurTv = tv("--", 16, TEXT, true);
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.addView(statCard("连接状态", statStatusTv));
        r1.addView(statCard("连接时长", statDurTv));
        col.addView(r1);

        statUpTv = tv("0 B/s", 16, TEXT, true);
        statDownTv = tv("0 B/s", 16, TEXT, true);
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(statCard("↑ 上传速度", statUpTv));
        r2.addView(statCard("↓ 下载速度", statDownTv));
        col.addView(r2);

        statUpTotalTv = tv("0B", 16, TEXT, true);
        statDownTotalTv = tv("0B", 16, TEXT, true);
        LinearLayout r3 = new LinearLayout(this);
        r3.setOrientation(LinearLayout.HORIZONTAL);
        r3.addView(statCard("本次上传总量", statUpTotalTv));
        r3.addView(statCard("本次下载总量", statDownTotalTv));
        col.addView(r3);

        nodeTv = tv("", 14, TEXT, false);
        LinearLayout nodeCard = new LinearLayout(this);
        nodeCard.setOrientation(LinearLayout.VERTICAL);
        nodeCard.setBackground(round(CARD, 16));
        nodeCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams ncLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ncLp.setMargins(dp(4), dp(4), dp(4), dp(4));
        nodeCard.setLayoutParams(ncLp);
        nodeCard.addView(tv("当前节点 / 模式", 12, SUB, false));
        nodeTv.setPadding(0, dp(4), 0, 0);
        nodeCard.addView(nodeTv);
        speedTv = tv("本地代理 127.0.0.1:2080（SOCKS/HTTP）", 12, SUB, false);
        speedTv.setPadding(0, dp(6), 0, 0);
        nodeCard.addView(speedTv);
        subInfoTv = tv("", 12, SUB, false);
        subInfoTv.setPadding(0, dp(4), 0, 0);
        nodeCard.addView(subInfoTv);
        col.addView(nodeCard);

        col.addView(sectionTitle("工具"));
        col.addView(settingItem("◎", "出口 IP", "", new View.OnClickListener() {
            @Override public void onClick(View v) { checkExitIp(); }
        }));
        col.addView(settingItem("▤", "核心日志（含导出）", "", new View.OnClickListener() {
            @Override public void onClick(View v) { showLogs(); }
        }));
        col.addView(settingItem("▦", "网页仪表盘", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showDashboard(MainActivity.this); }
        }));
        return scroll;
    }

    String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    View buildSettingsPage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(14), dp(14), dp(16));
        scroll.addView(col);
        col.addView(tv("设置", 22, TEXT, true));

        // connection mode card: 自动 / 规则 / 全局 (+ 直连 row below)
        col.addView(sectionTitle("🚀 连接模式"));
        LinearLayout modeCard = new LinearLayout(this);
        modeCard.setOrientation(LinearLayout.VERTICAL);
        modeCard.setBackground(round(CARD, 16));
        modeCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mcLp.setMargins(dp(2), dp(2), dp(2), dp(4));
        modeCard.setLayoutParams(mcLp);
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] uiNames = {"⚡\n自动", "☰\n规则", "🌐\n全局", "直连（不走节点）"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            modeBtns[i] = btn(uiNames[i], CARD2, SUB);
            modeBtns[i].setTextSize(14);
            modeBtns[i].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { setUiMode(uiModes[idx]); }
            });
            if (i < 3) {
                modeBtns[i].setLayoutParams(new LinearLayout.LayoutParams(0, dp(64), 1));
                LinearLayout.LayoutParams mlp = (LinearLayout.LayoutParams) modeBtns[i].getLayoutParams();
                mlp.setMargins(dp(4), dp(2), dp(4), dp(2));
                modeRow.addView(modeBtns[i]);
            }
        }
        modeCard.addView(modeRow);
        modeBtns[3].setTextSize(13);
        modeBtns[3].setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) modeBtns[3].getLayoutParams();
        dlp.setMargins(dp(4), dp(6), dp(4), dp(2));
        modeCard.addView(modeBtns[3]);
        TextView modeNote = tv("自动 = 自动选择最快节点（规则分流）；直连 = 全部不走节点", 11, SUB, false);
        modeNote.setPadding(dp(6), dp(8), dp(6), 0);
        modeCard.addView(modeNote);
        col.addView(modeCard);

        col.addView(sectionTitle("路由与网络"));
        String tpl = prefs.getString("route_template", "cn");
        String tplName = "ru".equals(tpl) ? "绕过俄罗斯" : "ir".equals(tpl) ? "绕过伊朗" : "绕过中国";
        col.addView(settingItem("⑂", "路由设置（分流模板）", tplName, new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showTemplates(MainActivity.this); }
        }));
        col.addView(settingItem("☰", "自定义路由规则", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showCustomRules(MainActivity.this); }
        }));
        col.addView(settingItem("🌐", "DNS 设置", prefs.contains("dns_remote") ? "自定义" : "默认 DoH",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { FeatureUi.showDnsSettings(MainActivity.this); }
                }));
        String bypass = prefs.getString("bypass_apps", "");
        int bypassCount = (bypass == null || bypass.length() == 0) ? 0 : bypass.split(",").length;
        col.addView(settingItem("▦", "分应用（直连名单）", bypassCount > 0 ? "已选 " + bypassCount : "",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showBypassApps(); }
                }));

        col.addView(sectionTitle("节点与订阅"));
        col.addView(settingItem("＋", "导入订阅", "", new View.OnClickListener() {
            @Override public void onClick(View v) { showImportSub(); }
        }));
        col.addView(settingItem("▤", "订阅管理", subs.length() + " 个", new View.OnClickListener() {
            @Override public void onClick(View v) { showSubManager(); }
        }));
        col.addView(settingItem("⟳", "更新全部订阅", "", new View.OnClickListener() {
            @Override public void onClick(View v) { updateAllSubs(true); }
        }));
        col.addView(settingItem("☷", "分组管理", "", new View.OnClickListener() {
            @Override public void onClick(View v) { showGroupManager(); }
        }));
        col.addView(settingItem("⚡", "自动选择最快节点（新建自动组）", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showAutoGroup(MainActivity.this, null); }
        }));
        col.addView(settingItem("⛓", "链式代理", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showChain(MainActivity.this); }
        }));
        col.addView(settingItem("✎", "手动新建节点", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showManualNode(MainActivity.this, null); }
        }));
        col.addView(settingItem("❄", "冷门协议节点", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showHelperNode(MainActivity.this); }
        }));
        col.addView(settingItem("{ }", "自定义配置 / JSON", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showCustomConfig(MainActivity.this); }
        }));
        col.addView(settingItem("⇅", "按延迟排序", "", new View.OnClickListener() {
            @Override public void onClick(View v) { sortByLatency(); }
        }));

        col.addView(sectionTitle("备份与工具"));
        col.addView(settingItem("☁", "WebDAV 备份", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showWebDav(MainActivity.this); }
        }));
        col.addView(settingItem("▦", "网页仪表盘", "", new View.OnClickListener() {
            @Override public void onClick(View v) { FeatureUi.showDashboard(MainActivity.this); }
        }));
        col.addView(settingItem("◎", "出口 IP", "", new View.OnClickListener() {
            @Override public void onClick(View v) { checkExitIp(); }
        }));
        col.addView(settingItem("▤", "核心日志（含导出）", "", new View.OnClickListener() {
            @Override public void onClick(View v) { showLogs(); }
        }));

        col.addView(sectionTitle("通用"));
        col.addView(settingItem("⚙", "通用设置（广告拦截/局域网/开机自启）", "", new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        }));
        col.addView(settingItem("⟳", "检查更新", "当前版本：" + appVersion(), new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("检查更新")
                        .setMessage("当前版本：" + appVersion()
                                + "\n\nxiu fast 没有在线更新服务器，新版安装包由制作者直接发给你，覆盖安装即可，老数据保留。")
                        .setPositiveButton("好", null)
                        .show();
            }
        }));
        col.addView(settingItem("ⓘ", "关于应用", "", new View.OnClickListener() {
            @Override public void onClick(View v) { showAbout(); }
        }));
        return scroll;
    }

    /** UI mode derived from real state: direct/global by pref, auto when the
     *  selected node is a urltest auto group in rule mode, else rule. */
    String currentUiMode() {
        String mode = prefs.getString("mode", "rule");
        if ("direct".equals(mode) || "global".equals(mode)) return mode;
        JSONObject sel = currentSelectedNode();
        if (sel != null && "urltest".equals(sel.optString("type"))) return "auto";
        return "rule";
    }

    void setUiMode(String ui) {
        // tapping the already-active mode used to full-restart the VPN
        if (ui.equals(currentUiMode())) return;
        if ("auto".equals(ui)) {
            int autoIdx = -1;
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n != null && "urltest".equals(n.optString("type"))) {
                    autoIdx = i;
                    if ("全部".equals(n.optString("auto_scope", "全部"))) break;
                }
            }
            if (autoIdx < 0) {
                if (nodes.length() == 0) { toast("先导入节点"); return; }
                try {
                    JSONObject n = new JSONObject();
                    n.put("name", "自动最快（全部）");
                    n.put("type", "urltest");
                    n.put("server", "全部");
                    n.put("port", 0);
                    n.put("link", "");
                    n.put("outbound", "{}");
                    n.put("auto_scope", "全部");
                    n.put("auto_interval", 3);
                    n.put("auto_tolerance", 50);
                    n.put("group", GROUP_NONE);
                    n.put("latency", -1);
                    nodes.put(n);
                    autoIdx = nodes.length() - 1;
                    saveData();
                } catch (Exception e) {
                    toast("自动组创建失败");
                    return;
                }
            }
            JSONObject auto = nodes.optJSONObject(autoIdx);
            prefs.edit().putString("mode", "rule").putInt("selected", autoIdx)
                    .putString("selected_name", auto != null ? auto.optString("name") : "").apply();
            toast("自动模式：连接后自动选最快节点");
        } else {
            prefs.edit().putString("mode", ui).apply();
            if ("rule".equals(ui) && "auto".equals(currentUiMode())) {
                toast("规则模式（当前节点是自动组，仍自动选最快）");
            }
        }
        updateModeUi();
        refreshList();
        updateStatusUi();
        if (BoxVpnService.running) restartVpn();
    }

    void updateStatsUi() {
        if (statStatusTv == null) return;
        statStatusTv.setText(statusTv != null ? statusTv.getText().toString().replace("● ", "") : "未连接");
        if (BoxVpnService.running && BoxVpnService.startedAt > 0) {
            long sec = (System.currentTimeMillis() - BoxVpnService.startedAt) / 1000;
            long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
            statDurTv.setText(h > 0 ? h + "时" + m + "分" : m + "分" + s + "秒");
        } else {
            statDurTv.setText("--");
        }
        statUpTv.setText(fmtSpeed(curUpSpeed));
        statDownTv.setText(fmtSpeed(curDownSpeed));
        statUpTotalTv.setText(fmtBytes(totalUpBytes));
        statDownTotalTv.setText(fmtBytes(totalDownBytes));
    }

    void showMore() {
        String[] items = {"更新订阅", "按延迟排序", "出口 IP", "分组管理", "订阅管理",
                "自动选择最快节点", "链式代理", "手动新建节点",
                "自定义配置 / JSON 编辑器", "自定义路由规则", "自定义 DNS",
                "分流模板", "WebDAV 备份", "网页仪表盘", "冷门协议节点", "核心日志"};
        new AlertDialog.Builder(this)
                .setTitle("更多")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) updateAllSubs(true);
                        else if (which == 1) sortByLatency();
                        else if (which == 2) checkExitIp();
                        else if (which == 3) showGroupManager();
                        else if (which == 4) showSubManager();
                        else if (which == 5) FeatureUi.showAutoGroup(MainActivity.this, null);
                        else if (which == 6) FeatureUi.showChain(MainActivity.this);
                        else if (which == 7) FeatureUi.showManualNode(MainActivity.this, null);
                        else if (which == 8) FeatureUi.showCustomConfig(MainActivity.this);
                        else if (which == 9) FeatureUi.showCustomRules(MainActivity.this);
                        else if (which == 10) FeatureUi.showDnsSettings(MainActivity.this);
                        else if (which == 11) FeatureUi.showTemplates(MainActivity.this);
                        else if (which == 12) FeatureUi.showWebDav(MainActivity.this);
                        else if (which == 13) FeatureUi.showDashboard(MainActivity.this);
                        else if (which == 14) FeatureUi.showHelperNode(MainActivity.this);
                        else showLogs();
                    }
                }).show();
    }

    void refreshChips() {
        if (chipsRow == null) return;
        chipsRow.removeAllViews();
        List<String> names = new ArrayList<>();
        names.add(GROUP_ALL);
        names.addAll(groupNames());
        names.add(GROUP_NONE);
        // if filter points at a deleted group, fall back to 全部
        if (!names.contains(groupFilter)) {
            groupFilter = GROUP_ALL;
            prefs.edit().putString("group_filter", groupFilter).apply();
        }
        for (final String g : names) {
            boolean sel = g.equals(groupFilter);
            Button chip = btn(g + " " + groupCount(g), sel ? ACCENT : CARD, sel ? ON_ACCENT : SUB);
            if (sel) chip.setBackground(gradRound(12));
            chip.setTextSize(13);
            chip.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            lp.setMargins(dp(3), dp(2), dp(3), dp(2));
            chip.setLayoutParams(lp);
            chip.setPadding(dp(14), 0, dp(14), 0);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    groupFilter = g;
                    prefs.edit().putString("group_filter", groupFilter).apply();
                    refreshList();
                }
            });
            if (!GROUP_ALL.equals(g) && !GROUP_NONE.equals(g)) {
                chip.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) {
                        showGroupActions(g);
                        return true;
                    }
                });
            }
            chipsRow.addView(chip);
        }
        Button addChip = btn("＋分组", CARD, TEXT);
        addChip.setTextSize(13);
        addChip.setSingleLine(true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        alp.setMargins(dp(3), dp(2), dp(3), dp(2));
        addChip.setLayoutParams(alp);
        addChip.setPadding(dp(14), 0, dp(14), 0);
        addChip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showCreateGroup(null); }
        });
        chipsRow.addView(addChip);
    }

    // ---------- group management ----------
    interface GroupPicked { void onPicked(String group); }

    void showCreateGroup(final GroupPicked after) {
        final EditText et = new EditText(this);
        et.setHint("分组名");
        et.setSingleLine(true);
        LinearLayout col = new LinearLayout(this);
        col.setPadding(dp(20), dp(10), dp(20), dp(10));
        col.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("新建分组")
                .setView(col)
                .setPositiveButton("创建", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0) { toast("分组名为空"); return; }
                        if (GROUP_ALL.equals(name) || GROUP_NONE.equals(name)) {
                            toast("不能叫「" + name + "」，换个名字");
                            return;
                        }
                        if (!ensureGroup(name)) { toast("分组已存在"); }
                        saveData();
                        refreshList();
                        if (after != null) after.onPicked(name);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showGroupManager() {
        final List<String> names = groupNames();
        String[] items = new String[names.size() + 1];
        items[0] = "＋ 新建分组";
        for (int i = 0; i < names.size(); i++) {
            items[i + 1] = names.get(i) + "（" + groupCount(names.get(i)) + " 个节点，长按分组条也可管理）";
        }
        new AlertDialog.Builder(this)
                .setTitle("分组管理")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) showCreateGroup(null);
                        else showGroupActions(names.get(which - 1));
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    void showGroupActions(final String group) {
        String[] items = {"重命名分组", "删除分组（组内节点一起删除）"};
        new AlertDialog.Builder(this)
                .setTitle(group + "（" + groupCount(group) + " 个节点）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) showRenameGroup(group);
                        else deleteGroup(group);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showRenameGroup(final String oldName) {
        final EditText et = new EditText(this);
        et.setText(oldName);
        et.setSingleLine(true);
        et.setSelection(oldName.length());
        LinearLayout col = new LinearLayout(this);
        col.setPadding(dp(20), dp(10), dp(20), dp(10));
        col.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("重命名分组")
                .setView(col)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0 || name.equals(oldName)) return;
                        if (GROUP_ALL.equals(name) || GROUP_NONE.equals(name)) {
                            toast("不能叫「" + name + "」，换个名字");
                            return;
                        }
                        if (groupNames().contains(name)) { toast("已有同名分组"); return; }
                        JSONArray kept = new JSONArray();
                        for (int i = 0; i < groups.length(); i++) {
                            String g = groups.optString(i);
                            kept.put(g.equals(oldName) ? name : g);
                        }
                        groups = kept;
                        for (int i = 0; i < nodes.length(); i++) {
                            JSONObject n = nodes.optJSONObject(i);
                            if (n == null) continue;
                            if (oldName.equals(nodeGroup(n))) {
                                try { n.put("group", name); } catch (Exception ignored) {}
                            }
                            if (oldName.equals(n.optString("auto_scope", ""))) {
                                try { n.put("auto_scope", name); } catch (Exception ignored) {}
                            }
                        }
                        // subscriptions that fed this group keep feeding the new name
                        for (int i = 0; i < subs.length(); i++) {
                            JSONObject s = subs.optJSONObject(i);
                            if (s == null) continue;
                            String sg = s.optString("group", "");
                            if (sg.length() == 0) sg = s.optString("name", "");
                            if (oldName.equals(sg)) {
                                try { s.put("group", name); } catch (Exception ignored) {}
                            }
                        }
                        if (oldName.equals(groupFilter)) {
                            groupFilter = name;
                            prefs.edit().putString("group_filter", groupFilter).apply();
                        }
                        saveData();
                        refreshList();
                        toast("已重命名为「" + name + "」");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void deleteGroup(final String group) {
        final int count = groupCount(group);
        JSONObject sel = currentSelectedNode();
        final boolean selInGroup = sel != null && group.equals(nodeGroup(sel));
        new AlertDialog.Builder(this)
                .setTitle("删除分组「" + group + "」？")
                .setMessage("将同时删除组内 " + count + " 个节点，不可恢复。"
                        + (selInGroup ? "\n当前选中节点在这个组里，删除后将断开连接并改选剩余第一个节点。" : ""))
                .setPositiveButton("删除分组和节点", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        JSONObject prevSelected = currentSelectedNode();
                        JSONArray keptGroups = new JSONArray();
                        for (int i = 0; i < groups.length(); i++) {
                            String g = groups.optString(i);
                            if (!group.equals(g)) keptGroups.put(g);
                        }
                        groups = keptGroups;
                        JSONArray keptNodes = new JSONArray();
                        for (int i = 0; i < nodes.length(); i++) {
                            JSONObject n = nodes.optJSONObject(i);
                            if (n != null && !group.equals(nodeGroup(n))) keptNodes.put(n);
                        }
                        nodes = keptNodes;
                        for (int i = 0; i < nodes.length(); i++) {
                            JSONObject n = nodes.optJSONObject(i);
                            if (n != null && group.equals(n.optString("auto_scope", ""))) {
                                try { n.put("auto_scope", "全部"); } catch (Exception ignored) {}
                            }
                        }
                        // subscriptions feeding this group go too, otherwise
                        // the next update would resurrect the deleted nodes
                        JSONArray keptSubs = new JSONArray();
                        for (int i = 0; i < subs.length(); i++) {
                            JSONObject sub = subs.optJSONObject(i);
                            if (sub == null) continue;
                            String sg = sub.optString("group", "");
                            if (sg.length() == 0) sg = sub.optString("name", "");
                            if (!group.equals(sg)) keptSubs.put(sub);
                        }
                        subs = keptSubs;
                        boolean selDied = fixSelectedAfterRemoval(prevSelected);
                        if (group.equals(groupFilter)) {
                            groupFilter = GROUP_ALL;
                            prefs.edit().putString("group_filter", groupFilter).apply();
                        }
                        saveData();
                        refreshList();
                        toast("分组「" + group + "」和组内 " + count + " 个节点已删除"
                                + (selDied ? "，已断开连接" : ""));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showMoveToGroup(final JSONObject n) {
        final List<String> names = new ArrayList<>();
        names.add(GROUP_NONE);
        names.addAll(groupNames());
        String[] items = new String[names.size() + 1];
        for (int i = 0; i < names.size(); i++) {
            items[i] = (names.get(i).equals(nodeGroup(n)) ? "● " : "") + names.get(i);
        }
        items[names.size()] = "＋ 新建分组并移动";
        new AlertDialog.Builder(this)
                .setTitle("移动到分组")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == names.size()) {
                            showCreateGroup(new GroupPicked() {
                                @Override public void onPicked(String group) { moveNode(n, group); }
                            });
                        } else {
                            moveNode(n, names.get(which));
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void moveNode(JSONObject n, String group) {
        try { n.put("group", group); } catch (Exception ignored) {}
        ensureGroup(group);
        saveData();
        refreshList();
        toast("已移动到「" + group + "」");
    }

    void updateModeUi() {
        String cur = currentUiMode();
        for (int i = 0; i < 4; i++) {
            if (modeBtns[i] == null) continue;
            boolean sel = uiModes[i].equals(cur);
            modeBtns[i].setBackground(sel ? gradRound(14) : round(CARD2, 14));
            modeBtns[i].setTextColor(sel ? 0xFFFFFFFF : SUB);
        }
    }

    void updateSubInfo() {
        if (subs.length() == 0) {
            subInfoTv.setText(nodes.length() == 0 ? "还没有节点，先导入订阅或粘贴链接" : nodes.length() + " 个节点");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < subs.length(); i++) {
            JSONObject s = subs.optJSONObject(i);
            if (s == null) continue;
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(s.optString("name", "订阅"));
            String info = s.optString("userinfo", "");
            if (info.length() > 0) sb.append(" ").append(info);
        }
        subInfoTv.setText(sb.toString());
    }

    void refreshList() {
        shown.clear();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            if (!GROUP_ALL.equals(groupFilter) && !groupFilter.equals(nodeGroup(n))) continue;
            shown.add(n);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        refreshChips();
        if (emptyTv != null) {
            if (nodes.length() == 0) {
                emptyTv.setText("还没有节点\n\n点「＋订阅」导入订阅，或「粘贴导入」粘贴节点链接");
                emptyTv.setVisibility(View.VISIBLE);
            } else if (shown.isEmpty()) {
                emptyTv.setText("「" + groupFilter + "」分组里还没有节点\n长按节点可以移动到这个分组");
                emptyTv.setVisibility(View.VISIBLE);
            } else {
                emptyTv.setVisibility(View.GONE);
            }
        }
        updateSubInfo();
        updateStatusUi();
    }

    int selectedIndex() {
        int sel = prefs.getInt("selected", 0);
        if (sel < 0 || sel >= nodes.length()) sel = 0;
        return sel;
    }

    /** After nodes were removed/rebuilt: keep selection on the same node
     *  object if it survived; if the selected node was deleted, fall back
     *  to the first remaining node (or none) and disconnect if the VPN
     *  was running on the deleted node. Returns true if selected died. */
    boolean fixSelectedAfterRemoval(JSONObject prevSelected) {
        if (prevSelected != null) {
            for (int i = 0; i < nodes.length(); i++) {
                if (nodes.optJSONObject(i) == prevSelected) {
                    prefs.edit().putInt("selected", i)
                            .putString("selected_name", prevSelected.optString("name")).apply();
                    return false;
                }
            }
        }
        if (nodes.length() > 0) {
            JSONObject first = nodes.optJSONObject(0);
            prefs.edit().putInt("selected", 0)
                    .putString("selected_name", first != null ? first.optString("name") : "").apply();
        } else {
            prefs.edit().putInt("selected", 0).putString("selected_name", "").apply();
        }
        if (BoxVpnService.running || BoxVpnService.starting) {
            Intent i = new Intent(this, BoxVpnService.class).setAction("STOP");
            startService(i);
        }
        return prevSelected != null;
    }

    JSONObject currentSelectedNode() {
        return nodes.length() > 0 ? nodes.optJSONObject(selectedIndex()) : null;
    }

    class NodeAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int pos, View convert, ViewGroup parent) {
            final JSONObject n = shown.get(pos);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            boolean isSel = nodes.length() > 0 && n == nodes.optJSONObject(selectedIndex());
            row.setBackground(isSel ? gradSoftRound(16) : round(CARD, 16));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            row.setLayoutParams(lp);

            TextView flag = tv(flagOf(n), 26, TEXT, false);
            flag.setGravity(Gravity.CENTER);
            row.addView(flag, new LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView name = tv((isSel ? "● " : "") + n.optString("name"), 15, isSel ? ACCENT : TEXT, isSel);
            name.setSingleLine(true);
            col.addView(name);
            LinearLayout tags = new LinearLayout(MainActivity.this);
            tags.setOrientation(LinearLayout.HORIZONTAL);
            tags.setGravity(Gravity.CENTER_VERTICAL);
            TextView proto = tv(protocolLabel(n), 10, 0xFFB9C8FF, false);
            proto.setBackground(round(CARD2, 6));
            proto.setPadding(dp(7), dp(2), dp(7), dp(2));
            tags.addView(proto);
            TextView trans = tv(transportLabel(n), 10, SUB, false);
            trans.setBackground(round(CARD2, 6));
            trans.setPadding(dp(7), dp(2), dp(7), dp(2));
            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trLp.setMargins(dp(6), 0, 0, 0);
            tags.addView(trans, trLp);
            String subText;
            if ("urltest".equals(n.optString("type"))) {
                subText = "范围 " + n.optString("auto_scope", "全部") + " · " + nodeGroup(n);
            } else if ("chain".equals(n.optString("type"))) {
                subText = n.optString("chain_front_name") + " → " + n.optString("chain_landing_name");
            } else {
                subText = nodeGroup(n);
            }
            TextView subLine = tv("  " + subText, 11, SUB, false);
            subLine.setSingleLine(true);
            tags.addView(subLine);
            LinearLayout.LayoutParams tagsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tagsLp.setMargins(0, dp(5), 0, 0);
            col.addView(tags, tagsLp);
            String noteText = n.optString("note", "");
            if (noteText.length() > 0) {
                TextView noteLine = tv(noteText, 10, 0xFFFFC857, false);
                noteLine.setPadding(0, dp(3), 0, 0);
                col.addView(noteLine);
            }
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            int lat = n.optInt("latency", -1);
            boolean real = "real".equals(n.optString("latency_kind", ""));
            String latStr;
            if (lat == -2) latStr = real ? "不通" : "超时";
            else if (lat >= 0) latStr = real ? lat + " ms" : "TCP " + lat + " ms";
            else latStr = "-- ms";
            TextView latTv = tv(latStr, 12, lat == -2 ? 0xFFFF8FA3 : lat >= 0 ? 0xFF2EE59D : SUB, true);
            latTv.setBackground(round(lat == -2 ? 0xFF3D1526 : lat >= 0 ? 0xFF0E3B2E : CARD2, 999));
            latTv.setPadding(dp(10), dp(4), dp(10), dp(4));
            row.addView(latTv);
            SignalView sig = new SignalView(MainActivity.this);
            sig.setLevel(lat < 0 ? 0 : lat < 80 ? 4 : lat < 150 ? 3 : lat < 300 ? 2 : 1);
            LinearLayout.LayoutParams sigLp = new LinearLayout.LayoutParams(dp(24), dp(18));
            sigLp.setMargins(dp(8), 0, 0, 0);
            row.addView(sig, sigLp);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // tapping the current node must not restart the VPN
                    if (nodes.length() > 0 && n == nodes.optJSONObject(selectedIndex())) return;
                    for (int i = 0; i < nodes.length(); i++) {
                        if (nodes.optJSONObject(i) == n) {
                            prefs.edit().putInt("selected", i).putString("selected_name", n.optString("name")).apply();
                            break;
                        }
                    }
                    refreshList();
                    updateModeUi();
                    updateStatusUi();
                    if (BoxVpnService.running) restartVpn();
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    showNodeMenu(n);
                    return true;
                }
            });
            return row;
        }
    }

    void showNodeMenu(final JSONObject n) {
        String[] items = {"真实测速这个节点", "编辑节点", "JSON 编辑 outbound", "移动到分组", "复制链接", "删除节点"};
        new AlertDialog.Builder(this)
                .setTitle(n.optString("name"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) testOneLatency(n);
                        else if (which == 1) FeatureUi.showManualNode(MainActivity.this, n);
                        else if (which == 2) FeatureUi.showJsonEditNode(MainActivity.this, n);
                        else if (which == 3) showMoveToGroup(n);
                        else if (which == 4) {
                            String link = n.optString("link", "");
                            if (link.length() == 0) { toast("这个节点没有原始链接"); return; }
                            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(ClipData.newPlainText("node", link));
                            toast("已复制");
                        } else if (which == 5) {
                            JSONObject prevSelected = currentSelectedNode();
                            JSONArray kept = new JSONArray();
                            for (int i = 0; i < nodes.length(); i++) {
                                JSONObject o = nodes.optJSONObject(i);
                                if (o != n) kept.put(o);
                            }
                            nodes = kept;
                            // keep selection on the same node object; if the
                            // running node was deleted, disconnect + reselect
                            fixSelectedAfterRemoval(prevSelected);
                            saveData();
                            refreshList();
                            updateStatusUi();
                        }
                    }
                }).show();
    }

    void toast(final String s) {
        handler.post(new Runnable() {
            @Override public void run() { Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show(); }
        });
    }

    // ---------- connect ----------
    void toggleConnect() {
        // debounce: the button text used to lag up to 1.5s behind the
        // real state, so a second tap ("did it register?") was read as
        // cancel/disconnect -- the main "auto disconnect" cause
        long now = System.currentTimeMillis();
        if (now - lastToggleAt < 900) return;
        if (testing.get()) { toast("测速进行中，测完再连接"); return; }
        if (BoxVpnService.connState == 3) { toast("正在处理，稍等一下"); return; }
        lastToggleAt = now;
        if (BoxVpnService.connState == 3) {
            connectBtn.setText("⚡\n处理中");
            connectBtn.setBackground(ovalRound(0xFF5E1F3D, 0xFFFF8FA3));
            connectBtn.setTextColor(0xFFFF8FA3);
            statusTv.setText("● 正在处理…");
            statusTv.setTextColor(TEXT);
            if (diagTv != null) diagTv.setVisibility(View.GONE);
        } else if (BoxVpnService.starting && !BoxVpnService.running) {
            Intent i = new Intent(this, BoxVpnService.class).setAction("STOP");
            startService(i);
            toast("正在取消连接…");
            setConnectBtnIdle();
            return;
        }
        if (BoxVpnService.running) {
            Intent i = new Intent(this, BoxVpnService.class).setAction("STOP");
            startService(i);
            setConnectBtnIdle();
            handler.postDelayed(new Runnable() {
                @Override public void run() { updateStatusUi(); }
            }, 600);
            return;
        }
        if (nodes.length() == 0) { toast("先导入节点"); return; }
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, 1001);
            return;
        }
        startVpn();
    }

    void setConnectBtnIdle() {
        if (connectBtn == null) return;
        connectBtn.setText("⚡\n连接");
        connectBtn.setBackground(gradOval());
        connectBtn.setTextColor(0xFFFFFFFF);
        if (statusTv != null) statusTv.setText("● 未连接");
    }

    void setConnectBtnBusy() {
        if (connectBtn == null) return;
        connectBtn.setText("⚡\n取消连接");
        connectBtn.setBackground(ovalRound(0xFF5E1F3D, 0xFFFF8FA3));
        connectBtn.setTextColor(0xFFFF8FA3);
        if (statusTv != null) statusTv.setText("● 正在连接…");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1001 && resultCode == RESULT_OK) startVpn();
        else if (requestCode == 1001) toast("VPN 授权被拒绝");
        else if (requestCode == REQ_SAVE_LOG) onSaveLogResult(resultCode, data);
    }

    void startVpn() {
        if (!CoreConfig.writeConfig(this)) { toast("配置生成失败：" + CoreConfig.lastError); return; }
        if (Build.VERSION.SDK_INT >= 33) {
            try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002); } catch (Exception ignored) {}
        }
        Intent i = new Intent(this, BoxVpnService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        setConnectBtnBusy();
        handler.postDelayed(new Runnable() {
            @Override public void run() { updateStatusUi(); }
        }, 2500);
    }

    void restartVpn() {
        if (!CoreConfig.writeConfig(this)) {
            toast("配置生成失败：" + CoreConfig.lastError + "（未重启，旧连接保留）");
            return;
        }
        Intent i = new Intent(this, BoxVpnService.class).setAction("RESTART");
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        if (statusTv != null) statusTv.setText("● 正在重连…");
        handler.postDelayed(new Runnable() {
            @Override public void run() { updateStatusUi(); }
        }, 2500);
    }

    String modeName() {
        String ui = currentUiMode();
        if ("auto".equals(ui)) return "自动模式";
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(ui)) return modeNames[i] + "模式";
        return "规则模式";
    }

    void updateStatusUi() {
        if (statusTv == null || connectBtn == null) return;
        // current node line (correct even when the node is filtered out of the list)
        JSONObject sel = nodes.length() > 0 ? nodes.optJSONObject(selectedIndex()) : null;
        if (nodeTv != null) {
            if (sel == null) {
                nodeTv.setText("无 · " + modeName());
            } else {
                nodeTv.setText(sel.optString("name") + " · " + protocolLabel(sel)
                        + " · " + nodeGroup(sel) + " · " + modeName()
                        + (prefs.getBoolean("custom_config_enabled", false) ? " · 自定义配置" : ""));
            }
        }
        if (homeNodeNameTv != null) {
            if (sel == null) {
                homeFlagTv.setText("🌐");
                homeNodeNameTv.setText("还没有节点");
                homeNodeSubTv.setText("点这里去节点页导入");
            } else {
                homeFlagTv.setText(flagOf(sel));
                homeNodeNameTv.setText(sel.optString("name"));
                int lat = sel.optInt("latency", -1);
                String latStr = lat >= 0 ? lat + " ms" : lat == -2 ? "不通" : "-- ms";
                homeNodeSubTv.setText("延迟：" + latStr + " · " + protocolLabel(sel) + " · " + modeName());
            }
        }
        updateModeUi();
        // a finished probe writes the real latency back onto the selected node
        if (BoxVpnService.probeAt > 0 && BoxVpnService.probeAt != lastProbeSeen) {
            lastProbeSeen = BoxVpnService.probeAt;
            // only write latency back onto the node that was probed
            if (sel != null && !sel.optString("name").equals(BoxVpnService.probeNodeName)) sel = null;
            if (sel != null && BoxVpnService.nodeState == 2 && BoxVpnService.nodeDelay >= 0) {
                try {
                    sel.put("latency", BoxVpnService.nodeDelay);
                    sel.put("latency_kind", "real");
                } catch (Exception ignored) {}
                saveData();
                if (adapter != null) adapter.notifyDataSetChanged();
            } else if (sel != null && BoxVpnService.nodeState == 3 && BoxVpnService.running) {
                try {
                    sel.put("latency", -2);
                    sel.put("latency_kind", "real");
                } catch (Exception ignored) {}
                saveData();
                if (adapter != null) adapter.notifyDataSetChanged();
            }
        }
        if (BoxVpnService.starting && !BoxVpnService.running) {
            connectBtn.setText("⚡\n取消连接");
            connectBtn.setBackground(ovalRound(0xFF5E1F3D, 0xFFFF8FA3));
            connectBtn.setTextColor(0xFFFF8FA3);
            statusTv.setText("● 正在连接…");
            statusTv.setTextColor(TEXT);
            if (diagTv != null) diagTv.setVisibility(View.GONE);
        } else if (BoxVpnService.running) {
            connectBtn.setText("⚡\n断开");
            connectBtn.setBackground(ovalRound(0xFF5E1F3D, 0xFFFF8FA3));
            connectBtn.setTextColor(0xFFFF8FA3);
            if (BoxVpnService.nodeState == 2) {
                statusTv.setText("● 已连接 · 节点通 " + BoxVpnService.nodeDelay + " ms");
                statusTv.setTextColor(ACCENT);
                if (diagTv != null) diagTv.setVisibility(View.GONE);
            } else if (BoxVpnService.nodeState == 3) {
                statusTv.setText("● 已启动但节点不通");
                statusTv.setTextColor(0xFFFF6B6B);
                if (diagTv != null) {
                    String err = BoxVpnService.nodeError;
                    diagTv.setText("节点验证失败" + (err != null && err.length() > 0 ? "（" + err + "）" : "")
                            + "：查链接是否失效、服务器/隧道是否在线。详情看「设置 → 核心日志」。");
                    diagTv.setTextColor(0xFFFFC857);
                    diagTv.setVisibility(View.VISIBLE);
                }
            } else {
                statusTv.setText("● 正在连接 · 验证节点中…");
                statusTv.setTextColor(TEXT);
                if (diagTv != null) diagTv.setVisibility(View.GONE);
            }
        } else {
            connectBtn.setText("⚡\n连接");
            connectBtn.setBackground(gradOval());
            connectBtn.setTextColor(0xFFFFFFFF);
            if (BoxVpnService.status != null && BoxVpnService.status.startsWith("启动失败")) {
                statusTv.setText(BoxVpnService.status);
                statusTv.setTextColor(0xFFFF6B6B);
                if (diagTv != null) {
                    diagTv.setText("核心没起来，详情看「设置 → 核心日志」。");
                    diagTv.setTextColor(0xFFFFC857);
                    diagTv.setVisibility(View.VISIBLE);
                }
            } else {
                statusTv.setText("● 未连接");
                statusTv.setTextColor(TEXT);
                if (diagTv != null) diagTv.setVisibility(View.GONE);
            }
        }
    }

    private Runnable pollRunnable;
    void startPolling() {
        if (polling) return;
        polling = true;
        pollRunnable = new Runnable() {
            @Override public void run() {
                if (!polling) return;
                updateStatusUi();
                if (BoxVpnService.running) pollTraffic();
                else {
                    speedTv.setText("本地代理 127.0.0.1:2080（SOCKS/HTTP）");
                    curUpSpeed = curDownSpeed = 0;
                    if (upSpeedTv != null) upSpeedTv.setText("0 B/s");
                    if (downSpeedTv != null) downSpeedTv.setText("0 B/s");
                    lastUp = lastDown = -1;
                }
                updateStatsUi();
                handler.postDelayed(this, 1500);
            }
        };
        handler.postDelayed(pollRunnable, 1500);
    }

    @Override protected void onPause() {
        super.onPause();
        polling = false;
        if (pollRunnable != null) handler.removeCallbacks(pollRunnable);
    }

    @Override protected void onResume() {
        super.onResume();
        updateStatusUi();
        startPolling();
    }

    @Override protected void onDestroy() {
        polling = false;
        // delayed callbacks from a dead instance must not toggle the VPN
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    void pollTraffic() {
        if (!pollInFlight.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:9090/connections").openConnection();
                    c.setConnectTimeout(1000);
                    c.setReadTimeout(1000);
                    String body = readAll(c.getInputStream());
                    JSONObject o = new JSONObject(body);
                    long up = o.optLong("uploadTotal");
                    long down = o.optLong("downloadTotal");
                    long now = System.currentTimeMillis();
                    totalUpBytes = up;
                    totalDownBytes = down;
                    if (lastUp >= 0 && now > lastTrafficAt) {
                        double sec = (now - lastTrafficAt) / 1000.0;
                        curUpSpeed = Math.max(0, (up - lastUp) / sec);
                        curDownSpeed = Math.max(0, (down - lastDown) / sec);
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (upSpeedTv != null) upSpeedTv.setText(fmtSpeed(curUpSpeed));
                                if (downSpeedTv != null) downSpeedTv.setText(fmtSpeed(curDownSpeed));
                                speedTv.setText("本地代理 127.0.0.1:2080（SOCKS/HTTP） · 总 ↑"
                                        + fmtBytes(totalUpBytes) + " ↓" + fmtBytes(totalDownBytes));
                                updateStatsUi();
                            }
                        });
                    }
                    lastUp = up; lastDown = down; lastTrafficAt = now;
                } catch (Exception ignored) {
                } finally { pollInFlight.set(false); }
            }
        }).start();
    }

    String fmtSpeed(double bps) {
        if (bps < 1024) return String.format("%.0f B/s", bps);
        if (bps < 1024 * 1024) return String.format("%.1f KB/s", bps / 1024);
        return String.format("%.2f MB/s", bps / 1024 / 1024);
    }

    String fmtBytes(long b) {
        if (b < 1024) return b + "B";
        if (b < 1024 * 1024) return String.format("%.1fKB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format("%.1fMB", b / 1024.0 / 1024);
        return String.format("%.2fGB", b / 1024.0 / 1024 / 1024);
    }

    static String readAll(InputStream in) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
        br.close();
        return sb.toString();
    }

    // ---------- import / subscriptions ----------
    /** Drop parsed nodes missing server/port instead of silently keeping broken ones. */
    List<JSONObject> validNodes(List<JSONObject> parsed) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject n : parsed) {
            String server = n.optString("server", "");
            int port = n.optInt("port", 0);
            boolean endpointNoServer = n.optBoolean("endpoint", false)
                    && (n.optString("type").equals("tailscale"));
            if ((server.length() > 0 || endpointNoServer) && (port > 0 && port <= 65535 || endpointNoServer)) {
                out.add(n);
            }
        }
        return out;
    }

    String joinNames(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(names.get(i));
        }
        return sb.toString();
    }

    void showImportSub() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(10), dp(20), dp(10));
        final EditText nameEt = new EditText(this);
        nameEt.setHint("名称（可空）");
        col.addView(nameEt);
        final EditText urlEt = new EditText(this);
        urlEt.setHint("订阅链接 https://…");
        col.addView(urlEt);
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (clip != null && clip.toString().trim().startsWith("http")) urlEt.setText(clip.toString().trim());
        }
        new AlertDialog.Builder(this)
                .setTitle("导入订阅")
                .setView(col)
                .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String url = urlEt.getText().toString().trim();
                        if (url.length() == 0) { toast("链接为空"); return; }
                        addSubscription(url, nameEt.getText().toString().trim());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showPasteImport() {
        final EditText et = new EditText(this);
        et.setHint("粘贴节点链接 / 订阅内容 / Clash YAML / sing-box JSON");
        et.setMinLines(5);
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (clip != null) et.setText(clip.toString());
        }
        LinearLayout col = new LinearLayout(this);
        col.setPadding(dp(20), dp(10), dp(20), dp(10));
        col.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("粘贴导入")
                .setView(col)
                .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String text = et.getText().toString();
                        List<JSONObject> parsed = validNodes(Parser.parseText(text));
                        if (parsed.isEmpty()) {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("没导入成功")
                                    .setMessage(Parser.diagnoseImport(text))
                                    .setPositiveButton("好", null)
                                    .show();
                            return;
                        }
                        // each successful paste import gets its own new group
                        String importGroup = newImportGroupName();
                        ensureGroup(importGroup);
                        for (JSONObject n : parsed) {
                            try {
                                n.put("sub", "");
                                n.put("group", importGroup);
                            } catch (Exception ignored) {}
                            nodes.put(n);
                        }
                        groupFilter = importGroup;
                        prefs.edit().putString("group_filter", groupFilter).apply();
                        saveData();
                        refreshList();
                        List<String> bad = Parser.unsupportedSchemes(text);
                        toast("导入 " + parsed.size() + " 个节点到新分组「" + importGroup + "」"
                                + (bad.isEmpty() ? "" : "，不支持的协议已忽略：" + joinNames(bad)));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void addSubscription(final String url, final String name) {
        toast("正在拉取订阅…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final JSONObject sub = new JSONObject();
                    sub.put("url", url);
                    sub.put("name", name.length() > 0 ? name : hostOf(url));
                    subs.put(sub);
                    boolean ok = fetchSub(sub);
                    handler.post(new Runnable() {
                        @Override public void run() {
                            saveData();
                            refreshList();
                            if (ok) {
                                toast("订阅导入成功，节点已归到「" + sub.optString("group", sub.optString("name")) + "」分组");
                            } else {
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("订阅拉取失败")
                                        .setMessage(sub.optString("error", "检查链接/网络"))
                                        .setPositiveButton("好", null)
                                        .show();
                            }
                        }
                    });
                } catch (Exception e) {
                    toast("导入失败: " + e.getMessage());
                }
            }
        }).start();
    }

    String hostOf(String url) {
        try { return new URL(url).getHost(); } catch (Exception e) { return "订阅"; }
    }

    /** Fetch one subscription, replace its nodes. Runs on background thread. */
    boolean fetchSub(JSONObject sub) {
        try {
            String url = sub.getString("url");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "xiu-fast/1.2 sing-box");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                sub.put("error", "订阅服务器返回 HTTP " + code + "，链接可能失效");
                return false;
            }
            String userinfo = c.getHeaderField("Subscription-Userinfo");
            String body = readAll(c.getInputStream());
            List<JSONObject> parsed = validNodes(Parser.parseText(body));
            if (parsed.isEmpty()) {
                sub.put("error", Parser.diagnoseImport(body));
                return false;
            }
            String subId = url;
            JSONArray kept = new JSONArray();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n != null && !subId.equals(n.optString("sub", ""))) kept.put(n);
            }
            String group = sub.optString("group", "");
            if (group.length() == 0) group = sub.optString("name", GROUP_NONE);
            if (group.length() == 0) group = GROUP_NONE;
            sub.put("group", group);
            ensureGroup(group);
            for (JSONObject n : parsed) {
                n.put("sub", subId);
                n.put("group", group);
                kept.put(n);
            }
            nodes = kept;
            sub.remove("error");
            sub.put("updated", System.currentTimeMillis());
            sub.put("count", parsed.size());
            if (userinfo != null) sub.put("userinfo", fmtUserinfo(userinfo));
            return true;
        } catch (Exception e) {
            try {
                sub.put("error", "拉取失败：" + (e.getMessage() != null ? e.getMessage() : e.toString()));
            } catch (Exception ignored) {}
            return false;
        }
    }

    String fmtUserinfo(String ui) {
        try {
            long up = 0, down = 0, total = 0, expire = 0;
            for (String part : ui.split(";")) {
                String[] kv = part.trim().split("=", 2);
                if (kv.length != 2) continue;
                long v = Long.parseLong(kv[1].trim());
                if (kv[0].trim().equals("upload")) up = v;
                else if (kv[0].trim().equals("download")) down = v;
                else if (kv[0].trim().equals("total")) total = v;
                else if (kv[0].trim().equals("expire")) expire = v;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(fmtBytes(up + down));
            if (total > 0) sb.append("/").append(fmtBytes(total));
            if (expire > 0) {
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("MM-dd");
                sb.append(" 到期").append(sdf.format(new java.util.Date(expire * 1000)));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    void updateAllSubs(final boolean notify) {
        if (subs.length() == 0) { if (notify) toast("没有订阅"); return; }
        if (!subUpdating.compareAndSet(false, true)) {
            if (notify) toast("订阅更新进行中");
            return;
        }
        // remember selected node identity; fetchSub rebuilds the array
        // and the old index would silently point at another node
        JSONObject selBefore = currentSelectedNode();
        final String selKey = selBefore == null ? "" : selBefore.optString("name")
                + "|" + selBefore.optString("server") + "|" + selBefore.optInt("port");
        if (notify) toast("正在更新订阅…");
        new Thread(new Runnable() {
            @Override public void run() {
                int ok = 0;
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject s = subs.optJSONObject(i);
                    if (s != null && fetchSub(s)) ok++;
                }
                final int okCount = ok;
                handler.post(new Runnable() {
                    @Override public void run() {
                        subUpdating.set(false);
                        if (selKey.length() > 0) {
                            for (int i = 0; i < nodes.length(); i++) {
                                JSONObject n = nodes.optJSONObject(i);
                                if (n != null && selKey.equals(n.optString("name") + "|"
                                        + n.optString("server") + "|" + n.optInt("port"))) {
                                    prefs.edit().putInt("selected", i)
                                            .putString("selected_name", n.optString("name")).apply();
                                    break;
                                }
                            }
                        }
                        saveData();
                        refreshList();
                        if (notify) {
                            StringBuilder err = new StringBuilder();
                            for (int i = 0; i < subs.length(); i++) {
                                JSONObject s2 = subs.optJSONObject(i);
                                if (s2 != null && s2.optString("error", "").length() > 0) {
                                    if (err.length() > 0) err.append("\n");
                                    err.append(s2.optString("name")).append("：").append(s2.optString("error"));
                                }
                            }
                            if (err.length() > 0 && !isFinishing() && !isDestroyed()) {
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("更新完成 " + okCount + "/" + subs.length())
                                        .setMessage(err.toString())
                                        .setPositiveButton("好", null)
                                        .show();
                            } else {
                                toast("更新完成 " + okCount + "/" + subs.length());
                            }
                        }
                    }
                });
            }
        }).start();
    }

    void maybeAutoUpdateSubs() {
        long intervalH = prefs.getInt("sub_interval_h", 12);
        if (intervalH <= 0) return;
        for (int i = 0; i < subs.length(); i++) {
            JSONObject s = subs.optJSONObject(i);
            if (s != null && System.currentTimeMillis() - s.optLong("updated", 0) > intervalH * 3600 * 1000L) {
                updateAllSubs(false);
                return;
            }
        }
    }

    void showSubManager() {
        if (subs.length() == 0) { toast("没有订阅"); return; }
        final String[] items = new String[subs.length()];
        for (int i = 0; i < subs.length(); i++) {
            JSONObject s = subs.optJSONObject(i);
            items[i] = s.optString("name") + "（" + s.optInt("count", 0) + " 节点）\n" + s.optString("url");
        }
        new AlertDialog.Builder(this)
                .setTitle("订阅管理（点按删除）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, final int which) {
                        final JSONObject s = subs.optJSONObject(which);
                        if (s == null) return;
                        final String url = s.optString("url");
                        int count = 0;
                        for (int i = 0; i < nodes.length(); i++) {
                            JSONObject n = nodes.optJSONObject(i);
                            if (n != null && url.equals(n.optString("sub", ""))) count++;
                        }
                        final int nodeCount = count;
                        JSONObject sel = currentSelectedNode();
                        final boolean selInSub = sel != null && url.equals(sel.optString("sub", ""));
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("删除订阅「" + s.optString("name") + "」？")
                                .setMessage("将同时删除它的 " + nodeCount + " 个节点，不可恢复。"
                                        + (selInSub ? "\n当前选中节点来自这个订阅，删除后将断开连接并改选剩余第一个节点。" : ""))
                                .setPositiveButton("删除订阅和节点", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface dd, int w) {
                                        JSONObject prevSelected = currentSelectedNode();
                                        JSONArray keptSubs = new JSONArray();
                                        for (int i = 0; i < subs.length(); i++) if (i != which) keptSubs.put(subs.optJSONObject(i));
                                        subs = keptSubs;
                                        JSONArray kept = new JSONArray();
                                        for (int i = 0; i < nodes.length(); i++) {
                                            JSONObject n = nodes.optJSONObject(i);
                                            if (n != null && !url.equals(n.optString("sub", ""))) kept.put(n);
                                        }
                                        nodes = kept;
                                        boolean selDied = fixSelectedAfterRemoval(prevSelected);
                                        saveData();
                                        refreshList();
                                        toast("已删除订阅及其 " + nodeCount + " 个节点"
                                                + (selDied ? "，已断开连接" : ""));
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    // ---------- latency ----------
    int tcpLatency(String host, int port) {
        long t0 = System.currentTimeMillis();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 3000);
            s.close();
            return (int) (System.currentTimeMillis() - t0);
        } catch (Exception e) {
            return -2;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    void testOneLatency(final JSONObject n) {
        List<JSONObject> one = new ArrayList<>();
        one.add(n);
        testNodesReal(one, "真实测速中（经节点请求 generate_204）…");
    }

    void testAllLatency() {
        if (nodes.length() == 0) { toast("没有节点"); return; }
        final List<JSONObject> all = new ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n != null) all.add(n);
        }
        testNodesReal(all, "真实测速中（" + all.size() + " 个节点，经节点请求 generate_204）…");
    }

    /**
     * Real latency for any set of nodes, connected or not: spin a temporary
     * sing-box core (own ports 12081/19091, no TUN) holding every node as an
     * outbound, then clash_api delay each tag. If the temp core cannot start
     * (e.g. one broken node config), fall back to TCP connect timing and
     * label it TCP so it is never passed off as node latency.
     */
    private volatile String testSavedHelpers;
    private final java.util.concurrent.atomic.AtomicBoolean testing =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    void testNodesReal(final List<JSONObject> targets, String startMsg) {
        if (targets.isEmpty()) return;
        // speed test shares helpers.json/helper processes with the VPN;
        // running both killed the live helper -> "auto disconnect"
        if (BoxVpnService.connState != 0) { toast("连接中不能测速，先断开再测"); return; }
        if (!testing.compareAndSet(false, true)) { toast("测速进行中，等它跑完"); return; }
        toast(startMsg);
        new Thread(new Runnable() {
            @Override public void run() {
                String failReason = null;
                CommandServer testServer = null;
                try {
                    CoreConfig.ensureAssets(MainActivity.this);
                    // helpers for any cold-protocol targets must be up first
                    JSONArray helperSpecs = new JSONArray();
                    java.util.Set<String> helperSeen = new java.util.HashSet<>();
                    for (JSONObject t : targets) {
                        CoreConfig.collectHelpers(t, helperSpecs, helperSeen);
                        if ("urltest".equals(t.optString("type"))) {
                            for (JSONObject cand : CoreConfig.autoCandidates(MainActivity.this, t)) {
                                CoreConfig.collectHelpers(cand, helperSpecs, helperSeen);
                            }
                        }
                    }
                    File hf = new File(getFilesDir(), "helpers.json");
                    final String savedHelpers = hf.exists()
                            ? BoxVpnService.readFile(hf) : null;
                    java.io.FileOutputStream hfos = new java.io.FileOutputStream(hf);
                    hfos.write(helperSpecs.toString().getBytes("UTF-8"));
                    hfos.close();
                    testSavedHelpers = savedHelpers;
                    if (helperSpecs.length() > 0) HelperManager.startForConfig(MainActivity.this, "");
                    JSONObject cfg = buildTestConfig(targets);
                    LibboxPlatform.ensureSetup(MainActivity.this);
                    Libbox.checkConfig(cfg.toString());
                    LibboxPlatform platform = new LibboxPlatform(MainActivity.this, null,
                            new LibboxPlatform.Host() {
                                @Override public void onServiceStopRequested() {}
                                @Override public void onServiceReloadRequested() {}
                                @Override public void log(String line) { appendTestLog(line); }
                            });
                    testServer = Libbox.newCommandServer(platform, platform);
                    // do not call start(): that would claim the main command socket.
                    // startOrReloadService alone runs the test instance.
                    OverrideOptions override = new OverrideOptions();
                    override.setAutoRedirect(false);
                    override.setIncludePackage(LibboxPlatform.stringIterator(new ArrayList<String>()));
                    override.setExcludePackage(LibboxPlatform.stringIterator(new ArrayList<String>()));
                    testServer.startOrReloadService(cfg.toString(), override);
                    boolean apiUp = false;
                    for (int i = 0; i < 40; i++) {
                        try {
                            HttpURLConnection c = (HttpURLConnection) new URL(
                                    "http://127.0.0.1:19091/proxies").openConnection();
                            c.setConnectTimeout(500);
                            c.setReadTimeout(500);
                            if (c.getResponseCode() == 200) { apiUp = true; break; }
                        } catch (Exception ignored) {}
                        Thread.sleep(200);
                    }
                    if (!apiUp) throw new Exception("临时测速核心没起来");
                    ExecutorService pool = Executors.newFixedThreadPool(8);
                    final java.util.concurrent.CountDownLatch latch =
                            new java.util.concurrent.CountDownLatch(targets.size());
                    for (int i = 0; i < targets.size(); i++) {
                        final int idx = i;
                        final JSONObject n = targets.get(i);
                        pool.execute(new Runnable() {
                            @Override public void run() {
                                int lat;
                                try {
                                    lat = BoxVpnService.clashDelay("n" + idx, 19091, 5000);
                                } catch (Exception e) {
                                    lat = -2;
                                }
                                try {
                                    n.put("latency", lat);
                                    n.put("latency_kind", "real");
                                } catch (Exception ignored) {}
                                latch.countDown();
                            }
                        });
                    }
                    latch.await(120, java.util.concurrent.TimeUnit.SECONDS);
                    pool.shutdownNow();
                } catch (Exception e) {
                    failReason = e.getMessage() != null ? e.getMessage() : e.toString();
                } finally {
                    if (testServer != null) {
                        try { testServer.closeService(); } catch (Exception ignored) {}
                        try { testServer.close(); } catch (Exception ignored) {}
                    }
                    if (!BoxVpnService.running) HelperManager.stopAll();
                    // restore the VPN's helpers.json the test overwrote
                    try {
                        File hf = new File(getFilesDir(), "helpers.json");
                        if (testSavedHelpers != null) {
                            java.io.FileOutputStream fos = new java.io.FileOutputStream(hf);
                            fos.write(testSavedHelpers.getBytes("UTF-8"));
                            fos.close();
                        }
                    } catch (Exception ignored) {}
                    testing.set(false);
                }
                if (failReason != null) {
                    // honest fallback: TCP connect timing, labelled TCP in the list
                    ExecutorService pool = Executors.newFixedThreadPool(16);
                    final java.util.concurrent.CountDownLatch latch =
                            new java.util.concurrent.CountDownLatch(targets.size());
                    for (final JSONObject n : targets) {
                        pool.execute(new Runnable() {
                            @Override public void run() {
                                int lat = ("urltest".equals(n.optString("type"))
                                        || "chain".equals(n.optString("type")))
                                        ? -2 : tcpLatency(n.optString("server"), n.optInt("port"));
                                try {
                                    n.put("latency", lat);
                                    n.put("latency_kind", "tcp");
                                } catch (Exception ignored) {}
                                latch.countDown();
                            }
                        });
                    }
                    try { latch.await(60, java.util.concurrent.TimeUnit.SECONDS); }
                    catch (Exception ignored) {}
                    pool.shutdownNow();
                }
                final String fr = failReason;
                handler.post(new Runnable() {
                    @Override public void run() {
                        saveData();
                        refreshList();
                        int ok = 0;
                        for (JSONObject n : targets) if (n.optInt("latency", -1) >= 0) ok++;
                        if (fr != null) {
                            toast("真实测速没跑起来（" + fr + "），已降级 TCP 测速，列表里标 TCP 的只是端口连通延迟");
                        } else {
                            toast("真实测速完成：" + ok + "/" + targets.size() + " 个节点通");
                        }
                    }
                });
            }
        }).start();
    }

    void appendTestLog(String line) {
        try {
            java.io.FileWriter fw = new java.io.FileWriter(new File(getFilesDir(), "app.log"), true);
            fw.write("test-core " + BoxVpnService.stripAnsi(line) + "\n");
            fw.close();
        } catch (Exception ignored) {}
    }

    JSONObject buildTestConfig(List<JSONObject> targets) throws Exception {
        JSONObject root = new JSONObject();
        JSONObject log = new JSONObject();
        log.put("level", "warn");
        log.put("timestamp", true);
        log.put("output", new File(getFilesDir(), "test-core.log").getAbsolutePath());
        root.put("log", log);
        JSONObject dns = new JSONObject();
        JSONArray servers = new JSONArray();
        servers.put(CoreConfig.dnsServer(prefs, "local", "dns_local", "223.5.5.5", false));
        servers.put(CoreConfig.nodeDnsServer());
        JSONObject system = new JSONObject();
        system.put("type", "local");
        system.put("tag", "system");
        servers.put(system);
        dns.put("servers", servers);
        dns.put("final", "local");
        dns.put("strategy", "ipv4_only");
        root.put("dns", dns);
        JSONArray inbounds = new JSONArray();
        JSONObject mixed = new JSONObject();
        mixed.put("type", "mixed");
        mixed.put("tag", "mixed-in");
        mixed.put("listen", "127.0.0.1");
        mixed.put("listen_port", 12081);
        inbounds.put(mixed);
        root.put("inbounds", inbounds);
        JSONArray outbounds = new JSONArray();
        JSONArray endpoints = new JSONArray();
        for (int i = 0; i < targets.size(); i++) {
            JSONObject node = targets.get(i);
            if ("urltest".equals(node.optString("type"))) {
                java.util.List<JSONObject> candidates = CoreConfig.autoCandidates(this, node);
                JSONArray tags = new JSONArray();
                for (int j = 0; j < candidates.size(); j++) {
                    String tag = "n" + i + "-auto-" + j;
                    if (CoreConfig.addNode(outbounds, null, candidates.get(j), tag)) tags.put(tag);
                }
                JSONObject group = new JSONObject();
                group.put("type", "urltest");
                group.put("tag", "n" + i);
                group.put("outbounds", tags);
                group.put("url", "https://www.gstatic.com/generate_204");
                group.put("interval", "3m");
                group.put("tolerance", Math.max(0, node.optInt("auto_tolerance", 50)));
                outbounds.put(group);
            } else {
                CoreConfig.addNode(outbounds, endpoints, node, "n" + i);
            }
        }
        JSONObject direct = new JSONObject();
        direct.put("type", "direct");
        direct.put("tag", "direct");
        outbounds.put(direct);
        JSONObject block = new JSONObject();
        block.put("type", "block");
        block.put("tag", "block");
        outbounds.put(block);
        root.put("outbounds", outbounds);
        if (endpoints.length() > 0) root.put("endpoints", endpoints);
        JSONObject route = new JSONObject();
        route.put("final", "direct");
        route.put("auto_detect_interface", true);
        route.put("default_domain_resolver", CoreConfig.defaultDomainResolver());
        root.put("route", route);
        JSONObject exp = new JSONObject();
        JSONObject clash = new JSONObject();
        clash.put("external_controller", "127.0.0.1:19091");
        exp.put("clash_api", clash);
        root.put("experimental", exp);
        return root;
    }

    void sortByLatency() {
        List<JSONObject> all = new ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) all.add(nodes.optJSONObject(i));
        JSONObject selNode = nodes.length() > 0 ? nodes.optJSONObject(selectedIndex()) : null;
        Collections.sort(all, new Comparator<JSONObject>() {
            @Override public int compare(JSONObject a, JSONObject b) {
                int la = a.optInt("latency", -1), lb = b.optInt("latency", -1);
                if (la < 0) la = 99999;
                if (lb < 0) lb = 99999;
                return la - lb;
            }
        });
        JSONArray sorted = new JSONArray();
        int newSel = 0;
        for (int i = 0; i < all.size(); i++) {
            sorted.put(all.get(i));
            if (all.get(i) == selNode) newSel = i;
        }
        nodes = sorted;
        prefs.edit().putInt("selected", newSel).apply();
        saveData();
        refreshList();
    }

    void checkExitIp() {
        toast("查询中…");
        new Thread(new Runnable() {
            @Override public void run() {
                String result;
                try {
                    Proxy proxy = BoxVpnService.running
                            ? new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", 2080))
                            : Proxy.NO_PROXY;
                    HttpURLConnection c = (HttpURLConnection) new URL("https://api.ipify.org?format=json").openConnection(proxy);
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    String body = readAll(c.getInputStream());
                    result = new JSONObject(body).optString("ip", body);
                } catch (Exception e) {
                    result = "查询失败: " + e.getMessage();
                }
                final String r = result;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(BoxVpnService.running ? "出口 IP（经代理）" : "出口 IP（直连）")
                                .setMessage(r)
                                .setPositiveButton("好", null)
                                .show();
                    }
                });
            }
        }).start();
    }

    // ---------- menu / settings / logs ----------
    void showSettings() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(10), dp(20), dp(10));
        final CheckBox ads = new CheckBox(this);
        ads.setText("拦截广告域名（geosite 规则）");
        ads.setChecked(prefs.getBoolean("block_ads", false));
        col.addView(ads);
        final CheckBox lan = new CheckBox(this);
        lan.setText("允许局域网设备用本机代理（0.0.0.0:2080）");
        lan.setChecked(prefs.getBoolean("allow_lan", false));
        col.addView(lan);
        final CheckBox boot = new CheckBox(this);
        boot.setText("开机自动连接");
        boot.setChecked(prefs.getBoolean("boot_start", false));
        col.addView(boot);
        TextView intervalLabel = tv("订阅自动更新间隔（小时，0=关）", 13, SUB, false);
        col.addView(intervalLabel);
        final EditText intervalEt = new EditText(this);
        intervalEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        intervalEt.setText(String.valueOf(prefs.getInt("sub_interval_h", 12)));
        col.addView(intervalEt);
        new AlertDialog.Builder(this)
                .setTitle("设置")
                .setView(col)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        int interval = 12;
                        try { interval = Integer.parseInt(intervalEt.getText().toString()); } catch (Exception ignored) {}
                        prefs.edit()
                                .putBoolean("block_ads", ads.isChecked())
                                .putBoolean("allow_lan", lan.isChecked())
                                .putBoolean("boot_start", boot.isChecked())
                                .putInt("sub_interval_h", interval)
                                .apply();
                        toast("已保存" + (BoxVpnService.running ? "，重连生效" : ""));
                        if (BoxVpnService.running) restartVpn();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showBypassApps() {
        toast("加载应用列表…");
        new Thread(new Runnable() {
            @Override public void run() {
                PackageManager pm = getPackageManager();
                List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                final List<ApplicationInfo> userApps = new ArrayList<>();
                for (ApplicationInfo a : apps) {
                    if ((a.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                            && !a.packageName.equals(getPackageName())) userApps.add(a);
                }
                Collections.sort(userApps, new Comparator<ApplicationInfo>() {
                    @Override public int compare(ApplicationInfo a, ApplicationInfo b) {
                        return pm.getApplicationLabel(a).toString().compareTo(pm.getApplicationLabel(b).toString());
                    }
                });
                final String[] labels = new String[userApps.size()];
                final boolean[] checked = new boolean[userApps.size()];
                String bypass = prefs.getString("bypass_apps", "");
                java.util.Set<String> set = new java.util.HashSet<>();
                if (bypass != null && bypass.length() > 0) Collections.addAll(set, bypass.split(","));
                for (int i = 0; i < userApps.size(); i++) {
                    labels[i] = pm.getApplicationLabel(userApps.get(i)).toString();
                    checked[i] = set.contains(userApps.get(i).packageName);
                }
                handler.post(new Runnable() {
                    @Override public void run() { showBypassDialog(userApps, labels, checked); }
                });
            }
        }).start();
    }

    /** Per-app bypass picker: search + 全选/反选/清空 on top (select-all
     *  applies to the current search results), same bypass_apps storage. */
    void showBypassDialog(final List<ApplicationInfo> userApps, final String[] labels,
                          final boolean[] checked) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(4));
        final EditText search = new EditText(this);
        search.setHint("搜索应用");
        search.setSingleLine(true);
        box.addView(search);
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        final Button selectAll = new Button(this);
        selectAll.setText("全选");
        final Button invert = new Button(this);
        invert.setText("反选");
        final Button clear = new Button(this);
        clear.setText("清空");
        final TextView countTv = tv("", 12, SUB, false);
        btnRow.addView(selectAll, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRow.addView(invert, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRow.addView(clear, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(btnRow);
        box.addView(countTv);
        final ListView list = new ListView(this);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        final java.util.List<Integer> visible = new ArrayList<>();
        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return visible.size(); }
            @Override public Object getItem(int pos) { return visible.get(pos); }
            @Override public long getItemId(int pos) { return visible.get(pos); }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                int idx = visible.get(pos);
                CheckBox cb = convert instanceof CheckBox ? (CheckBox) convert : new CheckBox(MainActivity.this);
                cb.setText(labels[idx] + "\n" + userApps.get(idx).packageName);
                cb.setTextColor(TEXT);
                cb.setChecked(checked[idx]);
                cb.setPadding(dp(8), dp(8), dp(8), dp(8));
                return cb;
            }
        };
        list.setAdapter(adapter);
        final Runnable[] refresh = new Runnable[1];
        refresh[0] = new Runnable() {
            @Override public void run() {
                String q = search.getText().toString().trim().toLowerCase();
                visible.clear();
                for (int i = 0; i < userApps.size(); i++) {
                    if (q.length() == 0
                            || labels[i].toLowerCase().contains(q)
                            || userApps.get(i).packageName.toLowerCase().contains(q)) {
                        visible.add(i);
                    }
                }
                int n = 0;
                for (boolean c : checked) if (c) n++;
                countTv.setText("已选 " + n + " / " + userApps.size()
                        + (visible.size() != userApps.size() ? "（当前显示 " + visible.size() + "）" : ""));
                boolean allVisibleChecked = !visible.isEmpty();
                for (int idx : visible) if (!checked[idx]) { allVisibleChecked = false; break; }
                selectAll.setText(allVisibleChecked ? "取消全选" : "全选");
                adapter.notifyDataSetChanged();
            }
        };
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                int idx = visible.get(pos);
                checked[idx] = !checked[idx];
                refresh[0].run();
            }
        });
        selectAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean allChecked = !visible.isEmpty();
                for (int idx : visible) if (!checked[idx]) { allChecked = false; break; }
                for (int idx : visible) checked[idx] = !allChecked;
                refresh[0].run();
            }
        });
        invert.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int idx : visible) checked[idx] = !checked[idx];
                refresh[0].run();
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int i = 0; i < checked.length; i++) checked[i] = false;
                refresh[0].run();
            }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { refresh[0].run(); }
            @Override public void afterTextChanged(Editable e) {}
        });
        box.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(380)));
        refresh[0].run();
        new AlertDialog.Builder(this)
                .setTitle("勾选的应用不走代理（直连）")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < userApps.size(); i++) {
                            if (checked[i]) {
                                if (sb.length() > 0) sb.append(",");
                                sb.append(userApps.get(i).packageName);
                            }
                        }
                        prefs.edit().putString("bypass_apps", sb.toString()).apply();
                        toast("已保存" + (BoxVpnService.running ? "，重连生效" : ""));
                        if (BoxVpnService.running) restartVpn();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showLogs() {
        String text = "暂无日志";
        try {
            StringBuilder sb = new StringBuilder();
            File f = new File(getFilesDir(), "core.log");
            if (f.exists()) sb.append(readAll(new FileInputStream(f)));
            File appLog = new File(getFilesDir(), "app.log");
            if (appLog.exists()) sb.append("\n--- app ---\n").append(readAll(new FileInputStream(appLog)));
            if (sb.length() > 0) {
                String all = sb.toString();
                if (all.length() > 30000) all = all.substring(all.length() - 30000);
                text = BoxVpnService.stripAnsi(all);
            }
        } catch (Exception ignored) {}
        TextView tv = tv(text, 11, TEXT, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(16), dp(10), dp(16), dp(10));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(dp(12), dp(8), dp(12), dp(4));
        Button exportBtn = new Button(this);
        exportBtn.setText("导出日志");
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportLogShare(); }
        });
        Button saveBtn = new Button(this);
        saveBtn.setText("保存到手机");
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportLogSave(); }
        });
        btnRow.addView(exportBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRow.addView(saveBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(btnRow);
        box.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        new AlertDialog.Builder(this)
                .setTitle("核心日志")
                .setView(box)
                .setPositiveButton("关闭", null)
                .setNeutralButton("清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        new File(getFilesDir(), "core.log").delete();
                        new File(getFilesDir(), "app.log").delete();
                    }
                })
                .show();
    }

    // ---------- log export (v1.4.1) ----------
    static final int REQ_SAVE_LOG = 4101;
    private File pendingLogFile;

    /** Redact credentials before export: links, UUIDs, key/password fields. */
    static String redactLog(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?i)(vless|vmess|trojan|ss|ssr|hysteria2?|tuic|anytls|naive|shadowtls|snell|juicity|mierus?)://[^\\s\"']+",
                "$1://[已脱敏]");
        s = s.replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
                "[UUID已脱敏]");
        s = s.replaceAll("(?i)\"(password|passwd|uuid|token|secret|api[_-]?key|private[_-]?key|psk|auth)\"\\s*:\\s*\"[^\"]*\"",
                "\"$1\":\"[已脱敏]\"");
        s = s.replaceAll("(?i)(password|passwd|token|secret|api[_-]?key|authorization)\\s*[:=]\\s*(bearer\\s+)?[^\\s,;\"']+",
                "$1=[已脱敏]");
        return s;
    }

    /** Full log file (not the truncated dialog view) + diagnosis header. */
    File buildExportLogFile() throws Exception {
        String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
        File dir = new File(getCacheDir(), "logs");
        dir.mkdirs();
        File out = new File(dir, "xiu-fast-log-" + ts + ".log");
        StringBuilder sb = new StringBuilder();
        sb.append("xiu fast 日志导出\n");
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            sb.append("版本: ").append(pi.versionName)
                    .append(" (versionCode ").append(pi.versionCode).append(")\n");
        } catch (Exception e) {
            sb.append("版本: unknown\n");
        }
        sb.append("导出时间: ").append(new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())).append('\n');
        sb.append("模式: ").append(prefs.getString("mode", "rule")).append('\n');
        JSONObject sel = nodes.length() > 0 ? nodes.optJSONObject(selectedIndex()) : null;
        if (sel != null) {
            sb.append("选中节点: ").append(sel.optString("name"))
                    .append(" (协议 ").append(sel.optString("type")).append(")\n");
        }
        sb.append("连接状态: ").append(BoxVpnService.status)
                .append(" / nodeState=").append(BoxVpnService.nodeState)
                .append(" delay=").append(BoxVpnService.nodeDelay).append("ms\n");
        if (BoxVpnService.nodeError.length() > 0) {
            sb.append("节点诊断错误: ").append(BoxVpnService.nodeError).append('\n');
        }
        sb.append("说明: 已脱敏（节点链接/UUID/密码/Key 不导出）\n\n");
        File core = new File(getFilesDir(), "core.log");
        sb.append("===== core.log =====\n");
        if (core.exists()) sb.append(readAll(new FileInputStream(core)));
        File app = new File(getFilesDir(), "app.log");
        sb.append("\n===== app.log =====\n");
        if (app.exists()) sb.append(readAll(new FileInputStream(app)));
        String content = redactLog(BoxVpnService.stripAnsi(sb.toString()));
        java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
        fos.write(content.getBytes("UTF-8"));
        fos.close();
        return out;
    }

    void exportLogShare() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final File f = buildExportLogFile();
                    handler.post(new Runnable() {
                        @Override public void run() {
                            Uri uri = Uri.parse("content://com.shenling.xiufast.logprovider/"
                                    + Uri.encode(f.getName()));
                            Intent send = new Intent(Intent.ACTION_SEND);
                            send.setType("text/plain");
                            send.putExtra(Intent.EXTRA_STREAM, uri);
                            send.putExtra(Intent.EXTRA_SUBJECT, f.getName());
                            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(send, "导出日志"));
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override public void run() { toast("导出失败: " + e.getMessage()); }
                    });
                }
            }
        }).start();
    }

    void exportLogSave() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    pendingLogFile = buildExportLogFile();
                    handler.post(new Runnable() {
                        @Override public void run() {
                            Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                            create.addCategory(Intent.CATEGORY_OPENABLE);
                            create.setType("text/plain");
                            create.putExtra(Intent.EXTRA_TITLE, pendingLogFile.getName());
                            startActivityForResult(create, REQ_SAVE_LOG);
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override public void run() { toast("导出失败: " + e.getMessage()); }
                    });
                }
            }
        }).start();
    }

    void onSaveLogResult(int resultCode, Intent data) {
        if (resultCode == RESULT_OK && data != null
                && data.getData() != null && pendingLogFile != null) {
            final Uri uri = data.getData();
            final File src = pendingLogFile;
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        InputStream in = new FileInputStream(src);
                        java.io.OutputStream out = getContentResolver().openOutputStream(uri);
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        in.close();
                        out.close();
                        handler.post(new Runnable() {
                            @Override public void run() { toast("日志已保存"); }
                        });
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() { toast("保存失败: " + e.getMessage()); }
                        });
                    }
                }
            }).start();
        }
    }

    void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("xiu fast " + appVersion())
                .setMessage("自写客户端，核心用官方开源 sing-box 1.14.11 libbox（GPLv3，源码构建嵌入），TUN 走安卓 VpnService。\n\n"
                        + "支持协议：VLESS / VMess / Trojan / Shadowsocks / Hysteria2 / TUIC / AnyTLS / SOCKS / HTTP / Naive / ShadowTLS / Snell / SSH / WireGuard / OpenConnect / OpenVPN / Tailscale\n"
                        + "连接后会真实验证节点通不通，测速是经节点的真实延迟（标 TCP 的只是端口连通）。\n"
                        + "分组管理、自动最快、链式代理、手动/JSON 编辑节点、自定义配置/规则/DNS、多国分流模板、WebDAV 备份、桌面小部件、网页仪表盘都在「设置」页里。\n"
                        + "订阅格式：分享链接、Base64、Clash YAML、sing-box JSON\n"
                        + "分流：绕过中国/俄罗斯/伊朗（内置规则集）、全局、直连可切换。\n\n"
                        + "本地代理：127.0.0.1:2080（SOCKS5 + HTTP 混合端口）\n"
                        + "仅供学习与合法用途，节点与订阅请自备。")
                .setPositiveButton("好", null)
                .show();
    }
}
