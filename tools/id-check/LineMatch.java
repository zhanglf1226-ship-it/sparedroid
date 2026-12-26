import java.io.*;

/** Auxiliary similarity only. Render the exact on-device OCR hypothesis, never correct it. */
final class LineMatch {
  private final int[][] ink = new int[64][];
  private final float[][] step = new float[64][64];

  LineMatch(Glyphs.Font font, String metrics) throws IOException {
    try (DataInputStream in = new DataInputStream(new FileInputStream(metrics))) {
      for (int i=0; i<64; i++) {
        ink[i]=font.raster(Glyphs.KEYS.charAt(i));
        for (int j=0; j<64; j++) {
          float v=in.readFloat();
          if (!(v>0 && v<=80)) throw new IOException();
          step[i][j]=v;
        }
      }
      if (in.read()!=-1) throw new IOException();
    }
  }

  private static int[] bounds(int[] img,int stride,int x0,int x1,int y0,int y1) {
    int l=x1, r=x0, t=y1, b=y0;
    for (int y=y0;y<y1;y++) for (int x=x0;x<x1;x++) {
      if (img[y*stride+x]<55) continue;
      l=Math.min(x,l); r=Math.max(x,r); t=Math.min(t,y); b=Math.max(b,y);
    }
    if (l<=x0 || r>=x1-1 || r-l<10 || b-t<10) return null;
    return new int[]{l,t,r-l+1,b-t+1};
  }

  int similarity(String text, int[] img, int stride, int top, int bottom) {
    if (text==null || !text.matches("[A-Za-z0-9_-]{2,32}")) return 0;
    int[] actual=bounds(img,stride,194,1090,top,bottom);
    if (actual==null) return 0;
    int width=80*text.length();
    int[] ref=new int[width*80];
    float pen=0;
    for (int i=0;i<text.length();i++) {
      int k=Glyphs.KEYS.indexOf(text.charAt(i));
      for (int y=0;y<80;y++) for (int x=0;x<80;x++) {
        int pos=y*width+Math.round(pen)+x;
        ref[pos]=Math.max(ref[pos],ink[k][y*80+x]);
      }
      if (i+1<text.length()) pen+=step[k][Glyphs.KEYS.indexOf(text.charAt(i+1))];
    }
    int[] expected=bounds(ref,width,0,width,0,80);
    if (expected==null) return 0;
    double ratio=(double)actual[2]*expected[3]/(actual[3]*expected[2]);
    if (ratio<.90 || ratio>1.10) return 0;
    double dot=0,aa=0,bb=0;
    for (int y=0;y<actual[3];y++) for (int x=0;x<actual[2];x++) {
      int rx=expected[0]+(int)((x+.5)*expected[2]/actual[2]);
      int ry=expected[1]+(int)((y+.5)*expected[3]/actual[3]);
      double a=img[(actual[1]+y)*stride+actual[0]+x], b=ref[ry*width+rx];
      dot+=a*b; aa+=a*a; bb+=b*b;
    }
    return (int)Math.round(100*dot/Math.sqrt(aa*bb));
  }
}
