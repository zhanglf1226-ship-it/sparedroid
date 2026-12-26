import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Arrays;

/** JVM-only isolated glyph checks. No Android or device access. */
final class GlyphsTest {
  static int[] render(char key) {
    BufferedImage image = new BufferedImage(80, 80, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 48));
    g.drawString(String.valueOf(key), 8, 57);
    g.dispose();
    int[] pixels = image.getRGB(0, 0, 80, 80, null, 0, 80);
    for (int i = 0; i < pixels.length; i++) pixels[i] &= 255;
    return pixels;
  }

  public static void main(String[] args) {
    Glyphs g = new Glyphs(GlyphsTest::render);
    int[] p = render('B');
    assert "B".equals(g.recognize(p,80,0,80,0,80));
    assert !"B".equals(g.recognize(render('b'),80,0,80,0,80));
    assert !"O".equals(g.recognize(render('0'),80,0,80,0,80));
    Glyphs ambiguous = new Glyphs(key -> render('B'));
    assert ambiguous.recognize(p,80,0,80,0,80).isEmpty();
    p[80] = 255;
    assert g.recognize(p,80,0,80,0,80).isEmpty();
    Arrays.fill(p,0);
    assert g.recognize(p,80,0,80,0,80).isEmpty();
    System.out.println("6 glyph checks passed");
  }
}
