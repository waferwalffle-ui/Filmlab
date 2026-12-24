package com.filmlab.monitor;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.usb.UsbDevice;
import android.net.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import com.herohan.uvcapp.CameraHelper;
import com.herohan.uvcapp.ICameraHelper;
import com.serenegiant.usb.Size;
import com.serenegiant.usb.UVCCamera;
import java.io.*;
import java.net.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
  private static final String API = "http://192.168.122.1:8080/sony/camera";
  private volatile boolean wifi;
  private volatile ConnectivityManager.NetworkCallback callback;
  private ConnectivityManager cm;
  private ImageView view;
  private TextView status;
  private volatile Effects.Recipe recipe = Effects.parse(Effects.LOOKS[0]);
  private volatile int fx, amount = 50;
  private volatile boolean stamp;
  private volatile Bitmap last;
  private ICameraHelper helper;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final AtomicBoolean busy = new AtomicBoolean();
  private final Random rnd = new Random();
  private int tick;
  private SharedPreferences prefs;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    prefs = getSharedPreferences("recipe", 0);
    cm = getSystemService(ConnectivityManager.class);
    wifi = prefs.getBoolean("wifi", true);
    LinearLayout root = new LinearLayout(this);
    FrameLayout screen = new FrameLayout(this);
    view = new ImageView(this);
    view.setScaleType(ImageView.ScaleType.FIT_CENTER);
    status = new TextView(this);
    status.setPadding(24, 24, 24, 24);
    screen.addView(view, new FrameLayout.LayoutParams(-1, -1));
    screen.addView(status);
    root.addView(screen, new LinearLayout.LayoutParams(0, -1, 1));
    LinearLayout side = new LinearLayout(this);
    side.setOrientation(LinearLayout.VERTICAL);
    CheckBox mode = new CheckBox(this);
    mode.setText("Wi-Fi (no cable)");
    mode.setChecked(wifi);
    mode.setOnCheckedChangeListener((v, on) -> {
      stopInput(); wifi = on;
      prefs.edit().putBoolean("wifi", on).apply();
      last = null; view.setImageBitmap(null);
      startInput();
    });
    side.addView(mode);
    side.addView(spinner(Effects.NAMES, i -> {
      recipe = Effects.parse(i == Effects.NAMES.length - 1 ? prefs.getString("text", "") : Effects.LOOKS[i]);
      prefs.edit().putInt("preset", i).apply();
    }, Math.max(0, Math.min(Effects.NAMES.length - 1, prefs.getInt("preset", 0)))));
    side.addView(spinner(Effects.FX, i -> fx = i, 0));
    SeekBar bar = new SeekBar(this);
    bar.setMax(100);
    bar.setProgress(50);
    bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onProgressChanged(SeekBar s, int v, boolean u) { amount = v; }
      public void onStartTrackingTouch(SeekBar s) {}
      public void onStopTrackingTouch(SeekBar s) {}
    });
    side.addView(bar);
    CheckBox date = new CheckBox(this);
    date.setText("Date stamp");
    date.setOnCheckedChangeListener((v, on) -> stamp = on);
    side.addView(date);
    button(side, "Paste recipe", this::editRecipe);
    button(side, "Save filtered frame", this::save);
    button(side, "Shutter (Wi-Fi)", () -> {
      if (!wifi) { say("Use the button on the camera"); return; }
      new Thread(() -> {
        try { JSONObject result = call("actTakePicture"); if (result.has("error")) say("Shutter: " + result.opt("error")); }
        catch (Exception e) { say("Shutter failed: " + e.getMessage()); }
      }).start();
    });
    button(side, "Reconnect", () -> { stopInput(); startInput(); });
    ScrollView scroll = new ScrollView(this);
    scroll.addView(side);
    root.addView(scroll, new LinearLayout.LayoutParams((int) (190 * getResources().getDisplayMetrics().density), -1));
    setContentView(root);
  }

  interface Pick { void on(int i); }
  private Spinner spinner(String[] items, Pick pick, int initial) {
    Spinner s = new Spinner(this);
    s.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, items));
    s.setSelection(initial);
    s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
      public void onItemSelected(AdapterView<?> a, View v, int i, long id) { pick.on(i); }
      public void onNothingSelected(AdapterView<?> a) {}
    });
    return s;
  }
  private void button(LinearLayout parent, String text, Runnable r) {
    Button b = new Button(this); b.setText(text); b.setOnClickListener(v -> r.run()); parent.addView(b);
  }
  private void editRecipe() {
    EditText e = new EditText(this);
    e.setMinLines(5);
    e.setHint("Classic Chrome\nHighlight: -1\nShadow: +2\nColor: +1\nGrain: Weak\nWhite Balance: Auto, +2 Red & -4 Blue");
    e.setText(prefs.getString("text", ""));
    new AlertDialog.Builder(this).setTitle("Paste recipe settings").setView(e)
        .setPositiveButton("Use", (d, w) -> {
          String text = e.getText().toString();
          prefs.edit().putString("text", text).putInt("preset", Effects.NAMES.length - 1).apply();
          recipe = Effects.parse(text);
          say("Custom recipe applied. Select My recipe to return to it.");
        }).setNegativeButton("Cancel", null).show();
  }

  @Override protected void onStart() { super.onStart(); startInput(); }
  @Override protected void onStop() { stopInput(); super.onStop(); }
  @Override protected void onDestroy() { worker.shutdown(); super.onDestroy(); }
  @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
    super.onRequestPermissionsResult(code, names, results);
    if (code != 1) return;
    if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startInput();
    else say("Allow Camera permission in Settings for capture cards.");
  }
  private void startInput() { if (wifi) startWifi(); else startUsb(); }
  private void stopInput() {
    stopUsb();
    ConnectivityManager.NetworkCallback old = callback;
    callback = null;
    if (old != null) {
      try { cm.unregisterNetworkCallback(old); } catch (Exception ignored) {}
    }
    cm.bindProcessToNetwork(null);
  }
  private void startWifi() {
    if (callback != null) return;
    say("Open Smart Remote on A6000 and join its DIRECT- Wi-Fi");
    ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
      @Override public void onAvailable(Network n) {
        if (callback != this) return;
        cm.bindProcessToNetwork(n);
        new Thread(() -> stream(this), "FilmLab-WiFi").start();
      }
    };
    callback = cb;
    try {
      cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
          .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb);
    } catch (Exception e) { callback = null; say("Wi-Fi request failed: " + e.getMessage()); }
  }
  private JSONObject call(String method) throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
    try {
      c.setConnectTimeout(5000); c.setReadTimeout(10000);
      c.setRequestMethod("POST");
      c.setRequestProperty("Content-Type", "application/json");
      c.setDoOutput(true);
      String body = new JSONObject().put("method", method).put("params", new JSONArray())
          .put("id", 1).put("version", "1.0").toString();
      try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
      try (InputStream in = c.getInputStream()) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0;) out.write(buf, 0, n);
        return new JSONObject(out.toString("UTF-8"));
      }
    } finally { c.disconnect(); }
  }
  private void stream(ConnectivityManager.NetworkCallback mine) {
    HttpURLConnection c = null;
    try {
      try { call("startRecMode"); } catch (Exception ignored) {}
      JSONObject reply = call("startLiveview");
      if (!reply.has("result")) throw new IOException("camera said " + reply.opt("error"));
      c = (HttpURLConnection) new URL(reply.getJSONArray("result").getString(0)).openConnection();
      c.setConnectTimeout(5000); c.setReadTimeout(10000);
      try (DataInputStream in = new DataInputStream(new BufferedInputStream(c.getInputStream()))) {
        byte[] head = new byte[136];
        while (callback == mine) {
          in.readFully(head);
          if ((head[0] & 255) != 255 || head[8] != 0x24 || head[9] != 0x35) throw new IOException("bad stream data");
          int size = ((head[12] & 255) << 16) | ((head[13] & 255) << 8) | (head[14] & 255);
          int padding = head[15] & 255;
          if (size < 1 || size > 8_000_000) throw new IOException("invalid frame size");
          byte[] data = new byte[size + padding];
          in.readFully(data);
          if (head[1] != 1) continue;
          Bitmap src = BitmapFactory.decodeByteArray(data, 0, size);
          if (src == null) continue;
          int w = src.getWidth(), h = src.getHeight();
          int[] px = new int[w * h];
          src.getPixels(px, 0, w, 0, 0, w, h);
          src.recycle();
          render(px, w, h);
        }
      }
    } catch (Exception e) {
      if (callback == mine) say("Connection lost: " + e.getMessage() + ". Tap Reconnect.");
    } finally { if (c != null) c.disconnect(); }
  }
  private void startUsb() {
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[]{Manifest.permission.CAMERA}, 1); return;
    }
    if (helper != null) return;
    say("Plug in the capture card, then turn on the camera");
    final ICameraHelper h = new CameraHelper();
    helper = h;
    h.setStateCallback(new ICameraHelper.StateCallback() {
      public void onAttach(UsbDevice d) { h.selectDevice(d); }
      public void onDeviceOpen(UsbDevice d, boolean first) { h.openCamera(); }
      public void onCameraOpen(UsbDevice d) {
        Size best = null;
        for (Size s : h.getSupportedSizeList())
          if (s.width <= 1280 && (best == null || s.width * s.height > best.width * best.height)) best = s;
        if (best != null) h.setPreviewSize(best);
        h.startPreview();
        Size size = h.getPreviewSize();
        if (size == null) { say("No USB preview size"); return; }
        final int w = size.width, ht = size.height;
        h.setFrameCallback(buf -> {
          if (worker.isShutdown() || !busy.compareAndSet(false, true)) return;
          byte[] data = new byte[buf.remaining()]; buf.get(data);
          try { worker.execute(() -> { try { show(data, w, ht); } finally { busy.set(false); } }); }
          catch (RejectedExecutionException ex) { busy.set(false); }
        }, UVCCamera.PIXEL_FORMAT_NV21);
      }
      public void onCameraClose(UsbDevice d) {}
      public void onDeviceClose(UsbDevice d) {}
      public void onDetach(UsbDevice d) { say("Capture card unplugged"); }
      public void onCancel(UsbDevice d) { say("USB permission denied. Tap Reconnect."); }
    });
  }
  private void stopUsb() {
    if (helper != null) helper.release();
    helper = null;
  }
  private void show(byte[] d, int w, int h) {
    if (d.length < w * h * 3 / 2) return;
    int[] px = new int[w * h];
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
      int uv = w * h + (y / 2) * w + (x & ~1);
      int l = 298 * Math.max(0, (d[y * w + x] & 255) - 16) + 128;
      int v = (d[uv] & 255) - 128, u = (d[uv + 1] & 255) - 128;
      px[y * w + x] = Effects.rgb((l + 409 * v) >> 8, (l - 100 * u - 208 * v) >> 8, (l + 516 * u) >> 8);
    }
    render(px, w, h);
  }
  private void render(int[] px, int w, int h) {
    Effects.film(px, recipe, rnd);
    Effects.apply(px, w, h, fx, amount, tick++, rnd);
    Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    out.setPixels(px, 0, w, 0, 0, w, h);
    if (stamp) {
      Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
      p.setColor(0xFFFF9B21); p.setTypeface(Typeface.MONOSPACE); p.setTextSize(h / 16f);
      new Canvas(out).drawText(new java.text.SimpleDateFormat("''yy MM dd", Locale.US).format(new Date()), w * .68f, h * .92f, p);
    }
    last = out;
    runOnUiThread(() -> { view.setImageBitmap(out); status.setText(""); });
  }
  private void save() {
    Bitmap b = last;
    if (b == null) { say("No frame yet"); return; }
    ContentValues v = new ContentValues();
    v.put(MediaStore.Images.Media.DISPLAY_NAME, "filmlab_" + System.currentTimeMillis() + ".jpg");
    v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
    v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FilmLab");
    Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
    if (u == null) { say("Save failed: cannot create image"); return; }
    try (OutputStream o = getContentResolver().openOutputStream(u)) {
      if (o == null || !b.compress(Bitmap.CompressFormat.JPEG, 95, o)) throw new IOException("JPEG write failed");
      Toast.makeText(this, "Saved to Pictures/FilmLab", Toast.LENGTH_SHORT).show();
    } catch (Exception e) {
      getContentResolver().delete(u, null, null);
      say("Save failed: " + e.getMessage());
    }
  }
  private void say(String s) { runOnUiThread(() -> status.setText(s)); }
}
