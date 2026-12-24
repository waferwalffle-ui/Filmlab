package com.filmlab.monitor;

import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CPU film-look processor for ARGB preview frames. Looks are artistic approximations. */
final class Effects {
  static final String[] FX = {"Clean", "CCD digicam", "Bend: RGB split", "Bend: bit crush", "Bend: XOR", "Bend: tear", "Bend: pixel smear", "VHS"};
  static final String[] NAMES = {"Standard", "Chrome", "Classic Neg", "Nostalgic", "Velvia", "Acros",
      "Cherry Blush", "Chinatown Dusk", "Chocolate Chrome", "Golden Meadow", "Fraise-Bonbon",
      "Urban Gloom", "Dream Negative", "FujiKawa Colors II", "Texas Sun", "Velvet 90s",
      "Soft Ember", "Lumechrome", "My recipe"};
  static final String[] LOOKS = {
      "provia", "classic chrome\nhighlight: -1\nshadow: +1", "classic neg\nshadow: +1\ngrain: weak",
      "nostalgic\nhighlight: -1", "velvia\ncolor: +1", "acros\ngrain: strong",
      "pro neg\nhighlight: -1\nshadow: -1\ncolor: +1\nwhite balance: +2 red -1 blue\ngrain: weak",
      "classic chrome\nhighlight: -1\nshadow: +2\ncolor: -1\nwhite balance: +1 red -2 blue\ngrain: weak",
      "classic chrome\nhighlight: +1\nshadow: +1\ncolor: -2\nwhite balance: +3 red -3 blue\ngrain: weak",
      "astia\nhighlight: -2\nshadow: -1\ncolor: +1\nwhite balance: +3 red -2 blue",
      "pro neg\nhighlight: -2\nshadow: -1\ncolor: +2\nwhite balance: +2 red +1 blue\ngrain: weak",
      "eterna\nhighlight: -1\nshadow: +2\ncolor: -2\nwhite balance: -1 red +2 blue\ngrain: strong",
      "classic chrome\nhighlight: -2\nshadow: +1\ncolor: -1\nwhite balance: +1 red +2 blue\ngrain: weak",
      "nostalgic\nhighlight: -1\nshadow: +2\ncolor: +1\nwhite balance: +2 red -1 blue",
      "classic chrome\nhighlight: +1\nshadow: +1\ncolor: +1\nwhite balance: +3 red -3 blue\ngrain: weak",
      "astia\nhighlight: -2\nshadow: -2\ncolor: -1\nwhite balance: +2 red +1 blue\ngrain: weak",
      "eterna\nhighlight: -2\nshadow: -1\ncolor: +1\nwhite balance: +3 red -2 blue\ngrain: weak",
      "classic neg\nhighlight: -1\nshadow: +1\ncolor: +2\nwhite balance: +1 red -2 blue\ngrain: weak",
      ""};

  static final class Recipe {
    String sim = "provia";
    int highlight, shadow, color, red, blue, grain;
  }
  static Recipe parse(String text) {
    Recipe r = new Recipe();
    String t = text == null ? "" : text.toLowerCase(java.util.Locale.US);
    for (String s : new String[]{"classic chrome", "classic neg", "nostalgic", "velvia", "astia", "eterna", "acros", "monochrome", "sepia", "pro neg", "provia"}) {
      if (t.contains(s)) { r.sim = s; break; }
    }
    r.highlight = num(t, "highlights?(?: tone)?\\s*:");
    r.shadow = num(t, "shadows?(?: tone)?\\s*:");
    r.color = num(t, "(?m)^\\s*colou?r\\s*:");
    Matcher wb = Pattern.compile("(?im)^\\s*white\\s*balance[^\\n]*").matcher(t);
    if (wb.find()) {
      String line = wb.group();
      r.red = channel(line, "red");
      r.blue = channel(line, "blue");
    }
    Matcher g = Pattern.compile("grain[^\\n:]*:\\s*(weak|strong|off|none)").matcher(t);
    if (g.find()) r.grain = g.group(1).equals("strong") ? 18 : g.group(1).equals("weak") ? 9 : 0;
    return r;
  }
  private static int channel(String text, String name) {
    Matcher m = Pattern.compile("([+-]?\\d+)\\s*" + name + "\\b").matcher(text);
    if (m.find()) return clampSetting(Integer.parseInt(m.group(1)));
    m = Pattern.compile("\\b" + name + "\\s*[:=]?\\s*([+-]?\\d+)").matcher(text);
    return m.find() ? clampSetting(Integer.parseInt(m.group(1))) : 0;
  }
  private static int num(String text, String label) {
    Matcher m = Pattern.compile(label + "\\s*([+-]?\\d+)").matcher(text);
    return m.find() ? clampSetting(Integer.parseInt(m.group(1))) : 0;
  }
  private static int clampSetting(int n) { return Math.max(-9, Math.min(9, n)); }
  static int c(float v) { return v < 0 ? 0 : v > 255 ? 255 : (int) (v + .5f); }
  static int rgb(float r, float g, float b) { return 0xFF000000 | (c(r) << 16) | (c(g) << 8) | c(b); }

