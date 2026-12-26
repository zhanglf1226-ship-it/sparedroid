import java.io.*;
import java.nio.file.*;

/** Synthetic rows only. Pass an isolated fixture directory from line_fixtures.py. */
final class LineMatchTest {
  public static void main(String[] args) throws Exception {
    Path root=Paths.get(args[0]);
    LineMatch metric=new LineMatch(new PhoneFont(root.resolve("atlas.bin").toString()),
        root.resolve("metrics.bin").toString());
    for (int i=0;i<8;i++) {
      byte[] bytes=Files.readAllBytes(root.resolve("row"+i));
      int[] pixels=new int[bytes.length];
      for (int j=0;j<bytes.length;j++) pixels[j]=bytes[j]&255;
      int score=metric.similarity("Test1234",pixels,1200,0,100);
      if (i==0) assert score>=95;
      if (i==1 || i>=6) assert score>0;
      if (i>=2 && i<=5) assert score<95;
      assert metric.similarity("Test 1234",pixels,1200,0,100)==0;
    }
    System.out.println("8 line cases passed");
  }
}
