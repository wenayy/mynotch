package com.vinay.mynotch.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.json.JSONObject;

/** The app: Home, Files and Settings, with inner pages on top. */
public final class MainActivity extends Activity {
    static final String SENT = "com.vinay.mynotch.phone.SENT_LIST", RECEIVED = "com.vinay.mynotch.phone.RECEIVED_LIST";
    private static final int PICK = 40;

    Ui ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Deque<Page> stack = new ArrayDeque<>();
    private Page page;
    private ScrollView scroll;
    private FrameLayout holder;
    private LinearLayout nav;
    private int tab, files;
    private boolean paired, front;
    private String caps = "";
    private int top, bottom;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        if (b != null) { tab = b.getInt("tab"); files = b.getInt("files"); }
        build();
        if (b == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) handle(getIntent());
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putInt("tab", tab); b.putInt("files", files); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handle(i); }
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); restyle(); }
    @Override protected void onResume() { super.onResume(); front = true; NoteService.revive(this); if (page != null) page.shown(); checkCaps(); tick(); }
    @Override protected void onPause() { front = false; main.removeCallbacksAndMessages(null); if (page != null) page.hidden(); super.onPause(); }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (!stack.isEmpty()) back();
        else if (paired && tab != 0) tab(0);
        else super.onBackPressed();
    }

    // MARK: Frame

    private void build() {
        ui = new Ui(this);
        paired = Pairing.load(this) != null;
        Window w = getWindow();
        w.getDecorView().setBackgroundColor(ui.bg);
        if (Build.VERSION.SDK_INT >= 30) {
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            w.getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : light, light);
        } else if (!ui.dark) w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (Build.VERSION.SDK_INT < 35) { w.setStatusBarColor(ui.bg); w.setNavigationBarColor(ui.bg); }
        if (Build.VERSION.SDK_INT >= 29) w.setNavigationBarContrastEnforced(false);

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.bg);
        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        holder = new FrameLayout(this);
        scroll.addView(holder, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        nav = ui.row();
        nav.setBackgroundColor(ui.bg);
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        root.setOnApplyWindowInsetsListener((v, i) -> {
            int keys = Build.VERSION.SDK_INT >= 30 ? i.getInsets(WindowInsets.Type.ime()).bottom : 0;
            top = i.getSystemWindowInsetTop();
            bottom = Math.max(keys, i.getSystemWindowInsetBottom());
            root.setPadding(i.getSystemWindowInsetLeft(), 0, i.getSystemWindowInsetRight(), 0);
            Ui.show(nav, paired && keys == 0);          // typing needs the room more
            pad();
            return i;
        });
        setContentView(root);
        root.requestApplyInsets();
        open(stack.isEmpty() ? null : stack.peek());
    }

    private void pad() {
        boolean bar = nav.getVisibility() == View.VISIBLE;
        // On a tablet or unfolded screen, keep lines readable instead of stretching them.
        int width = getResources().getDisplayMetrics().widthPixels, side = Math.max(ui.dp(16), (width - ui.dp(600)) / 2);
        scroll.setPadding(side, top + ui.dp(12), side, (bar ? 0 : bottom) + ui.dp(24));
        nav.setPadding(side, ui.dp(6), side, bottom + ui.dp(6));
    }

    private void drawNav() {
        nav.removeAllViews();
        int[] icons = {R.drawable.i_home, R.drawable.i_files, R.drawable.i_controls};
        String[] names = {"Home", "Files", "Settings"};
        for (int i = 0; i < 3; i++) {
            int n = i;
            boolean on = tab == i;
            LinearLayout t = ui.column();
            t.setGravity(Gravity.CENTER);
            t.setMinimumHeight(ui.dp(56));
            FrameLayout pill = new FrameLayout(this);
            if (on) pill.setBackground(ui.round((ui.accent & 0xFFFFFF) | (ui.dark ? 0x33000000 : 0x2E000000), 16));
            ImageView ic = ui.icon(icons[i], on ? ui.tint : ui.muted, 23);
            pill.addView(ic, new FrameLayout.LayoutParams(ui.dp(23), ui.dp(23), Gravity.CENTER));
            t.addView(pill, ui.size(58, 31));
            TextView label = ui.text(names[i], 12, on ? ui.text : ui.muted, true);
            t.addView(label, ui.size(-2, -2));
            ((LinearLayout.LayoutParams) label.getLayoutParams()).topMargin = ui.dp(4);
            t.setBackground(ui.press(0, 20));
            t.setSelected(on);
            ui.action(t, () -> { if (tab != n || !stack.isEmpty()) tab(n); else scroll.smoothScrollTo(0, 0); });
            nav.addView(t, ui.fill());
        }
    }

    /** Null shows the current tab. */
    private void open(Page inner) {
        if (page != null) page.hidden();
        page = inner != null ? inner : !paired ? new Connect(this) : tab == 1 ? new Files(this, files) : tab == 2 ? new Controls(this) : new Home(this);
        holder.removeAllViews();
        if (page.body.getParent() != null) ((FrameLayout) page.body.getParent()).removeView(page.body);
        holder.addView(page.body, new FrameLayout.LayoutParams(-1, -2));
        Ui.show(nav, paired);
        drawNav();
        pad();
        scroll.scrollTo(0, 0);
        page.shown();
        page.refresh();
        page.body.setAlpha(0);
        page.body.animate().alpha(1).setDuration(140).start();
    }

    void tab(int n) { stack.clear(); tab = n; if (n != 1) files = 0; open(null); }
    void push(Page p) { stack.push(p); open(p); }
    void back() { stack.pop(); open(stack.peek()); }
    void restyle() { int y = scroll.getScrollY(); stack.clear(); page = null; build(); scroll.post(() -> scroll.scrollTo(0, y)); }
    int dialog() { return ui.dark ? R.style.AskDark : R.style.AskLight; }

    String version() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return ""; } }

    private void tick() {
        main.removeCallbacksAndMessages(null);
        if (!front) return;
        if (paired != (Pairing.load(this) != null)) { stack.clear(); tab = 0; page = null; build(); }
        page.refresh();
        main.postDelayed(this::tick, 300);
    }

    /** Tell the Mac when texting or contacts were just allowed. */
    private void checkCaps() {
        String now = "" + Sms.allowed(this) + Sms.contacts(this) + Shots.allowed(this);
        if (!caps.isEmpty() && !now.equals(caps)) { NoteService.settings(); NoteService.resync(); }
        caps = now;
    }

    // MARK: What brings you here

    private void handle(Intent i) {
        String a = i == null || i.getAction() == null ? "" : i.getAction();
        if (a.equals(Intent.ACTION_VIEW)) offerPairing(i);
        else if (!paired) return;
        else if (a.equals(SENT)) { files = 1; tab(1); files = 0; }
        else if (a.equals(RECEIVED)) tab(1);
        else if (a.endsWith(".PHOTOS")) pickPhotos();
        else if (a.endsWith(".FILES")) pickFiles();
        else if (a.endsWith(".RING")) ringMac();
    }

    /** Any web page can fire our link, so pairing always asks: a hostile one would send notifications elsewhere. */
    private void offerPairing(Intent i) {
        Pairing p = Pairing.parse(i.getData());
        AlertDialog.Builder d = new AlertDialog.Builder(this, dialog());
        if (p == null) {
            d.setTitle("That code didn't work").setMessage("Open the Phone tab in MyNotch on your Mac and scan the code again.").setPositiveButton("OK", null).show();
            return;
        }
        String now = Pairing.prefs(this).getString("macName", "your Mac");
        AlertDialog a = d.setTitle(paired ? "Switch to another code?" : "Connect to your Mac?")
                .setMessage("Only if you just scanned this from your own Mac's screen. That Mac will see this phone's notifications and calls, and can send it files."
                        + (paired ? "\n\nIt takes the place of " + now + "." : "") + "\n\nDidn't scan anything? Tap Cancel.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect", (x, w) -> connect(p))
                .create();
        if (Build.VERSION.SDK_INT >= 31) a.getWindow().setHideOverlayWindows(true);
        a.show();
        a.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);        // nothing drawn on top may trick you into this
    }

    private void connect(Pairing p) {
        Pairing was = Pairing.load(this);
        if (was != null && !was.id.equals(p.id)) Prefs.set(this, "shots", false);       // that was meant for the other Mac
        p.save(this);
        Mac.forget();
        Link.macName = "";
        NoteService.settings();
        stack.clear();
        tab = 0;
        page = null;
        build();
        Context app = getApplicationContext();
        new Thread(() -> {
            try { Link.exchange(app, new JSONObject().put("kind", "event"), 8000, null); }
            catch (Wire.Rejected e) {
                if (Pairing.load(app) != null && Pairing.load(app).agreed == null) { Pairing.forget(app); ClipActivity.say(app, "That code has expired. Scan the one on your Mac now."); }
            }
            catch (Exception e) { ClipActivity.say(app, "Can't reach your Mac yet. It has to be on this phone's hotspot or the same Wi-Fi."); }
            NoteService.resync();
        }).start();
    }

    void disconnect() { Pairing.forget(this); Mac.forget(); Link.macName = ""; NoteService.resync(); stack.clear(); tab = 0; page = null; build(); }

    void ringMac() {
        if (Link.status != Link.Status.CONNECTED && !Mac.ringing) { ClipActivity.say(this, "Your Mac isn't reachable, so it can't make a sound."); return; }
        Mac.ring(!Mac.ringing);
        if (Mac.ringing) ClipActivity.say(this, "Your Mac is ringing");
    }

    // MARK: Picking

    void pickPhotos() {
        if (Build.VERSION.SDK_INT >= 33) {
            Intent i = new Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, Math.min(100, MediaStore.getPickImagesMaxLimit()));
            try { startActivityForResult(i, PICK); return; } catch (ActivityNotFoundException ignored) { }
        }
        pick(new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"}));
    }

    void pickFiles() { pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")); }

    private void pick(Intent i) {
        try { startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK); }
        catch (ActivityNotFoundException e) { ClipActivity.say(this, "This phone has no file picker."); }
    }

    @Override protected void onActivityResult(int code, int result, Intent i) {
        super.onActivityResult(code, result, i);
        if (code != PICK || result != RESULT_OK || i == null) return;
        List<Uri> l = new ArrayList<>();
        ClipData c = i.getClipData();
        for (int n = 0; c != null && n < c.getItemCount(); n++) if (c.getItemAt(n).getUri() != null) l.add(c.getItemAt(n).getUri());
        if (l.isEmpty() && i.getData() != null) l.add(i.getData());
        SendService.send(this, l);
    }

    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) { super.onRequestPermissionsResult(r, p, g); checkCaps(); }
}
