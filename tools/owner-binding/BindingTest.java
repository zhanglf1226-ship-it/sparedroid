package io.github.tonieeie.sparedroid.ownercheck;

import javax.crypto.KeyGenerator;
import java.security.Key;

class BindingTest {
  static byte[] value(String s) { return s.getBytes(java.nio.charset.StandardCharsets.US_ASCII); }
  public static void main(String[] args) throws Exception {
    KeyGenerator g=KeyGenerator.getInstance("HmacSHA256");
    Key k=g.generateKey();
    byte[] input=value("Sample_1O");
    byte[] tag=Binding.tag(k,input);
    assert tag.length==32;
    assert Binding.matches(k,tag,input);
    assert !Binding.matches(g.generateKey(),tag,input);
    assert !Binding.matches(k,new byte[31],input);
    assert !Binding.matches(k,null,input);
    for (String bad:new String[]{"sample_1O","Sample_10","Sample-1O","Sample_1O "," Sample_1O","Sample_1OX"})
      assert !Binding.matches(k,tag,value(bad));
    for (String bad:new String[]{"","123456","A1234","a23456789012345678901234567890123","a2345."})
      assert !Binding.valid(value(bad));
    tag[0]^=1;
    assert !Binding.matches(k,tag,input);
    System.out.println("17 checks passed");
  }
}
