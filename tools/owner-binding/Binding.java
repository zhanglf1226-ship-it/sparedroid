package io.github.tonieeie.sparedroid.ownercheck;

import java.security.*;
import javax.crypto.*;
import java.util.Arrays;

final class Binding {
  static boolean valid(byte[] text) {
    if (text.length<6 || text.length>32) return false;
    for (int i=0;i<text.length;i++) {
      int c=text[i];
      if (c>='A' && c<='Z' || c>='a' && c<='z') continue;
      if (i==0 || !(c>='0' && c<='9' || c=='_' || c=='-')) return false;
    }
    return true;
  }

  static byte[] tag(Key key,byte[] text) throws GeneralSecurityException {
    if (!valid(text)) throw new IllegalArgumentException();
    Mac mac=Mac.getInstance("HmacSHA256");
    mac.init(key);
    mac.update("wechat-owner-v1\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    return mac.doFinal(text);
  }

  static boolean matches(Key key,byte[] stored,byte[] candidate) throws GeneralSecurityException {
    if (stored==null || stored.length!=32 || !valid(candidate)) return false;
    byte[] value=tag(key,candidate);
    try { return MessageDigest.isEqual(stored,value); }
    finally { Arrays.fill(value,(byte)0); }
  }
}
