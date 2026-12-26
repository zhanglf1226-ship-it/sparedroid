import android.graphics.Rect;
import android.graphics.Bitmap;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;

/** Read-only, one-shot Android shell lookup. No app input or accessibility settings writes. */
final class ContactLookup {
  private static Rect visible(AccessibilityNodeInfo node, int window) {
    if (node.getWindowId()!=window || !"com.tencent.mm".contentEquals(node.getPackageName())
        || !node.isVisibleToUser()) return null;
    Rect r=new Rect();
    node.getBoundsInScreen(r);
    return r;
  }

  private static boolean title(AccessibilityNodeInfo root) {
    if (root==null || !"com.tencent.mm".contentEquals(root.getPackageName())) return false;
    int n=0, bottom=0, count=0;
    for (AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText("通讯录")) {
      Rect r=visible(node,root.getWindowId());
      if (r!=null) count++;
      if (r!=null && r.top>=2390 && r.centerX()>300 && r.centerX()<600) bottom++;
      if (r!=null && r.top>=90 && r.bottom<=305 && r.centerX()>350 && r.centerX()<850
          && ("通讯录".equals(String.valueOf(node.getText())) ||
              "通讯录".equals(String.valueOf(node.getContentDescription())))) n++;
    }
    Scan.out("contacts_nodes",count);
    Scan.out("contacts_tabs",bottom);
    return n==1;
  }

  static byte[] pixels(Bitmap image) throws Exception {
    if (image==null || image.getWidth()!=1200 || image.getHeight()!=2670) return null;
    java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
    int[] row=new int[1200];
    for(int y=120;y<2390;y++) {
      image.getPixels(row,0,1200,0,y,1200,1);
      for(int pixel:row) {
        digest.update((byte)(pixel>>16));
        digest.update((byte)(pixel>>8));
        digest.update((byte)pixel);
      }
    }
    return digest.digest();
  }

  static boolean sameScreen(Class<?> api,Object session,AccessibilityNodeInfo root) throws Exception {
    if (root==null || !"com.tencent.mm".equals(String.valueOf(root.getPackageName()))
        || Scan.contactScreen==null) return false;
    Bitmap screen=(Bitmap)api.getMethod("takeScreenshot").invoke(session);
    if (screen==null) return false;
    try {
      Bitmap copy=screen.copy(Bitmap.Config.ARGB_8888,false);
      if (copy==null) return false;
      try {
        return java.util.Arrays.equals(Scan.contactScreen,pixels(copy));
      } finally {
        copy.recycle();
      }
    } finally {
      screen.recycle();
    }
  }

  static void run(String value, String pin) throws Exception {
    if (value==null || value.isEmpty() || !Scan.exact(value,pin)) return;
    // UiAutomation's shell constructor is absent from older SDK stubs. Do not fall
    // back to the zero-flag connection which can suspend existing accessibility services.
    Scan.out("lookup_started",1);
    if (Looper.getMainLooper()==null) Looper.prepareMainLooper();
    Class<?> api=Class.forName("android.app.UiAutomation");
    int keep=api.getField("FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES").getInt(null);
    if (keep==0) return;
    Scan.out("keep_services",1);
    Object connection=Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance();
    HandlerThread thread=new HandlerThread("contacts-check");
    thread.start();
    try {
      Object session=api.getConstructor(Looper.class,Class.forName("android.app.IUiAutomationConnection"))
          .newInstance(thread.getLooper(),connection);
      Scan.out("lookup_ready",1);
      api.getMethod("connect",int.class).invoke(session,keep);
      try {
        Scan.out("lookup_connected",1);
        Thread.sleep(450);
        AccessibilityNodeInfo root=(AccessibilityNodeInfo)api.getMethod("getRootInActiveWindow").invoke(session);
        Scan.out("wechat_root",root!=null && "com.tencent.mm".equals(String.valueOf(root.getPackageName())) ? 1:0);
        boolean verified=title(root);
        Scan.out("lookup_title",verified?1:0);
        boolean unchanged=sameScreen(api,session,root);
        Scan.out("screen_unchanged",unchanged?1:0);
        if (!unchanged) return;
        Scan.out("has_children",root.getChildCount()>0?1:0);
        int window=root.getWindowId();
        int search=0;
        for (AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText("搜索")) {
          Rect r=visible(node,window);
          if (r!=null && r.left>=850 && r.top>=90 && r.bottom<=305 &&
              ("搜索".equals(String.valueOf(node.getContentDescription())) ||
               "搜索".equals(String.valueOf(node.getText())))) search++;
        }
        int exact=0, partial=0;
        List<AccessibilityNodeInfo> found=root.findAccessibilityNodeInfosByText(value);
        for (AccessibilityNodeInfo node:found) {
          Rect r=visible(node,window);
          if (r==null || r.top<305 || r.bottom>2390) continue;
          if (value.equals(String.valueOf(node.getText()))) exact++;
          else partial++;
        }
        AccessibilityNodeInfo after=(AccessibilityNodeInfo)api.getMethod("getRootInActiveWindow").invoke(session);
        if (!sameScreen(api,session,after) || after.getWindowId()!=window) return;
        Scan.out("search_controls",search);
        Scan.out("visible_exact",exact);
        Scan.out("visible_other",partial);
      } finally {
        api.getMethod("disconnect").invoke(session);
        Scan.out("lookup_disconnected",1);
      }
    } finally {
      thread.quit();
    }
  }
}
