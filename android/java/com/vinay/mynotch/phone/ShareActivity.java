package com.vinay.mynotch.phone;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Share → MyNotch, or Send to Mac on selected text. A small sheet; closing it doesn't stop anything. */
public final class ShareActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> before = new HashSet<>();
    private Ui ui;
    private MiniNotch mac;
    private TextView label, cancel, done;
    private int count;

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new Ui(this);
        LinearLayout v = ui.column();
        v.setBackground(ui.round(ui.dark ? 0xFF1C1C20 : 0xFFFFFFFF, 32));
        v.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        mac = new MiniNotch(this, ui, false);
        v.addView(mac, new LinearLayout.LayoutParams(-1, -2));
        label = ui.text("", 17, ui.text, true);
        label.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        v.addView(label, ui.below(16));
        LinearLayout ends = ui.row();
        cancel = ui.button("Cancel", false, this::cancel);
        done = ui.button("Hide", true, this::finish);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ui.dp(48), 1);
        p.rightMargin = ui.dp(10);
        ends.addView(cancel, p);
        ends.addView(done, new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        v.addView(ends, ui.below(16));
        setContentView(v);
        getWindow().setLayout(-1, -2);
        getWindow().setGravity(Gravity.BOTTOM);
        WindowManager.LayoutParams at = getWindow().getAttributes();
        at.horizontalMargin = 0;
        at.y = ui.dp(12);
        getWindow().setAttributes(at);

        if (Pairing.load(this) == null) { end("Connect this phone first: open the Phone tab in MyNotch on your Mac and scan the code.", false); return; }
        Intent i = getIntent();
        List<Uri> files = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) { List<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) files.addAll(l); }
        else if (i.getParcelableExtra(Intent.EXTRA_STREAM) != null) files.add(i.getParcelableExtra(Intent.EXTRA_STREAM));
        files.removeIf(u -> u == null);
        CharSequence text = i.getCharSequenceExtra(Intent.ACTION_PROCESS_TEXT.equals(i.getAction()) ? Intent.EXTRA_PROCESS_TEXT : Intent.EXTRA_TEXT);
        if (files.isEmpty()) { sendText(text == null ? "" : text.toString()); return; }

        count = files.size();
        for (Transfers.Item t : Transfers.all(this)) before.add(t.id);
        label.setText(count == 1 ? "Sending to your Mac" : "Sending " + count + " files to your Mac");
        // Turning the phone recreates this screen; the files are already on their way.
        if (b == null) try { SendService.send(this, files); } catch (RuntimeException e) { end("That app didn't share a readable file.", false); return; }
        tick();
    }

    private void sendText(String s) {
        Ui.show(cancel, false);
        label.setText("Copying to your Mac");
        mac.say("Your Mac", "", "Text", "Sending", MiniNotch.NONE, -1, true);
        new Thread(() -> {
            String problem = null;
            try { Sender.text(getApplicationContext(), s); } catch (Exception e) { problem = Sender.explain(e); }
            String p = problem;
            runOnUiThread(() -> { if (!isDestroyed()) end(p == null ? "On your Mac's clipboard" : p, p == null); });
        }).start();
    }

    private List<Transfers.Item> mine() { List<Transfers.Item> l = Transfers.all(this); l.removeIf(t -> !t.out || before.contains(t.id)); return l; }

    private void cancel() { for (Transfers.Item t : mine()) if (t.active()) Sender.cancel(t); finish(); }

    private void tick() {
        if (isDestroyed()) return;
        List<Transfers.Item> l = mine();
        int over = 0, ok = 0;
        String why = "";
        for (Transfers.Item t : l) { if (!t.active()) over++; if (t.state == Transfers.DONE) ok++; if (t.state == Transfers.FAILED) why = t.why; }
        if (l.size() >= Math.min(count, 100) && over == l.size()) {
            if (ok == l.size()) end(ok == 1 ? "On your Mac's Shelf" : ok + " files on your Mac's Shelf", true);
            else end(l.size() == 1 ? (why.isEmpty() ? "Cancelled" : why) : ok + " of " + l.size() + " sent. " + why, false);
            return;
        }
        Home.say(this, mac);
        main.postDelayed(this::tick, 150);
    }

    private void end(String s, boolean ok) {
        label.setText(s);
        mac.say("Your Mac", s, ok ? "Received" : "Not sent", "", ok ? MiniNotch.GOOD : MiniNotch.WAIT, -1, ok);
        Ui.show(cancel, false);
        done.setText(ok ? "Done" : "Close");
        if (ok) main.postDelayed(this::finish, 1500);
    }

    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy(); }
}
