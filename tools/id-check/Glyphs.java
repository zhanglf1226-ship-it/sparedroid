import java.util.*;

/** Compare isolated ink components against all supported glyphs, without a target hint. */
final class Glyphs {
  static final String KEYS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-";
  interface Font { int[] raster(char key); }
  static final int SIDE = 80;
  final List<double[]> templates = new ArrayList<>();

  Glyphs(Font font) {
    for (char ch : KEYS.toCharArray())
      templates.add(normalize(font.raster(ch), SIDE, 0, SIDE, 0, SIDE));
  }

  static double[] normalize(int[] pixels, int stride, int x0, int x1, int y0, int y1) {
    int l=x1, r=x0, t=y1, b=y0;
    for (int y=y0; y<y1; y++) for (int x=x0; x<x1; x++) {
      if (pixels[y*stride+x] < 55) continue;
      l=Math.min(l,x); r=Math.max(r,x); t=Math.min(t,y); b=Math.max(b,y);
    }
    if (r-l<1 || b-t<1) return null;
    int w=r-l+1, h=b-t+1;
    double[] f=new double[32*32];
    double scale=30.0/Math.max(w,h);
    for (int i=0; i<f.length; i++) {
      int x=(int)Math.floor((i%32-15.5)/scale+w*.5);
      int y=(int)Math.floor((i/32-15.5)/scale+h*.5);
      if (x>=0 && x<w && y>=0 && y<h) f[i]=Math.min(1,pixels[(t+y)*stride+l+x]/180.0);
    }
    double sum=0;
    for (double v : f) sum+=v*v;
    if (sum==0) return null;
    for (int i=0; i<f.length; i++) f[i]/=Math.sqrt(sum);
    return f;
  }

  String recognize(int[] p, int stride, int left, int right, int top, int bottom) {
    StringBuilder result=new StringBuilder();
    int start=-1, end=-1;
    for (int x=left; x<=right; x++) {
      int ink=0;
      if (x<right) for (int y=top; y<bottom; y++) if (p[y*stride+x]>=55) ink++;
      if (ink>0) {
        if (x==left || x==right-1) return "";
        if (start<0) {
          if (end>=0 && x-end>Math.max(12,(bottom-top)/3)) return "";
          start=x;
        }
      } else if (start>=0) {
        double[] v=normalize(p,stride,start,x,top,bottom);
        if (v==null) return "";
        double best=0, next=0;
        int index=-1;
        for (int j=0;j<templates.size();j++) {
          double[] a=templates.get(j);
          if (a==null) return "";
          double score=0;
          for (int k=0;k<v.length;k++) score+=v[k]*a[k];
          if (score>best) { next=best; best=score; index=j; }
          else next=Math.max(next,score);
        }
        if (best<.92 || best-next<.035) return "";
        result.append(KEYS.charAt(index));
        start=-1;
        end=x;
      }
    }
    return result.toString();
  }
}
