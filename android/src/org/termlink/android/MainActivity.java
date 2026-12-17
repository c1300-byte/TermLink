/*
 * TermLink for Android - the app: computer list, confirmation, profiles, terminal screen with tabs,
 * split screen, key bar, keybind panel, settings, notifications and disconnect handling.
 * The UI is built in code (no layout XML) so the app builds with only the platform SDK.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.termlink.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import org.termlink.android.core.Discovery;
import org.termlink.android.core.Session;
import org.termlink.android.core.Store;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    static final String VERSION = "0.1.0";

    private Store store;
    private Session session;
    private Discovery discovery;
    private final Platform.MainPoster poster = new Platform.MainPoster();

    private FrameLayout root;
    private LinearLayout content, toastLayer;
    private boolean onTerminal;
    private Dialog stateDialog;
    private Session.State shownState;
    private String shownStateText;
    private boolean pendingWatch;

    // terminal screen parts
    private LinearLayout tabBar, panes, keyBar;
    private TextView status;
    private TermView[] paneViews = new TermView[2];
    private TextView ctrlKey, altKey;
    private boolean lastSplit;
    private int lastOrientation;

    // list screen parts
    private LinearLayout listBody;

    private Theme th() { return Theme.named(store.settings.theme); }

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    // ================================================================== lifecycle

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(new Platform.PrefsKV(this), new Platform.KeystoreBox());
        String model = Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.RELEASE;
        session = new Session(store, poster, Build.MODEL, model);
        discovery = new Discovery(poster);
        session.onChange = new Runnable() { public void run() { onSessionChanged(); } };
        discovery.onChange = new Runnable() { public void run() { if (!onTerminal) refreshList(); } };

        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        toastLayer = new LinearLayout(this);
        toastLayer.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        tl.topMargin = dp(48);
        root.addView(toastLayer, tl);
        setContentView(root);
        showList();
    }

    @Override protected void onResume() {
        super.onResume();
        if (store.settings.discovery) discovery.start();
        pingSaved();
    }

    @Override protected void onPause() {
        super.onPause();
        discovery.stop();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (session.isConnected()) session.disconnect();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (onTerminal && c.orientation != lastOrientation) buildPanes();
    }

    @Override public void onBackPressed() {
        if (onTerminal) confirmDisconnect();
        else super.onBackPressed();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        // a hardware keyboard should type into the terminal even if focus wandered to a button
        if (onTerminal && e.getAction() == KeyEvent.ACTION_DOWN && e.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            TermView v = paneViews[session.activePane];
            View f = getCurrentFocus();
            if (v != null && !(f instanceof TermView) && !(f instanceof EditText) && e.getDevice() != null && !e.getDevice().isVirtual()
                    && (e.isPrintingKey() || e.getKeyCode() == KeyEvent.KEYCODE_ENTER || e.getKeyCode() == KeyEvent.KEYCODE_ESCAPE)) {
                v.requestFocus();
                return v.onKeyDown(e.getKeyCode(), e);
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // ================================================================== widgets

    private TextView label(String text, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    private TextView button(String text, View.OnClickListener l) {
        TextView b = label(text, 15, th().ui);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(th().panel);
        bg.setCornerRadius(dp(6));
        bg.setStroke(dp(1), th().dim);
        b.setBackground(bg);
        b.setOnClickListener(l);
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private LinearLayout.LayoutParams margin(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        return p;
    }

    private AlertDialog.Builder dialog(String title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(title);
    }

    private EditText field(String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        return e;
    }

    private LinearLayout form() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(8), dp(20), dp(4));
        return l;
    }

    // ================================================================== notifications

    private void refreshToasts() {
        toastLayer.removeAllViews();
        for (final Session.Toast t : session.toasts) {
            TextView v = label(t.text + "   ✕", 14, t.important ? th().warn : th().ui);
            v.setPadding(dp(12), dp(8), dp(12), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(th().panel);
            bg.setCornerRadius(dp(8));
            bg.setStroke(dp(t.important ? 2 : 1), t.important ? th().warn : th().dim);
            v.setBackground(bg);
            v.setOnClickListener(new View.OnClickListener() { public void onClick(View x) { session.dismiss(t); } });
            toastLayer.addView(v, margin(-1, -2, 0));
        }
    }

    // ================================================================== session state

    private void onSessionChanged() {
        refreshToasts();
        Session.State s = session.state;
        boolean wantTerminal = s == Session.State.READY || s == Session.State.CLOSING || s == Session.State.LOST;
        if (wantTerminal && !onTerminal) showTerminal();
        else if (!wantTerminal && onTerminal) showList();
        else if (onTerminal) refreshTerminal();

        if (s != shownState || !TextUtils.equals(session.stateText, shownStateText)) {
            shownState = s;
            shownStateText = session.stateText;
            if (stateDialog != null) { stateDialog.setOnDismissListener(null); stateDialog.dismiss(); stateDialog = null; }
            switch (s) {
                case CONNECTING: case CLOSING: stateDialog = progress(session.stateText, s == Session.State.CONNECTING); break;
                case NEED_PASSWORD: stateDialog = passwordDialog(session.stateText); break;
                case FAILED: stateDialog = dialog("Could not connect").setMessage(session.stateText).setPositiveButton("OK", null).show(); break;
                case LOST: stateDialog = lostDialog(session.stateText); break;
                default: break;
            }
        }
        if (pendingWatch && session.otherSessions != null) { pendingWatch = false; watchDialog(); }
    }

    private Dialog progress(String text, boolean cancellable) {
        AlertDialog.Builder b = dialog(cancellable ? "Connecting" : "Disconnecting").setMessage(text).setCancelable(false);
        if (cancellable) b.setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { session.cancelConnect(); }
        });
        return b.show();
    }

    private Dialog passwordDialog(String msg) {
        final EditText pw = field("XXXX-XXXX-XXXX-XXXX", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout f = form();
        f.addView(pw);
        return dialog("Pairing password").setMessage(msg).setView(f).setCancelable(false)
                .setPositiveButton("Pair", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { session.submitPassword(pw.getText().toString().trim()); }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { session.cancelConnect(); }
                }).show();
    }

    private Dialog lostDialog(String reason) {
        return dialog("Connection lost").setMessage(reason + "\n\nThe terminals on the computer were closed. Nothing is reconnected automatically.")
                .setCancelable(false)
                .setPositiveButton("Reconnect", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { session.reconnect(); }
                })
                .setNegativeButton("Computer list", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { session.cancelConnect(); }
                }).show();
    }

    private void confirmDisconnect() {
        dialog("Disconnect?").setMessage("All terminals opened by this phone on " + session.serverName + " will be closed.")
                .setPositiveButton("Disconnect", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { session.disconnect(); }
                })
                .setNegativeButton("Stay", null).show();
    }

    // ================================================================== computer list

    private void showList() {
        onTerminal = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (paneViews[0] != null) paneViews[0].hideKeyboard();
        paneViews = new TermView[2];
        content.removeAllViews();
        root.setBackgroundColor(th().bg);
        getWindow().setStatusBarColor(th().bg);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView title = label("TermLink", 22, th().ui);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button("⟳", new View.OnClickListener() { public void onClick(View v) { discovery.refresh(); pingSaved(); } }), margin(-2, -2, 0));
        bar.addView(button("+", new View.OnClickListener() { public void onClick(View v) { editComputer(null, null); } }), margin(-2, -2, 0));
        bar.addView(button("⚙", new View.OnClickListener() { public void onClick(View v) { settingsDialog(); } }), margin(-2, -2, 0));
        content.addView(bar);

        ScrollView sv = new ScrollView(this);
        listBody = new LinearLayout(this);
        listBody.setOrientation(LinearLayout.VERTICAL);
        listBody.setPadding(dp(8), 0, dp(8), dp(16));
        sv.addView(listBody);
        content.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        refreshList();
        refreshToasts();
    }

    private String lastUsedText(String serverId) {
        Long t = serverId == null ? null : store.lastUsed.get(serverId);
        return t == null ? "Not Used" : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(t));
    }

    private String securityText(String serverId, String enc, boolean local) {
        String e = "disabled".equals(enc) ? "NOT encrypted" : "encrypted";
        String p = store.pin(serverId) != null ? (store.token(serverId) != null ? "paired" : "trusted") : (local ? "local" : "needs password");
        return e + " · " + p;
    }

    private void refreshList() {
        if (listBody == null || onTerminal) return;
        listBody.removeAllViews();
        Theme t = th();
        List<Discovery.Found> found = discovery.list();
        List<Discovery.Found> unsaved = new ArrayList<>();
        for (Discovery.Found f : found) {
            boolean saved = false;
            for (Store.Computer c : store.computers) if (f.id.equals(c.serverId)) saved = true;
            if (!saved) unsaved.add(f);
        }
        listBody.addView(label(store.settings.discovery ? "FOUND ON THIS NETWORK" : "DISCOVERY IS OFF (Settings)", 13, t.dim), margin(-1, -2, 0));
        if (store.settings.discovery && unsaved.isEmpty())
            listBody.addView(label("Searching… Start the Roku Terminal host server on your computer, or add one with +.", 14, t.dim), margin(-1, -2, 0));
        for (final Discovery.Found f : unsaved) {
            addRow(f.name + "  (" + f.ip + ")",
                    f.os + " · server " + f.version + " · ping " + (f.pingMs == null ? "--" : f.pingMs + " ms"),
                    securityText(f.id, f.enc, true) + " · last used: " + lastUsedText(f.id),
                    new View.OnClickListener() { public void onClick(View v) { foundDetail(f); } });
        }
        listBody.addView(label("SAVED COMPUTERS", 13, t.dim), margin(-1, -2, 0));
        if (store.computers.isEmpty()) listBody.addView(label("None yet. Tap a found computer and Save, or use +.", 14, t.dim), margin(-1, -2, 0));
        for (final Store.Computer c : store.computers) {
            Store.Profile p0 = c.profiles.isEmpty() ? null : c.profiles.get(0);
            Discovery.Ping ping = p0 == null ? null : discovery.pings.get(p0.id);
            String online = ping == null ? "--" : (ping.online ? ping.pingMs + " ms" : "offline");
            addRow(c.name + (p0 == null ? "" : "  (" + p0.host + ":" + p0.port + ")"),
                    (ping == null || ping.os == null ? "?" : ping.os) + " · server " + (ping == null || ping.version == null ? "?" : ping.version)
                            + " · ping " + online + " · " + c.profiles.size() + " profile(s)",
                    securityText(c.serverId, p0 != null && !p0.encrypted ? "disabled" : "required", p0 == null || !Store.isRemoteHost(p0.host))
                            + " · last used: " + lastUsedText(c.serverId),
                    new View.OnClickListener() { public void onClick(View v) { savedDetail(c); } });
        }
    }

    private void addRow(String l1, String l2, String l3, View.OnClickListener click) {
        Theme t = th();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.panel);
        bg.setCornerRadius(dp(8));
        row.setBackground(bg);
        TextView a = label(l1, 17, t.ui);
        a.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        row.addView(a);
        row.addView(label(l2, 13, t.fg));
        row.addView(label(l3, 13, t.dim));
        row.setOnClickListener(click);
        row.setClickable(true);
        listBody.addView(row, margin(-1, -2, 0));
    }

    private void pingSaved() {
        for (Store.Computer c : store.computers) for (Store.Profile p : c.profiles) discovery.ping(p.id, p.host, p.port, p.encrypted);
    }

    // ---------------------------------------------------------------- confirmation screens

    private void foundDetail(final Discovery.Found f) {
        String msg = "Computer: " + f.name + "\nAddress: " + f.ip + "\nSystem: " + f.os + "\nServer version: " + f.version
                + "\nPing: " + (f.pingMs == null ? "--" : f.pingMs + " ms") + "\nSecurity: " + securityText(f.id, f.enc, true)
                + "\nCertificate: " + (f.fingerprint == null ? "?" : f.fingerprint.substring(0, Math.min(16, f.fingerprint.length())) + "…")
                + "\nLast used: " + lastUsedText(f.id)
                + ("disabled".equals(f.enc) ? "\n\nWARNING: this computer has encryption turned off. Everything you type can be seen on the network." : "");
        dialog("Connect to " + f.name + "?").setMessage(msg)
                .setPositiveButton("Connect", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    Session.Target t = new Session.Target();
                    t.host = f.ip; t.label = f.name; t.tlsPort = f.tlsPort; t.tcpPort = f.tcpPort;
                    t.encrypted = !"disabled".equals(f.enc); t.serverId = f.id; t.expectFingerprint = f.fingerprint;
                    session.connect(t);
                }})
                .setNeutralButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    Store.Computer c = new Store.Computer();
                    c.name = f.name; c.serverId = f.id;
                    Store.Profile p = new Store.Profile();
                    p.label = "Default"; p.host = f.ip;
                    p.encrypted = !"disabled".equals(f.enc);
                    p.port = p.encrypted ? f.tlsPort : f.tcpPort;
                    c.profiles.add(p);
                    store.computers.add(c);
                    store.saveComputers();
                    pingSaved();
                    refreshList();
                }})
                .setNegativeButton("Back", null).show();
    }

    private void savedDetail(final Store.Computer c) {
        if (c.profiles.isEmpty()) { editComputer(c, null); return; }
        final int[] chosen = {0};
        String[] names = new String[c.profiles.size()];
        for (int i = 0; i < names.length; i++) {
            Store.Profile p = c.profiles.get(i);
            Discovery.Ping ping = discovery.pings.get(p.id);
            names[i] = p.label + " — " + p.host + ":" + p.port + (p.encrypted ? "" : " (NOT encrypted)")
                    + " · " + (ping == null ? "--" : ping.online ? ping.pingMs + " ms" : "offline");
        }
        dialog("Connect to " + c.name + "?  (last used: " + lastUsedText(c.serverId) + ")")
                .setSingleChoiceItems(names, 0, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { chosen[0] = w; }
                })
                .setPositiveButton("Connect", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    final Store.Profile p = c.profiles.get(chosen[0]);
                    if (!p.encrypted) {
                        dialog("Unencrypted connection").setMessage("Everything you type, including passwords, can be read by anyone on the network. Continue?")
                                .setPositiveButton("Connect anyway", new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d2, int w2) { connectProfile(c, p); }
                                }).setNegativeButton("Cancel", null).show();
                    } else connectProfile(c, p);
                }})
                .setNeutralButton("Edit / delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { editComputer(c, null); }
                })
                .setNegativeButton("Back", null).show();
    }

    private void connectProfile(Store.Computer c, Store.Profile p) {
        Session.Target t = new Session.Target();
        t.host = p.host; t.label = c.name; t.encrypted = p.encrypted;
        if (p.encrypted) t.tlsPort = p.port; else t.tcpPort = p.port;
        t.remote = Store.isRemoteHost(p.host);
        t.serverId = c.serverId;
        t.savedId = c.id;
        Discovery.Ping ping = discovery.pings.get(p.id);
        if (t.serverId == null && ping != null && ping.serverId != null) t.serverId = ping.serverId;
        session.connect(t);
    }

    // ---------------------------------------------------------------- computer + profile editor

    private void editComputer(final Store.Computer existing, final String unused) {
        final Store.Computer c = existing != null ? existing : new Store.Computer();
        final boolean isNew = existing == null;
        if (isNew) {   // a new computer starts with one profile
            editProfile(c, null, true);
            return;
        }
        LinearLayout f = form();
        final EditText name = field("Name shown in the list", c.name, InputType.TYPE_CLASS_TEXT);
        f.addView(label("Custom name", 13, 0xff9a9a9a));
        f.addView(name);
        f.addView(label("Connection profiles", 13, 0xff9a9a9a));
        final AlertDialog[] dlg = new AlertDialog[1];
        for (final Store.Profile p : c.profiles) {
            TextView row = label(p.label + " — " + p.host + ":" + p.port + (p.encrypted ? "" : " (plain)") + "   ✎", 15, 0xffffffff);
            row.setPadding(0, dp(10), 0, dp(10));
            row.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg[0].dismiss(); editProfile(c, p, false); } });
            f.addView(row);
        }
        TextView add = label("+ Add profile", 15, 0xff66ccff);
        add.setPadding(0, dp(10), 0, dp(10));
        add.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg[0].dismiss(); editProfile(c, null, false); } });
        f.addView(add);
        if (c.serverId != null) {
            TextView forget = label("Forget pairing and certificate", 15, 0xffff6644);
            forget.setPadding(0, dp(10), 0, dp(10));
            forget.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                store.forget(c.serverId);
                session.notify("Pairing for " + c.name + " forgotten", false);
                dlg[0].dismiss();
                refreshList();
            }});
            f.addView(forget);
        }
        dlg[0] = dialog("Edit " + c.name).setView(f)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String n = name.getText().toString().trim();
                    if (!n.isEmpty()) c.name = n;
                    store.saveComputers();
                    refreshList();
                }})
                .setNeutralButton("Delete computer", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    store.computers.remove(c);
                    store.saveComputers();
                    refreshList();
                }})
                .setNegativeButton("Cancel", null).show();
    }

    private void editProfile(final Store.Computer c, final Store.Profile existing, final boolean newComputer) {
        final Store.Profile p = existing != null ? existing : new Store.Profile();
        LinearLayout f = form();
        final EditText cname = field("Computer name", c.name, InputType.TYPE_CLASS_TEXT);
        if (newComputer) { f.addView(label("Computer name", 13, 0xff9a9a9a)); f.addView(cname); }
        final EditText plabel = field("e.g. Home, VPN, Office", existing == null ? (newComputer ? "Default" : "") : p.label, InputType.TYPE_CLASS_TEXT);
        final EditText host = field("IP address or host name", p.host, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText port = field("Port", String.valueOf(p.port), InputType.TYPE_CLASS_NUMBER);
        final CheckBox enc = new CheckBox(this);
        enc.setText("Encrypted (recommended)");
        enc.setChecked(p.encrypted);
        enc.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                String cur = port.getText().toString();
                if (on && cur.equals("47621")) port.setText("47622");
                if (!on && cur.equals("47622")) port.setText("47621");
            }
        });
        f.addView(label("Profile name", 13, 0xff9a9a9a)); f.addView(plabel);
        f.addView(label("Address", 13, 0xff9a9a9a)); f.addView(host);
        f.addView(label("Port (47622 encrypted, 47621 plain)", 13, 0xff9a9a9a)); f.addView(port);
        f.addView(enc);
        AlertDialog.Builder b = dialog(existing == null ? (newComputer ? "Add computer" : "Add profile") : "Edit profile").setView(f)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String h = host.getText().toString().trim();
                    if (h.isEmpty()) { session.notify("An address is required", false); return; }
                    p.host = h;
                    p.label = plabel.getText().toString().trim().isEmpty() ? h : plabel.getText().toString().trim();
                    try { p.port = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { p.port = enc.isChecked() ? 47622 : 47621; }
                    p.encrypted = enc.isChecked();
                    if (existing == null) c.profiles.add(p);
                    if (newComputer) {
                        String n = cname.getText().toString().trim();
                        c.name = n.isEmpty() ? h : n;
                        store.computers.add(c);
                    }
                    store.saveComputers();
                    discovery.ping(p.id, p.host, p.port, p.encrypted);
                    refreshList();
                    if (!p.encrypted) session.notify("Warning: profile '" + p.label + "' is not encrypted", true);
                }})
                .setNegativeButton("Cancel", null);
        if (existing != null) b.setNeutralButton("Delete profile", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            c.profiles.remove(p);
            store.saveComputers();
            refreshList();
        }});
        b.show();
    }

    // ================================================================== terminal screen

    private void showTerminal() {
        onTerminal = true;
        listBody = null;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        content.removeAllViews();
        Theme t = th();
        root.setBackgroundColor(t.bg);

        HorizontalScrollView tabs = new HorizontalScrollView(this);
        tabBar = new LinearLayout(this);
        tabs.addView(tabBar);
        content.addView(tabs, new LinearLayout.LayoutParams(-1, -2));

        panes = new LinearLayout(this);
        content.addView(panes, new LinearLayout.LayoutParams(-1, 0, 1));

        HorizontalScrollView ks = new HorizontalScrollView(this);
        keyBar = new LinearLayout(this);
        ks.addView(keyBar);
        content.addView(ks, new LinearLayout.LayoutParams(-1, -2));
        buildKeyBar();

        status = label("", 12, t.dim);
        status.setPadding(dp(6), 0, dp(6), dp(2));
        content.addView(status);
        lastSplit = !session.split;   // force a pane rebuild
        refreshTerminal();
        poster.postDelayed(new Runnable() { public void run() {
            if (onTerminal && paneViews[session.activePane] != null) paneViews[session.activePane].showKeyboard();
        }}, 400);
    }

    private void buildPanes() {
        lastOrientation = getResources().getConfiguration().orientation;
        panes.removeAllViews();
        panes.setOrientation(lastOrientation == Configuration.ORIENTATION_LANDSCAPE ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int n = session.split ? 2 : 1;
        TermView[] views = new TermView[2];
        for (int p = 0; p < n; p++) {
            TermView v = new TermView(this, session, p);
            v.configure(th(), store.settings.fontSize, store.settings.termSize, store.settings.boldBright);
            LinearLayout.LayoutParams lp = panes.getOrientation() == LinearLayout.HORIZONTAL
                    ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1);
            if (p == 1) { if (panes.getOrientation() == LinearLayout.HORIZONTAL) lp.leftMargin = dp(2); else lp.topMargin = dp(2); }
            panes.addView(v, lp);
            views[p] = v;
        }
        paneViews = views;
        lastSplit = session.split;
        TermView a = paneViews[Math.min(session.activePane, n - 1)];
        if (a != null) a.requestFocus();
    }

    private void refreshTerminal() {
        if (!onTerminal) return;
        if (lastSplit != session.split) buildPanes();
        Theme t = th();
        for (TermView v : paneViews) if (v != null) v.bind();
        TermView act = paneViews[session.activePane];
        if (act != null && !act.hasFocus() && getCurrentFocus() == null) act.requestFocus();

        tabBar.removeAllViews();
        for (int i = 0; i < session.tabs.size(); i++) {
            final int idx = i;
            Session.Tab tab = session.tabs.get(i);
            boolean shown = (session.paneTab[0] != null && session.paneTab[0] == i) || (session.split && session.paneTab[1] != null && session.paneTab[1] == i);
            boolean active = session.paneTab[session.activePane] != null && session.paneTab[session.activePane] == i;
            String text = (i + 1) + ":" + shorten(tab.label(), 18) + (tab.exitReason != null ? " (ended)" : tab.closing ? " …" : "");
            TextView b = button(text, new View.OnClickListener() { public void onClick(View v) { session.show(idx, session.activePane); } });
            if (active) { b.setTextColor(t.bg); ((GradientDrawable) b.getBackground()).setColor(t.ui); }
            else if (!shown) b.setTextColor(t.dim);
            b.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) {
                session.show(idx, session.activePane); renameDialog(); return true; } });
            tabBar.addView(b, margin(-2, -2, 0));
        }
        if (!"readonly".equals(session.permission))
            tabBar.addView(button("+", new View.OnClickListener() { public void onClick(View v) { session.openTab(""); } }), margin(-2, -2, 0));
        tabBar.addView(button("☰ Menu", new View.OnClickListener() { public void onClick(View v) { menu(); } }), margin(-2, -2, 0));

        int[] g = session.paneGrid[session.activePane];
        status.setText(session.serverName + " · " + session.transportName + ("tcp".equals(session.transportName) ? " (NOT encrypted)" : " (encrypted)")
                + " · " + session.permission + " · " + g[0] + "×" + g[1] + (session.split ? " · pane " + (session.activePane + 1) : ""));
        status.setTextColor("tcp".equals(session.transportName) ? t.warn : t.dim);
        if (ctrlKey != null) {
            highlight(ctrlKey, session.sticky.contains("ctrl"));
            highlight(altKey, session.sticky.contains("alt"));
        }
        keyBar.setVisibility(store.settings.keyBar ? View.VISIBLE : View.GONE);
    }

    private static String shorten(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

    private void highlight(TextView b, boolean on) {
        Theme t = th();
        ((GradientDrawable) b.getBackground()).setColor(on ? t.ui : t.panel);
        b.setTextColor(on ? t.bg : t.ui);
    }

    private void buildKeyBar() {
        keyBar.removeAllViews();
        String[][] keys = {{"Esc", "k:Escape"}, {"Tab", "k:Tab"}, {"Ctrl", "s:ctrl"}, {"Alt", "s:alt"}, {"←", "k:Left"}, {"↑", "k:Up"},
                {"↓", "k:Down"}, {"→", "k:Right"}, {"|", "t:|"}, {"~", "t:~"}, {"/", "t:/"}, {"-", "t:-"}, {"$", "t:$"},
                {"Home", "k:Home"}, {"End", "k:End"}, {"PgUp", "k:PageUp"}, {"PgDn", "k:PageDown"},
                {"Live", "live"}, {"Paste", "paste"}, {"Keys", "keys"}, {"⌨", "kbd"}};
        for (final String[] k : keys) {
            TextView b = button(k[0], new View.OnClickListener() { public void onClick(View v) { keyBarAction(k[1]); } });
            b.setPadding(dp(11), dp(8), dp(11), dp(8));
            if (k[1].equals("s:ctrl")) ctrlKey = b;
            if (k[1].equals("s:alt")) altKey = b;
            b.setFocusable(false);
            keyBar.addView(b, margin(-2, -2, 0));
        }
    }

    private void keyBarAction(String a) {
        if (a.startsWith("k:")) session.sendKey(a.substring(2), null);
        else if (a.startsWith("t:")) session.sendText(a.substring(2), false);
        else if (a.startsWith("s:")) session.toggleSticky(a.substring(2));
        else if (a.equals("live")) session.scrollToLive();
        else if (a.equals("paste")) {
            if (session.clipboard == null) session.notify("Nothing to paste yet. On the computer run: roku-terminal-server clip \"text\"", false);
            else session.sendText(session.clipboard, true);
        } else if (a.equals("keys")) keybindPanel();
        else if (a.equals("kbd")) {
            TermView v = paneViews[session.activePane];
            if (v != null) v.showKeyboard();
        }
    }

    private void menu() {
        final List<String> items = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        boolean ro = "readonly".equals(session.permission);
        if (!ro) {
            items.add("New tab with shell…"); acts.add(new Runnable() { public void run() { shellChooser(); } });
        }
        items.add("Close this tab"); acts.add(new Runnable() { public void run() { session.closeActiveTab(); } });
        items.add("Rename this tab"); acts.add(new Runnable() { public void run() { renameDialog(); } });
        items.add(session.split ? "Single screen" : "Split screen"); acts.add(new Runnable() { public void run() { session.setSplit(!session.split); } });
        if (session.split) { items.add("Switch pane"); acts.add(new Runnable() { public void run() {
            session.setActivePane(1 - session.activePane);
            TermView v = paneViews[session.activePane]; if (v != null) v.requestFocus(); } }); }
        items.add("Next tab"); acts.add(new Runnable() { public void run() { session.cycleTab(1); } });
        items.add("Watch other sessions on this computer"); acts.add(new Runnable() { public void run() {
            pendingWatch = true; session.otherSessions = null; session.requestSessions(); } });
        if (!ro && session.activeTab() != null && !session.activeTab().watch) {
            items.add("Use this shell as default"); acts.add(new Runnable() { public void run() { session.useAsDefaultShell(session.activeTab()); } });
        }
        items.add("Keybind panel"); acts.add(new Runnable() { public void run() { keybindPanel(); } });
        items.add("Settings"); acts.add(new Runnable() { public void run() { settingsDialog(); } });
        items.add("Disconnect"); acts.add(new Runnable() { public void run() { confirmDisconnect(); } });
        dialog("Menu").setItems(items.toArray(new String[0]), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { acts.get(w).run(); }
        }).show();
    }

    private void shellChooser() {
        final List<Session.Shell> sh = session.shells;
        if (sh.isEmpty()) { session.openTab(""); return; }
        String[] names = new String[sh.size()];
        for (int i = 0; i < names.length; i++) names[i] = sh.get(i).name + (sh.get(i).id.equals(session.defaultShell) ? "  (default)" : "") + "\n" + sh.get(i).path;
        dialog("Open a new tab with").setItems(names, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { session.openTab(sh.get(w).id); }
        }).show();
    }

    private void renameDialog() {
        final Session.Tab t = session.activeTab();
        if (t == null) return;
        LinearLayout f = form();
        final EditText e = field("Empty = automatic name", t.custom ? t.name : "", InputType.TYPE_CLASS_TEXT);
        f.addView(e);
        dialog("Rename tab").setView(f).setPositiveButton("Rename", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { session.rename(t, e.getText().toString().trim()); }
        }).setNegativeButton("Cancel", null).show();
    }

    private void watchDialog() {
        final List<Map<String, Object>> l = session.otherSessions;
        if (l == null || l.isEmpty()) { session.notify("No other terminal sessions are open on this computer.", false); return; }
        String[] names = new String[l.size()];
        for (int i = 0; i < names.length; i++) {
            Map<String, Object> s = l.get(i);
            names[i] = "#" + s.get("s") + "  " + s.get("shell") + "  —  " + (s.get("owner") == null ? "" : s.get("owner"))
                    + (s.get("title") == null ? "" : "  " + s.get("title"));
        }
        dialog("Watch a session (view only)").setItems(names, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { session.watch(((Number) l.get(w).get("s")).intValue()); }
        }).setNegativeButton("Cancel", null).show();
    }

    // ================================================================== keybind panel

    private void keybindPanel() {
        final Dialog d = new Dialog(this, android.R.style.Theme_Material_Dialog);
        d.setTitle("Keybinds");
        final boolean[] editing = {false};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(8), dp(8), dp(8), dp(8));
        final TextView hint = label("Tap a key to send it.", 13, 0xff9a9a9a);
        LinearLayout top = new LinearLayout(this);
        final GridView grid = new GridView(this);
        final ArrayAdapter<Store.Keybind> adapter = new ArrayAdapter<Store.Keybind>(this, 0, store.keybinds) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView b = button(getItem(pos).label, null);
                b.setClickable(false);
                b.setFocusable(false);
                b.setSingleLine(true);
                b.setEllipsize(TextUtils.TruncateAt.END);
                return b;
            }
        };
        final TextView edit = button("Edit", null);
        edit.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            editing[0] = !editing[0];
            edit.setText(editing[0] ? "Done" : "Edit");
            hint.setText(editing[0] ? "Tap a key to change or delete it." : "Tap a key to send it.");
        }});
        top.addView(edit, margin(0, -2, 1));
        top.addView(button("Add", new View.OnClickListener() { public void onClick(View v) {
            Store.Keybind k = Store.Keybind.combo("New", "a", "ctrl");
            editKeybind(k, true, adapter);
        }}), margin(0, -2, 1));
        top.addView(button("Reset", new View.OnClickListener() { public void onClick(View v) {
            dialog("Reset keybinds?").setMessage("Your changes to the keybind panel will be replaced by the defaults.")
                    .setPositiveButton("Reset", new DialogInterface.OnClickListener() { public void onClick(DialogInterface x, int w) {
                        store.keybinds.clear(); store.keybinds.addAll(Store.Keybind.defaults()); store.saveKeybinds(); adapter.notifyDataSetChanged();
                    }}).setNegativeButton("Cancel", null).show();
        }}), margin(0, -2, 1));
        top.addView(button("Close", new View.OnClickListener() { public void onClick(View v) { d.dismiss(); } }), margin(0, -2, 1));
        box.addView(top);
        box.addView(hint);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(104));
        grid.setVerticalSpacing(dp(4));
        grid.setHorizontalSpacing(dp(4));
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                Store.Keybind k = store.keybinds.get(pos);
                if (editing[0]) editKeybind(k, false, adapter);
                else session.run(k);
            }
        });
        box.addView(grid, new LinearLayout.LayoutParams(-1, dp(320)));
        d.setContentView(box);
        d.show();
        if (d.getWindow() != null) d.getWindow().setLayout(-1, -2);
    }

    private void editKeybind(final Store.Keybind k, final boolean isNew, final ArrayAdapter<Store.Keybind> adapter) {
        LinearLayout f = form();
        final EditText lab = field("Label", k.label, InputType.TYPE_CLASS_TEXT);
        final Spinner kind = new Spinner(this);
        kind.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Key combination", "Type text", "Sticky modifier (next key)"}));
        kind.setSelection(Store.Keybind.TEXT.equals(k.kind) ? 1 : Store.Keybind.STICKY.equals(k.kind) ? 2 : 0);
        final Spinner key = new Spinner(this);
        key.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Store.Keybind.KEY_NAMES));
        for (int i = 0; i < Store.Keybind.KEY_NAMES.length; i++) if (Store.Keybind.KEY_NAMES[i].equals(k.key)) key.setSelection(i);
        final CheckBox ctrl = new CheckBox(this), alt = new CheckBox(this), shift = new CheckBox(this);
        ctrl.setText("Ctrl"); alt.setText("Alt"); shift.setText("Shift");
        ctrl.setChecked(k.mods.contains("ctrl")); alt.setChecked(k.mods.contains("alt")); shift.setChecked(k.mods.contains("shift"));
        LinearLayout mods = new LinearLayout(this);
        mods.addView(ctrl); mods.addView(alt); mods.addView(shift);
        final EditText text = field("Text (\\n = Enter)", k.text.replace("\r", "\\n"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final Spinner sticky = new Spinner(this);
        sticky.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"ctrl", "alt", "shift"}));
        sticky.setSelection("alt".equals(k.sticky) ? 1 : "shift".equals(k.sticky) ? 2 : 0);
        f.addView(label("Label", 13, 0xff9a9a9a)); f.addView(lab);
        f.addView(label("Type", 13, 0xff9a9a9a)); f.addView(kind);
        f.addView(label("Key + modifiers", 13, 0xff9a9a9a)); f.addView(key); f.addView(mods);
        f.addView(label("Text to type", 13, 0xff9a9a9a)); f.addView(text);
        f.addView(label("Sticky modifier", 13, 0xff9a9a9a)); f.addView(sticky);
        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        AlertDialog.Builder b = dialog(isNew ? "Add keybind" : "Edit keybind").setView(sv)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    k.label = lab.getText().toString().trim().isEmpty() ? "?" : lab.getText().toString().trim();
                    int kd = kind.getSelectedItemPosition();
                    k.kind = kd == 1 ? Store.Keybind.TEXT : kd == 2 ? Store.Keybind.STICKY : Store.Keybind.KEY;
                    k.key = (String) key.getSelectedItem();
                    k.mods.clear();
                    if (ctrl.isChecked()) k.mods.add("ctrl");
                    if (alt.isChecked()) k.mods.add("alt");
                    if (shift.isChecked()) k.mods.add("shift");
                    k.text = text.getText().toString().replace("\\n", "\r");
                    k.sticky = (String) sticky.getSelectedItem();
                    if (isNew) store.keybinds.add(k);
                    store.saveKeybinds();
                    adapter.notifyDataSetChanged();
                }})
                .setNegativeButton("Cancel", null);
        if (!isNew) b.setNeutralButton("Delete", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            store.keybinds.remove(k); store.saveKeybinds(); adapter.notifyDataSetChanged();
        }});
        b.show();
    }

    // ================================================================== settings

    private void settingsDialog() {
        LinearLayout f = form();
        final Store.Settings s = store.settings;
        final int[] font = {s.fontSize};
        final TextView sizeLabel = label("Font size: " + s.fontSize, 14, 0xffffffff);
        SeekBar size = new SeekBar(this);
        size.setMax(22);
        size.setProgress(s.fontSize - 8);
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int p, boolean u) { font[0] = p + 8; sizeLabel.setText("Font size: " + font[0]); }
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
        });
        f.addView(sizeLabel); f.addView(size);

        final Spinner theme = new Spinner(this);
        String[] titles = new String[Theme.ALL.length];
        for (int i = 0; i < titles.length; i++) { titles[i] = Theme.ALL[i].title; if (Theme.ALL[i].name.equals(s.theme)) theme.setTag(i); }
        theme.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, titles));
        if (theme.getTag() != null) theme.setSelection((Integer) theme.getTag());
        f.addView(label("Theme", 13, 0xff9a9a9a)); f.addView(theme);

        final String[] sizes = {"auto", "80x24", "100x30", "120x36", "132x43"};
        final Spinner term = new Spinner(this);
        term.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Fit the screen", "80 × 24", "100 × 30", "120 × 36", "132 × 43"}));
        for (int i = 0; i < sizes.length; i++) if (sizes[i].equals(s.termSize)) term.setSelection(i);
        f.addView(label("Terminal size", 13, 0xff9a9a9a)); f.addView(term);

        final EditText sb = field("Scrollback lines", String.valueOf(s.scrollback), InputType.TYPE_CLASS_NUMBER);
        f.addView(label("Scrollback lines (the computer may limit this)", 13, 0xff9a9a9a)); f.addView(sb);

        final CheckBox bb = new CheckBox(this); bb.setText("Bold text uses bright colours"); bb.setChecked(s.boldBright); f.addView(bb);
        final CheckBox disc = new CheckBox(this); disc.setText("Find computers automatically"); disc.setChecked(s.discovery); f.addView(disc);
        final CheckBox kb = new CheckBox(this); kb.setText("Show the key bar"); kb.setChecked(s.keyBar); f.addView(kb);

        TextView forget = label("Forget all pairings and certificates", 15, 0xffff6644);
        forget.setPadding(0, dp(14), 0, dp(8));
        forget.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            dialog("Forget all pairings?").setMessage("Remote computers will ask for their pairing password again.")
                    .setPositiveButton("Forget", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                        store.forgetAll(); session.notify("All pairings forgotten", false); refreshList();
                    }}).setNegativeButton("Cancel", null).show();
        }});
        f.addView(forget);
        f.addView(label("TermLink for Android " + VERSION + " — client for the Roku Terminal host server.\n"
                + "Free software under the GNU General Public License v3 or later. No warranty.", 12, 0xff9a9a9a));
        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        dialog("Settings").setView(sv).setPositiveButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            s.fontSize = font[0];
            s.theme = Theme.ALL[theme.getSelectedItemPosition()].name;
            s.termSize = sizes[term.getSelectedItemPosition()];
            try { s.scrollback = Math.max(100, Math.min(100000, Integer.parseInt(sb.getText().toString().trim()))); } catch (NumberFormatException ignored) {}
            s.boldBright = bb.isChecked();
            boolean discWas = s.discovery;
            s.discovery = disc.isChecked();
            s.keyBar = kb.isChecked();
            store.saveSettings();
            if (discWas && !s.discovery) { discovery.stop(); discovery.found.clear(); }
            if (!discWas && s.discovery) discovery.start();
            applySettings();
        }}).setNegativeButton("Cancel", null).show();
    }

    private void applySettings() {
        if (onTerminal) {
            content.removeAllViews();
            showTerminal();
        } else showList();
    }
}
