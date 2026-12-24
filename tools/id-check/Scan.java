import ai.onnxruntime.*;
import android.graphics.*;
import java.nio.*;
import java.io.*;
import java.util.*;

/**
 * Phone-only diagnostics. No tapping, sending, networking or account authorization. Input is a
 * local frame. Never print images, OCR text or identifiers.
 */
public class Scan {
  static OrtEnvironment env;
  static OrtSession model, english;
  static String[] englishChars;
  static String[] chars;
  static Bitmap img;
  static int W, H;
  static boolean test;
  static String localToken;
  static float confidence;
  static int[] px;

  static void out(String k, int v) {
    System.out.println(k + "=" + v);
  }

  static int c(int x, int y) {
    return px[y * W + x];
  }

  static List<int[]> rows(int x1, int x2, int y1, int y2) {
    List<int[]> res = new ArrayList<>();
    int start = -1, end = -1;
    for (int y = y1; y < y2; y++) {
      int n = 0;
      for (int x = x1; x < x2; x++) if (c(x, y) > 55) n++;
      if (n >= 3 && n < (x2 - x1) * .78) {
        if (start < 0) start = y;
        end = y;
      }
      if (start >= 0 && (y - end >= 8 || y == y2 - 1)) {
        int h = end - start + 1;
        if (h >= 18 && h < 90) res.add(new int[] {start, end + 1});
        start = -1;
      }
    }
    return res;
  }

  static String read(int x1, int x2, int y1, int y2, int pad) throws Exception {
    return read(x1, x2, y1, y2, pad, model, chars, false);
  }

