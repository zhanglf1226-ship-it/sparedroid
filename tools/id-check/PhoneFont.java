import java.io.*;

/** Raw grayscale templates from the public system font, not any contact or user data. */
final class PhoneFont implements Glyphs.Font {
  private final byte[] data = new byte[Glyphs.KEYS.length()*Glyphs.SIDE*Glyphs.SIDE];

  PhoneFont(String path) throws IOException {
    try (DataInputStream in = new DataInputStream(new FileInputStream(path))) {
      in.readFully(data);
      if (in.read() != -1) throw new IOException();
    }
  }

  public int[] raster(char key) {
    int[] p = new int[Glyphs.SIDE*Glyphs.SIDE];
    int offset = Glyphs.KEYS.indexOf(key)*p.length;
    for (int i=0; i<p.length; i++) p[i]=data[offset+i]&255;
    return p;
  }
}