  static void film(int[] p, Recipe k, Random rnd) {
    float sat = 1f, con = 1f, lift = 0f, warm = 0f, green = 0f;
    switch (k.sim) {
      case "classic chrome": sat = .72f; con = 1.12f; green = 2; break;
      case "classic neg": sat = .85f; con = 1.22f; warm = 4; green = -2; break;
      case "nostalgic": sat = .92f; lift = 8; warm = 12; break;
      case "velvia": sat = 1.4f; con = 1.18f; break;
      case "astia": sat = 1.1f; con = .95f; break;
      case "eterna": sat = .75f; con = .85f; lift = 10; break;
      case "acros": sat = 0; con = 1.15f; break;
      case "monochrome": case "sepia": sat = 0; break;
      case "pro neg": sat = .85f; con = .95f; break;
      default: break;
    }
    sat = Math.max(0f, sat * (1f + k.color * .08f));
    float[] curve = new float[256];
    for (int i = 0; i < 256; i++) {
      float x = i / 255f;
      float s = x * x * (3f - 2f * x);
      float y = x + (s - x) * (con - 1f) * 2f;
      if (x > .5f) y += k.highlight * .05f * (x - .5f) * (1f - x) * 4f;
      else y -= k.shadow * .05f * x * (.5f - x) * 8f;
      curve[i] = c(y * (255f - lift) + lift);
    }
    float rAdd = warm + k.red * 3f, bAdd = -warm + k.blue * 3f;
    if (k.sim.equals("sepia")) { rAdd += 25; bAdd -= 20; }
    for (int i = 0; i < p.length; i++) {
      int r = (p[i] >>> 16) & 255, g = (p[i] >>> 8) & 255, b = p[i] & 255;
      float l = .299f * r + .587f * g + .114f * b;
      float n = k.grain == 0 ? 0 : (rnd.nextFloat() - .5f) * k.grain * 2f;
      p[i] = rgb(curve[c(l + (r - l) * sat + rAdd)] + n,
          curve[c(l + (g - l) * sat + green)] + n,
          curve[c(l + (b - l) * sat + bAdd)] + n);
    }
  }

  /** amount is 0..100; tick animates the optional glitch effects. */
  static void apply(int[] p, int w, int h, int fx, int amount, int tick, Random rnd) {
    if (fx <= 0 || fx >= FX.length || amount <= 0) return;
    int[] s = p.clone();
    float a = Math.min(100, amount) / 100f;
    for (int y = 0; y < h; y++) {
      int jitter = 0;
      if (fx == 5 && ((y + tick * 7) / 12) % 5 == 0) jitter = (int) (a * w * .2f * Math.sin((y + tick) / 9.0));
      if (fx == 7) jitter = rnd.nextInt(1 + (int) (a * 6));
      for (int x = 0; x < w; x++) {
        int i = y * w + x, v = s[y * w + Math.floorMod(x + jitter, w)];
        int r = (v >>> 16) & 255, g = (v >>> 8) & 255, b = v & 255;
        int d = (int) (a * 20);
        if (fx == 1) {
          int n = rnd.nextInt(1 + amount / 3) - amount / 6;
          float boost = 1 + .35f * a;
          v = rgb(r * boost + n, g * boost + n, b * (boost + .08f * a) + n);
        } else if (fx == 2 || fx == 7) {
          int left = s[y * w + Math.max(0, x - d)], right = s[y * w + Math.min(w - 1, x + d)];
          v = (v & 0xFF00FF00) | (left & 0xFF0000) | (right & 0xFF);
          if (fx == 7 && y % 3 == 0) v = 0xFF000000 | ((v >>> 1) & 0x7F7F7F);
        } else if (fx == 3) {
          int mask = (255 << (1 + (int) (a * 5))) & 255;
          v = rgb(r & mask, g & mask, b & mask);
        } else if (fx == 4) {
          v ^= (((x + tick * 3) ^ y) & (int) (a * 255)) * 0x010100;
          v |= 0xFF000000;
        } else if (fx == 6) {
          if (x > 0 && (r + g + b) / 3 < a * 200 && ((y + tick) / 4) % 3 == 0) v = p[i - 1];
        }
        p[i] = v;
      }
    }
  }
}
