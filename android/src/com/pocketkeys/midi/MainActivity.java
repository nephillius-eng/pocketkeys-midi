package com.pocketkeys.midi;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiDeviceStatus;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * PocketKeys. The UI is a WebView served from a secure asset origin. This activity provides:
 *  - USB MIDI out to the PC (phone in USB "MIDI" mode = Android USB peripheral port)
 *  - MIDI in from the PC (FL clock / notes) on the same USB link
 *  - MIDI keyboards plugged into the phone (USB host / Bluetooth) as note input
 *  - mic permission, file picking, saving exports to Downloads, haptics
 *
 * MIDI rules (v1.1 fix):
 *  - only a USB device is auto-picked as the PC link (never a random virtual synth app)
 *  - one open at a time (USB ports can be opened only once), retry with back-off
 *  - every step is logged and visible in SETUP → MIDI diagnostics
 */
public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final int REQ_FILE = 41, REQ_MIC = 42;

    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Vibrator vibrator;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingPerm;

    // ---- PC link (USB peripheral) ----
    private MidiManager midi;
    private MidiDevice linkDev;
    private volatile MidiInputPort linkIn;     // we write here -> PC
    private MidiOutputPort linkOut;            // PC writes here -> us
    private volatile String linkName = "";
    private String linkType = "";
    private int linkId = -1, preferredId = -1, retries = 0;
    private boolean opening = false;
    // ---- controller keyboards plugged into the phone ----
    private final List<MidiDevice> kbdDevs = new ArrayList<>();
    private final List<MidiOutputPort> kbdPorts = new ArrayList<>();
    // ---- diagnostics ----
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private volatile long sent = 0, recv = 0;
    // ---- clock from PC ----
    private long clockT0 = 0; private int clockN = 0;
    // ---- saves ----
    private final Map<Integer, OutputStream> saves = new HashMap<>();
    private final Map<Integer, String> saveNames = new HashMap<>();
    private int saveSeq = 1;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28)
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        // The app page is served from https://appassets.androidplatform.net, and the Wi-Fi bridge on the PC is plain
        // ws://<pc-ip>:8000 on the local network. WebView blocks ws:// from an https page unless mixed content is allowed.
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setBackgroundColor(0xFFD6D6D2);
        web.setHapticFeedbackEnabled(false);
        web.addJavascriptInterface(new Bridge(), "PKNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost()) || u.getPath() == null || !u.getPath().startsWith("/assets/")) return null;
                String path = u.getPath().substring(8);
                try {
                    InputStream in = getAssets().open(path);
                    String mime = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "application/javascript"
                            : path.endsWith(".css") ? "text/css" : path.endsWith(".mp3") ? "audio/mpeg"
                            : path.endsWith(".json") ? "application/json" : path.endsWith(".woff2") ? "font/woff2" : "application/octet-stream";
                    WebResourceResponse r = new WebResourceResponse(mime, "utf-8", in);
                    Map<String, String> h = new HashMap<>(); h.put("Access-Control-Allow-Origin", "*"); r.setResponseHeaders(h);
                    return r;
                } catch (IOException e) { return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, null); }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                ui.post(() -> {
                    for (String r : request.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                                request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                            else { pendingPerm = request; requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC); }
                            return;
                        }
                    }
                    request.deny();
                });
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try { Intent i = params.createIntent(); i.setType("*/*"); startActivityForResult(i, REQ_FILE); }
                catch (Exception e) { fileCallback = null; return false; }
                return true;
            }
        });
        web.loadUrl("https://" + HOST + "/assets/index.html");
        setContentView(web);
        immersive();

        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_MIDI)) {
            midi = (MidiManager) getSystemService(Context.MIDI_SERVICE);
            midi.registerDeviceCallback(new MidiManager.DeviceCallback() {
                @Override public void onDeviceAdded(MidiDeviceInfo info) {
                    log("+ device: " + describe(info));
                    if (isUsb(info) && linkIn == null) { retries = 0; ui.postDelayed(MainActivity.this::autoOpen, 250); }
                    else if (!isUsb(info)) openKeyboard(info);
                    pushStatus();
                }
                @Override public void onDeviceRemoved(MidiDeviceInfo info) {
                    log("- device: " + nameOf(info));
                    if (info.getId() == linkId) { closeLink(); notifyJs("window.onNativeLost&&onNativeLost()"); ui.postDelayed(MainActivity.this::autoOpen, 300); }
                    pushStatus();
                }
                @Override public void onDeviceStatusChanged(MidiDeviceStatus st) {
                    if (st.getDeviceInfo().getId() == linkId) log("status: input busy=" + (st.isInputPortOpen(0)));
                }
            }, ui);
            log("MIDI service ready");
            autoOpen();
            openAllKeyboards();
        } else log("This phone has no MIDI support (android.software.midi missing)");
    }

    // ================================================================ PC link
    private static String nameOf(MidiDeviceInfo info) {
        Bundle b = info.getProperties();
        String n = b.getString(MidiDeviceInfo.PROPERTY_NAME);
        if (n == null || n.isEmpty()) n = b.getString(MidiDeviceInfo.PROPERTY_PRODUCT);
        if (n == null || n.isEmpty()) n = "MIDI device " + info.getId();
        return n;
    }
    private static boolean isUsb(MidiDeviceInfo i) { return i.getType() == MidiDeviceInfo.TYPE_USB; }
    private static String typeOf(MidiDeviceInfo i) {
        switch (i.getType()) { case MidiDeviceInfo.TYPE_USB: return "usb"; case MidiDeviceInfo.TYPE_BLUETOOTH: return "bt"; default: return "virtual"; }
    }
    private static int port(MidiDeviceInfo info, int type) {
        for (MidiDeviceInfo.PortInfo p : info.getPorts()) if (p.getType() == type) return p.getPortNumber();
        return -1;
    }
    private static String describe(MidiDeviceInfo i) {
        return nameOf(i) + " [" + typeOf(i) + ", in=" + i.getInputPortCount() + ", out=" + i.getOutputPortCount() + "]";
    }

    private Collection<MidiDeviceInfo> devices() {
        List<MidiDeviceInfo> out = new ArrayList<>();
        if (midi == null) return out;
        if (Build.VERSION.SDK_INT >= 33) out.addAll(midi.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM));
        else { @SuppressWarnings("deprecation") MidiDeviceInfo[] a = midi.getDevices(); for (MidiDeviceInfo d : a) out.add(d); }
        return out;
    }

    /** The PC link must be a USB device with an input port. A user-picked device overrides this. */
    private void autoOpen() {
        if (midi == null || opening || linkIn != null) return;
        MidiDeviceInfo best = null; int bestScore = -1;
        for (MidiDeviceInfo d : devices()) {
            if (port(d, MidiDeviceInfo.PortInfo.TYPE_INPUT) < 0) continue;
            if (d.getId() == preferredId) { best = d; break; }
            if (!isUsb(d)) continue;
            String n = nameOf(d).toLowerCase(Locale.ROOT);
            int sc = 10 + (n.contains("peripheral") || n.contains("android") || n.contains("gadget") ? 10 : 0);
            if (sc > bestScore) { best = d; bestScore = sc; }
        }
        if (best == null) { log("no USB MIDI link yet — set USB mode to MIDI"); pushStatus(); return; }
        openLink(best);
    }

    private void openLink(final MidiDeviceInfo info) {
        if (opening) return;
        opening = true;
        closeLink();
        log("opening " + describe(info));
        final int pin = port(info, MidiDeviceInfo.PortInfo.TYPE_INPUT), pout = port(info, MidiDeviceInfo.PortInfo.TYPE_OUTPUT);
        midi.openDevice(info, dev -> {
            opening = false;
            if (dev == null) { log("open failed"); retry(); return; }
            MidiInputPort in = dev.openInputPort(pin);
            if (in == null) { log("input port busy (another app has it?)"); try { dev.close(); } catch (IOException ignored) {} retry(); return; }
            linkDev = dev; linkIn = in; linkId = info.getId(); linkName = nameOf(info); linkType = typeOf(info); retries = 0;
            if (pout >= 0) {
                linkOut = dev.openOutputPort(pout);
                if (linkOut != null) linkOut.connect(fromPc);
            }
            log("LINKED → " + linkName + (linkOut != null ? " (2-way)" : ""));
            pushStatus();
        }, ui);
    }

    private void retry() {
        if (retries++ < 6) ui.postDelayed(this::autoOpen, 400L * retries);
        else log("gave up after 6 tries — tap RESCAN");
        pushStatus();
    }

    private void closeLink() {
        MidiInputPort in = linkIn; linkIn = null;
        try { if (in != null) in.close(); } catch (IOException ignored) {}
        try { if (linkOut != null) linkOut.close(); } catch (IOException ignored) {}
        try { if (linkDev != null) linkDev.close(); } catch (IOException ignored) {}
        linkOut = null; linkDev = null; linkId = -1; linkName = ""; linkType = "";
    }

    /** MIDI coming back from the PC: clock -> BPM, start/stop, notes (to light up keys). */
    private final MidiReceiver fromPc = new MidiReceiver() {
        @Override public void onSend(byte[] msg, int off, int count, long ts) {
            recv += count;
            StringBuilder notes = null;
            for (int i = off; i < off + count; i++) {
                int b = msg[i] & 0xFF;
                if (b == 0xF8) {
                    long now = SystemClock.elapsedRealtimeNanos();
                    if (clockN == 0) clockT0 = now;
                    if (++clockN == 97) {           // 4 beats of 24 ppqn
                        double bpm = 60.0 * 4 / ((now - clockT0) / 1e9);
                        notifyJs("window.onPcClock&&onPcClock(" + String.format(Locale.US, "%.1f", bpm) + ")");
                        clockN = 1; clockT0 = now;
                    }
                } else if (b == 0xFA || b == 0xFB) { clockN = 0; notifyJs("window.onPcTransport&&onPcTransport(1)"); }
                else if (b == 0xFC) { clockN = 0; notifyJs("window.onPcTransport&&onPcTransport(0)"); }
                else if (b < 0xF0) {
                    if (notes == null) notes = new StringBuilder();
                    if (notes.length() > 0) notes.append(',');
                    notes.append(b);
                }
            }
            if (notes != null) notifyJs("window.onPcMidi&&onPcMidi([" + notes + "])");
        }
    };

    // ================================================================ keyboards plugged into the phone
    private void openAllKeyboards() { for (MidiDeviceInfo d : devices()) if (!isUsb(d) || port(d, MidiDeviceInfo.PortInfo.TYPE_INPUT) < 0) openKeyboard(d); }

    private void openKeyboard(MidiDeviceInfo info) {
        final int pout = port(info, MidiDeviceInfo.PortInfo.TYPE_OUTPUT);
        if (pout < 0 || info.getId() == linkId) return;
        midi.openDevice(info, dev -> {
            if (dev == null) return;
            MidiOutputPort out = dev.openOutputPort(pout);
            if (out == null) { try { dev.close(); } catch (IOException ignored) {} return; }
            kbdDevs.add(dev); kbdPorts.add(out);
            out.connect(new MidiReceiver() {
                @Override public void onSend(byte[] msg, int off, int count, long ts) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < count; i++) { if (i > 0) sb.append(','); sb.append(msg[off + i] & 0xFF); }
                    notifyJs("window.onMidiIn&&onMidiIn([" + sb + "])");
                }
            });
            log("keyboard input: " + nameOf(info));
            notifyJs("window.toast&&toast('MIDI keyboard: " + nameOf(info).replace("'", "") + "')");
        }, ui);
    }

    // ================================================================ helpers
    private void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s;
        synchronized (log) { log.addLast(line); while (log.size() > 60) log.removeFirst(); }
    }
    private void notifyJs(final String js) { ui.post(() -> { if (web != null) web.evaluateJavascript(js, null); }); }
    private String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("midi", midi != null); o.put("open", linkIn != null); o.put("name", linkName); o.put("type", linkType);
            o.put("twoWay", linkOut != null); o.put("sent", sent); o.put("recv", recv); o.put("opening", opening);
            JSONArray arr = new JSONArray();
            for (MidiDeviceInfo d : devices()) {
                JSONObject j = new JSONObject();
                j.put("id", d.getId()); j.put("name", nameOf(d)); j.put("type", typeOf(d));
                j.put("in", d.getInputPortCount()); j.put("out", d.getOutputPortCount()); j.put("link", d.getId() == linkId);
                arr.put(j);
            }
            o.put("devices", arr);
            JSONArray lg = new JSONArray(); synchronized (log) { for (String l : log) lg.put(l); }
            o.put("log", lg);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }
    private void pushStatus() { notifyJs("window.onNative&&onNative(" + statusJson() + ")"); }

    private void immersive() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }
    @Override protected void onResume() { super.onResume(); if (midi != null && linkIn == null) { retries = 0; autoOpen(); } }
    @Override public void onBackPressed() {
        web.evaluateJavascript("window.pkBack ? pkBack() : false", v -> { if (!"true".equals(v)) moveTaskToBack(true); });
    }
    @Override protected void onActivityResult(int req, int result, Intent data) {
        if (req == REQ_FILE && fileCallback != null) { fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data)); fileCallback = null; }
        else super.onActivityResult(req, result, data);
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req == REQ_MIC && pendingPerm != null) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) pendingPerm.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            else pendingPerm.deny();
            pendingPerm = null;
        }
    }
    @Override protected void onDestroy() {
        MidiInputPort in = linkIn;
        if (in != null) { byte[] off = new byte[48]; for (int c = 0; c < 16; c++) { off[c * 3] = (byte) (0xB0 | c); off[c * 3 + 1] = 123; off[c * 3 + 2] = 0; }
            try { in.send(off, 0, off.length); } catch (IOException ignored) {} }
        closeLink();
        for (MidiOutputPort p : kbdPorts) try { p.close(); } catch (IOException ignored) {}
        for (MidiDevice d : kbdDevs) try { d.close(); } catch (IOException ignored) {}
        if (web != null) web.destroy();
        super.onDestroy();
    }

    // ================================================================ JS bridge
    private class Bridge {
        private final byte[] buf = new byte[512];

        /** "144,60,100,128,60,0" — one or more complete MIDI messages. */
        @JavascriptInterface
        public void send(String csv) {
            MidiInputPort p = linkIn;
            if (p == null || csv == null) return;
            synchronized (buf) {
                int n = 0, v = 0; boolean has = false;
                for (int i = 0, L = csv.length(); i < L && n < buf.length; i++) {
                    char c = csv.charAt(i);
                    if (c >= '0' && c <= '9') { v = v * 10 + (c - '0'); has = true; }
                    else if (has) { buf[n++] = (byte) v; v = 0; has = false; }
                }
                if (has && n < buf.length) buf[n++] = (byte) v;
                try { p.send(buf, 0, n); sent += n; }
                catch (IOException e) { log("send failed: " + e.getMessage()); ui.post(() -> { closeLink(); retries = 0; autoOpen(); }); }
            }
        }
        @JavascriptInterface public String status() { return statusJson(); }
        @JavascriptInterface public void select(int id) {
            preferredId = id;
            ui.post(() -> { for (MidiDeviceInfo d : devices()) if (d.getId() == id) { opening = false; closeLink(); openLink(d); return; } });
        }
        @JavascriptInterface public void rescan() { ui.post(() -> { preferredId = -1; opening = false; closeLink(); retries = 0; log("rescan"); autoOpen(); }); }
        @JavascriptInterface public void testNote() {
            MidiInputPort p = linkIn;
            if (p == null) { log("test note: no link"); pushStatus(); return; }
            try { p.send(new byte[]{(byte) 0x90, 60, 100}, 0, 3); ui.postDelayed(() -> { try { MidiInputPort q = linkIn; if (q != null) q.send(new byte[]{(byte) 0x80, 60, 0}, 0, 3); } catch (IOException ignored) {} }, 400);
                log("test note C5 sent"); } catch (IOException e) { log("test note failed: " + e.getMessage()); }
            pushStatus();
        }
        @JavascriptInterface @SuppressWarnings("deprecation")
        public void vibrate(int ms) {
            if (vibrator == null) return;
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(Math.max(1, ms), 110)); else vibrator.vibrate(ms);
        }
        /** Haptic with strength 1..255 (falls back to duration scaling on phones without amplitude control). */
        @JavascriptInterface @SuppressWarnings("deprecation")
        public void vibrateAmp(int ms, int amp) {
            if (vibrator == null) return;
            amp = Math.max(1, Math.min(255, amp)); ms = Math.max(1, Math.min(60, ms));
            if (Build.VERSION.SDK_INT >= 26 && vibrator.hasAmplitudeControl()) vibrator.vibrate(VibrationEffect.createOneShot(ms, amp));
            else vibrator.vibrate(Math.max(1, ms * amp / 150));
        }
        @JavascriptInterface public void openUsbSettings() {
            ui.post(() -> { try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); } catch (Exception e) { startActivity(new Intent(Settings.ACTION_SETTINGS)); } });
        }
        @JavascriptInterface public int saveBegin(String name, String mime) {
            try {
                OutputStream os; String where;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name); v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PocketKeys");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) return -1;
                    os = getContentResolver().openOutputStream(uri); where = "Downloads/PocketKeys/" + name;
                } else {
                    File dir = new File(getExternalFilesDir(null), "exports"); if (!dir.exists() && !dir.mkdirs()) return -1;
                    File f = new File(dir, name); os = new FileOutputStream(f); where = f.getAbsolutePath();
                }
                int id = saveSeq++; synchronized (saves) { saves.put(id, os); saveNames.put(id, where); } return id;
            } catch (Exception e) { return -1; }
        }
        @JavascriptInterface public boolean saveChunk(int id, String b64) {
            OutputStream os; synchronized (saves) { os = saves.get(id); }
            if (os == null) return false;
            try { os.write(Base64.decode(b64, Base64.DEFAULT)); return true; } catch (IOException e) { return false; }
        }
        @JavascriptInterface public String saveEnd(int id) {
            OutputStream os; String where; synchronized (saves) { os = saves.remove(id); where = saveNames.remove(id); }
            if (os == null) return ""; try { os.close(); return where; } catch (IOException e) { return ""; }
        }
    }
}
