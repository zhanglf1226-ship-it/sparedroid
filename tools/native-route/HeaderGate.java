import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Structural observations only. No observation here proves account identity. */
final class HeaderGate {
    static boolean acceptsPin(String pin) {
        return pin != null && pin.matches("[0-9a-f]{96}");
    }

    static boolean exact(String value, String pin) throws Exception {
        if (!acceptsPin(pin) || value == null || value.isEmpty()) return false;
        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest((pin.substring(0,32)+value).getBytes(StandardCharsets.UTF_8));
        byte[] expected = new byte[32];
        for (int i=0;i<32;i++) {
            expected[i]=(byte)Integer.parseInt(pin.substring(32+i*2,34+i*2),16);
        }
        return MessageDigest.isEqual(digest,expected);
    }

    static boolean toolbar(int left,int top,int right,int bottom) {
        return left>=0 && right<=1200 && left<right && top>=100 && bottom<=260 && top<bottom;
    }

    static boolean candidate(int roots,int titles,int menus,int editors,boolean truncated) {
        return roots==1 && titles==1 && menus==1 && editors==1 && !truncated;
    }
}