  static String read(int x1, int x2, int y1, int y2, int pad,
                     OrtSession model, String[] chars, boolean wholeRow) throws Exception {
    confidence = 0;
    int left = x2, right = x1, top = y2, bot = y1;
    for (int x = x1; x < x2; x++) {
      int count = 0;
      for (int y = y1; y < y2; y++) if (c(x, y) > 55) count++;
      if (count < 2) continue;
      if (x - left > 0 && x - right > Math.max(30, (y2 - y1) * 0.8)) {
        if (wholeRow) return "";
        break;
      }
      left = Math.min(x, left);
      right = x;
      for (int y = y1; y < y2; y++)
        if (c(x, y) > 55) {
          top = Math.min(top, y);
          bot = Math.max(bot, y);
        }
    }
    if (wholeRow && (left <= x1 || right >= x2 - 1)) return "";
    if (right - left < 10 || bot - top < 12) return "";
    int h = bot - top + 1 + pad * 2;
    int w = (right - left + 1 + pad * 2) * 48 / h;
    if (w > 1200) return "";
    int stride = Math.max(320, ((w + 31) / 32) * 32);
    float[] values = new float[stride * 48 * 3];
    for (int y = 0; y < 48; y++)
      for (int x = 0; x < w; x++) {
        // Sample pixel centres. Preserve thin strokes instead of rounding to one pixel.
        double sx = left - pad + (x + .5) * h / 48 - .5;
        double sy = top - pad + (y + .5) * h / 48 - .5;
        int ix = (int) Math.floor(sx), iy = (int) Math.floor(sy);
        double value = 0;
        for (int yy = iy; yy <= iy + 1; yy++)
          for (int xx = ix; xx <= ix + 1; xx++) {
            if (xx < left || xx > right || yy < top || yy > bot) continue;
            value += Math.min(255, 2 * c(xx, yy))
                * (1 - Math.abs(xx - sx)) * (1 - Math.abs(yy - sy));
          }
        float p = 1f - (float) value / 127.5f;
        for (int i = 0; i < 3; i++) values[(i * 48 + y) * stride + x] = p;
      }
    try (OnnxTensor ten =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(values), new long[] {1, 3, 48, stride});
        OrtSession.Result res =
            model.run(Collections.singletonMap(model.getInputNames().iterator().next(), ten))) {
      float[][] scores = ((float[][][]) res.get(0).getValue())[0];
      DiagnosticGate.Score score = new DiagnosticGate.Score();
      StringBuilder text = new StringBuilder();
      for (float[] row : scores) {
        int best = 0;
        for (int i = 1; i < row.length; i++) if (row[i] > row[best]) best = i;
        if (score.step(best, row[best])) {
          text.append(best <= chars.length ? chars[best - 1] : " ");
        }
      }

      confidence = score.minimum();
      return wholeRow ? text.toString() : text.toString().trim();
    }
  }

  static List<int[]> detect() throws Exception {
    // PP-OCR text detection, on the title and left margin only.
    int w = 608, h = 1024;
    float[] data = new float[3 * w * h];
    float[] mean = {.485f, .456f, .406f}, std = {.229f, .224f, .225f};
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        if (y < 40 || (y > 160 && x > 230)) continue;
        int col = img.getPixel(x * W / w, y * 2);
        for (int ch = 0; ch < 3; ch++)
          data[(ch * h + y) * w + x] = (((col >> (8 * ch)) & 255) / 255f - mean[ch]) / std[ch];
      }
    List<int[]> boxes = new ArrayList<>();
    try (OrtSession detector = env.createSession("det.onnx");
        OnnxTensor ten =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(data), new long[] {1, 3, h, w});
        OrtSession.Result res =
            detector.run(
                Collections.singletonMap(detector.getInputNames().iterator().next(), ten))) {
      float[][] m = ((float[][][][]) res.get(0).getValue())[0][0];
      int[] fifo = new int[w * h];
      for (int j = 0; j < h; j++)
        for (int i = 0; i < w; i++) {
          if (m[j][i] < .38) continue;
          int a = i, b = i, t = j, d = j, k = 0, n = 1;
          fifo[0] = j * w + i;
          m[j][i] = 0;
          while (k < n) {
            int pt = fifo[k++], x = pt % w, y = pt / w;
            a = Math.min(a, x);
            b = Math.max(b, x);
            t = Math.min(t, y);
            d = Math.max(d, y);
            for (int v = Math.max(0, y - 1); v <= Math.min(h - 1, y + 1); v++)
              for (int u = Math.max(0, x - 1); u <= Math.min(w - 1, x + 1); u++)
                if (m[v][u] > .38) {
                  m[v][u] = 0;
                  fifo[n++] = v * w + u;
                }
          }
          if (b - a < 5 || d - t < 5 || d - t > 54) continue;
          int p = Math.max(8, (d - t) * 2);
          boxes.add(
              new int[] {
                Math.max(1, a * W / w - p),
                Math.min(W, b * W / w + p),
                Math.max(75, t * 2 - p),
                d * 2 + p
              });
        }
    }
    return boxes;
  }

  static boolean word(int x, int right, int y, int bottom, String value) throws Exception {
    for (int[] row : rows(x, right, y, bottom)) {
      for (int pad : new int[] {5, 9, 3}) {
        String v = read(x, right, row[0], row[1], pad);
        if (value.equals(v) && confidence > .88) return true;
      }
    }
    return false;
  }

  static boolean exact(String value, String pin) throws Exception {
    byte[] d =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(
                (pin.substring(0, 32) + value).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    StringBuilder hex = new StringBuilder();
    for (byte b : d) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
    return hex.toString().equals(pin.substring(32));
  }

  static Glyphs glyphs;
  static LineMatch line;
  static String candidateValue;
  static boolean lookupRequested;
  static byte[] contactScreen;
  static boolean framePass, candidate;
  static byte[] frameDigest;

  static void compareList(String pin) throws Exception {
    if (!pin.matches("[a-f0-9]{96}") || !word(350, 850, 90, 305, "通讯录")) return;
    out("contacts_title", 1);
    int hits = 0, uncertain = 0, items = 0, complete = 0, footer = 0, top = 0;
    int glyphHits=0, readable=0, combined=0;
    int lineBest=0, lineRows=0;
    candidateValue=null;
    int englishRows = 0, englishHits = 0;
    int plausible = 0, multiple = 0, single = 0;
    for (int[] r : rows(210, 905, 305, 2390)) {
      if (r[1] - r[0] < 29) continue;
      items++;
      String glyph = glyphs == null ? "" : glyphs.recognize(px,W,194,1090,r[0],r[1]);
      boolean glyphHit = !glyph.isEmpty() && exact(glyph,pin);
      if (!glyph.isEmpty()) readable++;
      if (glyphHit) glyphHits++;
      String a = read(194, 1090, r[0], r[1], 5, model, chars, true);
      float prev = confidence;
      if (a.equals("新的朋友")) top = 1;
      if (a.matches("[0-9]+个(朋友|联系人|好友|位朋友)")) footer = 1;
      if (a.matches("[0-9]+位(朋友|联系人|好友)")) footer = 1;
      String b = read(194, 1090, r[0], r[1], 9, model, chars, true);
      float second = confidence;
      if (!a.isEmpty() && a.equals(b) && prev >= .90 && second >= .90) complete++;
      int votes = 0;
      for (int pad : new int[] {1, 3, 5, 7, 9, 11}) {
        String t = read(175, 1060, r[0] - 3, r[1] + 3, pad, model, chars, true);
        if (exact(t, pin)) votes++;
        if (t.matches("[a-zA-Z0-9]+") && pad == 5) plausible++;
      }
      if (votes >= 2) multiple++;
      else if (votes == 1) single++;
      // A single-model match is a veto against declaring a different row unique.
      int enVotes = 0, enStrong = 0;
      String match = glyphHit ? glyph : null;
      for (int pad : new int[] {3, 6, 9}) {
        String name = read(194, 1090, r[0], r[1], pad, english, englishChars, true);
        if (exact(name, pin)) {
          match=name;
          enVotes++;
          if (confidence >= .95) enStrong++;
        }
      }
      if (enVotes > 0) englishRows++;
      if (enStrong == 3) englishHits++;
      boolean primary = exact(a, pin), secondary = exact(b, pin);
      if (primary) match=a;
      if (secondary) match=b;
      if (line!=null && match!=null) {
        candidateValue=match;
        int similarity=line.similarity(match,px,W,r[0],r[1]);
        lineBest=Math.max(lineBest,similarity);
        if (similarity>=95) lineRows++;
      }
      if (glyphHit || primary || secondary || votes != 0 || enVotes != 0) {
        if (DiagnosticGate.sameRow(primary, secondary, votes, prev, second) && enStrong == 3) {
          hits++;
          if (glyphHit) combined++;
        }
        else uncertain++;
      }
    }
    if (glyphs != null) {
      if (line!=null) {
        out("line_similarity",lineBest);
        out("line_rows",lineRows);
      }
      out("glyph_rows", readable);
      out("glyph_hits", glyphHits);
      candidate = hits + uncertain == 1;
      framePass = combined == 1 && DiagnosticGate.uniqueCandidate(hits, uncertain, items, complete);
      out("combined_pass", framePass ? 1 : 0);
      java.security.MessageDigest d=java.security.MessageDigest.getInstance("SHA-256");
      for (int y=305; y<2390; y++)
        for (int x=194; x<1090; x++) d.update((byte)c(x,y));
      frameDigest=d.digest();
    }
    out(
        "screen_candidate",
        DiagnosticGate.uniqueCandidate(hits, uncertain, items, complete)
            ? 1
            : 0);
    out("english_rows", englishRows);
    out("english_hits", englishHits);
    out("plausible", plausible);
    out("multiple", multiple);
    out("single", single);
    out("items", items);
    out("clear", complete);
    out("hits", hits);
    out("uncertain", uncertain);
    out("top", top);
    out("footer", footer);
  }

  // Count magnifiers only in the Contacts toolbar. Never report contact coordinates.
  static void toolbar() throws Exception {
    if (!word(350,850,90,305,"通讯录") || !word(356,550,2390,2650,"通讯录")) return;
    out("contacts_title",1);
    int count=0;
    for (int[] row : rows(850,1185,100,290)) {
      int h=row[1]-row[0];
      if (h<38 || h>86) continue;
      int left=-1;
      for (int x=850;x<=1185;x++) {
        int ink=0;
        if (x<1185) for(int y=row[0];y<row[1];y++) if(c(x,y)>80) ink++;
        if (ink>0 && left<0) left=x;
        if (ink>0 || left<0) continue;
        int w=x-left;
        if (w>25) {
          out("control_w",w); out("control_h",h);
        }
        if (Math.abs(w-h)<=10 && left>850 && x<1185) {
          int ring=0, center=0, handle=0, other=0;
          for(int j=0;j<h;j++) for(int i=0;i<w;i++) {
            if (c(left+i,row[0]+j)<=80) continue;
            double u=(i+.5)/w, v=(j+.5)/h;
            double d=Math.hypot(u-.416,v-.416);
            if (d<.255) center++;
            else if (u>.71 && v>.71 && Math.abs(u-v)<.14) handle++;
            else if (d>.29 && d<.46) ring++;
            else other++;
          }
          out("ring",ring*100/(w*h)); out("center",center*100/(w*h));
          out("handle",handle*100/(w*h)); out("other",other*100/(w*h));
          if (center==0 && ring>.115*w*h && ring<.34*w*h && handle>.014*w*h
              && other<.025*w*h) {
            count++;
            out("icon_x",left+w/2);
            out("icon_y",row[0]+h/2);
          }
        }
        left=-1;
      }
    }
    out("magnifiers",count);
  }

  static void inspect(String mode) throws Exception {
    if (mode.equals("toolbar")) toolbar();
    if (mode.equals("list")) compareList(localToken);
    if (mode.equals("me")) {
      Set<String> menu = new HashSet<>();
      for (int[] r : detect()) {
        if (r[2] < 580 || r[0] < 100 || r[1] > 475) continue;
        for (int pad : new int[] {4, 9}) {
          String value = read(r[0], r[1], r[2], r[3], pad);
          if (confidence > .85 && Arrays.asList(
                  "收藏", "服务", "设置", "表情", "卡包", "视频号", "朋友圈", "支付", "我的服务")
              .contains(value)) menu.add(value);
        }
      }
      out("menu_count", menu.size());
      out("me_page", menu.size() >= 4 && word(958, 1140, 2390, 2650, "我") ? 1 : 0);
    }
    if (mode.equals("tabs")) {
      boolean contacts = word(356, 550, 2390, 2650, "通讯录");
      boolean me = word(958, 1140, 2390, 2650, "我");
      boolean discover = word(676, 844, 2390, 2650, "发现");
      out("contacts", contacts ? 1 : 0);
      out("me", me ? 1 : 0);
      out("discover", discover ? 1 : 0);
      out("tab_ok", contacts && me && discover ? 1 : 0);
    }
  }

  // Concatenated phone-local screencap PNGs. No screenshot or digest is written out.
  static byte[] png(DataInputStream in) throws IOException {
    long magic = in.readLong();
    if (magic != 0x89504e470d0a1a0aL) throw new IOException();
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(buf);
    out.writeLong(magic);
    while (true) {
      int n=in.readInt(), tag=in.readInt();
      if (n<0 || n>16000000-buf.size()) throw new IOException();
      out.writeInt(n);
      out.writeInt(tag);
      byte[] bytes=new byte[n+4];
      in.readFully(bytes);
      out.write(bytes);
      if (tag==0x49454e44) return buf.toByteArray();
    }
  }

  static void burst() throws Exception {
    DataInputStream in = new DataInputStream(System.in);
    byte[] token=new byte[96];
    in.readFully(token);
    localToken=new String(token,java.nio.charset.StandardCharsets.US_ASCII);
    if (glyphs==null) glyphs=new Glyphs(new PhoneFont("atlas.bin"));
    byte[] first=null;
    boolean stable=true;
    int candidates=0, passed=0;
    String lookup=null;
    boolean sameValue=true;
    for(int i=0; i<3; i++) {
      frameDigest=null;
      candidate=framePass=false;
      scan("list",new ByteArrayInputStream(png(in)));
      if (frameDigest==null) throw new IOException();
      if (i==0) first=frameDigest;
      else stable &= Arrays.equals(first,frameDigest);
      if (candidate) candidates++;
      if (i==0) lookup=candidateValue;
      if (lookup==null || !lookup.equals(candidateValue)) sameValue=false;
      if (framePass) passed++;
    }
    out("stable_screen",stable ? 1 : 0);
    out("candidate_frames",candidates);
    out("burst_pass",stable && passed==3 ? 1 : 0);
    if (lookupRequested) out("same_value_frames",sameValue ? 1 : 0);
    if (lookupRequested && stable && sameValue && candidates==3)
      ContactLookup.run(lookup,localToken);
  }

  static void run(String file) throws Exception {
    lookupRequested=file.equals("lookup");
    if (file.equals("line") || lookupRequested) {
      line=new LineMatch(new PhoneFont("atlas.bin"),"metrics.bin");
      burst();
      return;
    }
    if (file.equals("burst")) {
      burst();
      return;
    }
    if (file.equals("list")) {
      // Read 96 ASCII bytes before the PNG, never put the comparison token in argv.
      byte[] token = new byte[96];
      new java.io.DataInputStream(System.in).readFully(token);
      localToken = new String(token, java.nio.charset.StandardCharsets.US_ASCII);
    }
    scan(file,System.in);
  }

  static void scan(String file,InputStream input) throws Exception {
    img = test ? BitmapFactory.decodeFile(file + ".png") : BitmapFactory.decodeStream(input);
    if (img == null || img.getWidth() != 1200 || img.getHeight() != 2670) {
      out("frame", 0);
      return;
    }
    W = img.getWidth();
    H = img.getHeight();
    out("frame", 1);
    px = new int[W * H];
    if (lookupRequested) contactScreen=ContactLookup.pixels(img);
    img.getPixels(px, 0, W, 0, 0, W, H);
    if (file.equals("toolbar")) Arrays.fill(px,W*305,W*2390,0);
    if (!test && file.equals("tabs")) Arrays.fill(px, 0, W * 2390, 0);

    for (int y = 0; y < H; y++) {
      int[] hist = new int[256];
      int bg = 0;
      for (int x = 0; x < W; x++) {
        int g = Color.green(c(x, y));
        if (++hist[g] > hist[bg]) bg = g;
      }
      for (int x = 0; x < W; x++) px[y * W + x] = Math.abs(Color.green(c(x, y)) - bg);
    }
    if (!test && !file.equals("local")) {
      inspect(file);
      img.recycle();
      return;
    }
    List<int[]> boxes = detect();
    img.recycle();
    int titles = 0, labels = 0, menus = 0, header = 0;
    int[] target = null;
    for (int[] r : boxes) {
      int cy = (r[2] + r[3]) / 2, cx = (r[0] + r[1]) / 2;
      if (cy < 320 && cx >= 150 && cx < 950) {
        header++;
        for (int pad : new int[] {4, 8, 12}) {
          String v = read(r[0], r[1], r[2], r[3], pad).replace(" ", "");
          if (confidence > .85
              && Arrays.asList("个人信息", "个人资料", "個人資訊", "個人資料", "PersonalInfo", "MyProfile")
                  .contains(v)) {
            titles++;
            break;
          }
        }
      }
    }
    out("title_boxes", header);
    out("profile", titles);
    for (int[] r : boxes) {
      if (r[0] > 170 || r[1] > 365 || r[2] < 280) continue;
      for (int pad : new int[] {5, 9}) {
        String v = read(r[0], r[1], r[2], r[3], pad);
        if (confidence > .85 && Arrays.asList("ID", "微信号", "微信號", "WeChat ID").contains(v)) {
          labels++;
          target = new int[] {r[2], r[3]};
          break;
        }
        if (confidence > .85
            && Arrays.asList("头像", "名字", "昵称", "更多信息", "拍一拍", "我的二维码", "个性签名").contains(v)) {
          menus++;
          break;
        }
      }
    }
    out("layout_matches", menus);
    out("has_label", labels);
    if (titles != 1 || menus < 2) return;
    int names = 0, ids = 0;
    for (int[] r : rows(22, 290, 305, 2240)) {
      int votes = 0;
      boolean name = false;
      for (int pad : new int[] {3, 6, 10}) {
        String tag = read(22, 290, r[0], r[1], pad);
        if (tag.equals("名字") && confidence > .85) name = true;
        if (tag.equals("ID") && confidence > .85) votes++;
      }
      if (name) names++;
      if (votes >= 2) {
        ids++;
        if (target == null || Math.abs((target[0] + target[1] - r[0] - r[1]) / 2) > 30) labels++;
        target = new int[] {r[0] - 9, r[1] + 9};
      }
    }
    out("name_label", names);
    out("id_label", ids);
    out("labels", labels);
    if (labels != 1 || ids != 1 || names != 1) return;
    String id = null;
    int valid = 0, agree = 0, high = 0;
    int start = 0, end = 0, parts = 0, first = 0, last = 0;
    for (int x = 310; x < 1160; x++) {
      int ink = 0;
      for (int y = target[0]; y < target[1]; y++) if (c(x, y) > 50) ink++;
      if (ink < 2) continue;
      if (x - last > 26) {
        if (last - first > 88) {
          parts++;
          start = first;
          end = last;
        }
        first = x;
      }
      last = x;
    }
    if (last - first > 88) {
      parts++;
      start = first;
      end = last;
    }
    out("parts", parts);
    if (parts != 1 || end > 1145) return;
    int whitespace = 0;
    for (int pad : new int[] {2, 4, 6, 8, 10, 12}) {
      String v = read(start, end + 1, target[0], target[1], pad);
      if (v.contains(" ")) whitespace++;
      if (!DiagnosticGate.validId(v)) continue;
      valid++;
      if (id == null) id = v;
      if (id.equals(v)) agree++;
      if (confidence >= .95) high++;
    }
    out("spaces", whitespace);
    out("agree", agree);
    out("valid", valid);
    out("consistent", agree == 6 ? 1 : 0);
    out("strong", high);
    int enValid = 0, enAgree = 0, enStrong = 0;
    int empty = 0, spaces = 0, other = 0;
    String enId = null;
    for (int pad : new int[] {2, 4, 6, 8, 10, 12}) {
      String value = read(start, end + 1, target[0], target[1], pad, english, englishChars, false);
      if (!DiagnosticGate.validId(value)) {
        if (value.isEmpty()) empty++;
        else if (value.contains(" ")) spaces++;
        else other++;
        continue;
      }
      if (enId == null) enId = value;
      enValid++;
      if (enId.equals(value)) enAgree++;
      if (confidence >= .95) enStrong++;
    }
    out("english_empty", empty);
    out("english_spaces", spaces);
    out("english_other", other);
    out("english_valid", enValid);
    out("english_agree", enAgree);
    out("english_strong", enStrong);
    out("english_pass", DiagnosticGate.quality(enValid, enAgree, enStrong) ? 1 : 0);
    out("same_value", enId != null && enId.equals(id) ? 1 : 0);
    boolean cross = DiagnosticGate.crossCheck(id, agree, enId, enAgree, enStrong);
    out("cross_check", cross ? 1 : 0);
    out("quality_pass", cross && DiagnosticGate.quality(valid, agree, high) ? 1 : 0);
    if (test) out("english_exact", "sample_test123".equals(enId) ? 1 : 0);
    if (test) out("exact", "sample_test123".equals(id) ? 1 : 0);
  }

  public static void main(String[] a) {
    test = a[1].equals("mock");
    try {
      env = OrtEnvironment.getEnvironment();
      OrtSession.SessionOptions op = new OrtSession.SessionOptions();
      op.setIntraOpNumThreads(2);
      op.setInterOpNumThreads(1);
      model = env.createSession(a[0] + "/rec.onnx", op);
      chars = model.getMetadata().getCustomMetadata().get("character").split("\n");
      english = env.createSession(a[0] + "/english.onnx", op);
      englishChars = english.getMetadata().getCustomMetadata().get("character").split("\n");
      if (englishChars.length != 95 && englishChars.length != 436)
        throw new IllegalArgumentException();
      out("english_model", englishChars.length == 95 ? 4 : 5);
      out("ready", 1);
      if (test) for (String n : new String[] {"mock", "dark", "negative"}) run(n);
      else run(a[1]);
      english.close();
      model.close();
      op.close();
      env.close();
      // This utility runs in a dedicated app_process. Avoid native teardown after ART shutdown.
      System.out.flush();
      android.os.Process.killProcess(android.os.Process.myPid());
    } catch (Throwable ex) {
      if (test) ex.printStackTrace();
      out("failed", 1);
      System.out.flush();
      android.os.Process.killProcess(android.os.Process.myPid());
    }
  }
}
