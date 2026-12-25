import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Default observation is read-only. Explicit profile mode can navigate without sending. */
public class NativeRoute {
    static final String WX="com.tencent.mm";

    static class Frame {
        int roots, nodes, menus, titles, editors, textHeaders, visibleEditors;
        boolean truncated;
        boolean candidate() {
            return HeaderGate.candidate(roots,titles,menus,editors,truncated);
        }
        void visit(AccessibilityNodeInfo node,int depth,String pin) throws Exception {
            if (node==null) return;
            if (++nodes>700 || depth>40) { truncated=true; return; }
            if (!WX.contentEquals(String.valueOf(node.getPackageName()))) return;
            Rect r=new Rect();
            node.getBoundsInScreen(r);
            if (node.isVisibleToUser() && node.isEditable()) {
                visibleEditors++;
                if (r.top>300) editors++;
            }
            if (node.isVisibleToUser() && !node.isEditable() &&
                HeaderGate.toolbar(r.left,r.top,r.right,r.bottom)) {
                if (r.left>=900) {
                    String desc=String.valueOf(node.getContentDescription());
                    if ("更多信息".equals(desc) || "聊天信息".equals(desc) || "Chat info".equals(desc)) menus++;
                } else if (r.left>=135 && r.right<=1030) {
                    CharSequence text=node.getText();
                    if (text!=null && text.length()>0) {
                        textHeaders++;
                        if (HeaderGate.exact(text.toString(),pin)) titles++;
                    }
                }
            }
            for (int i=0;i<node.getChildCount() && !truncated;i++) visit(node.getChild(i),depth+1,pin);
        }
    }
    static Frame observe(UiAutomation ui, String pin) throws Exception {
        Frame f=new Frame();
        Map<Integer,AccessibilityNodeInfo> roots=new HashMap<>();
        AccessibilityNodeInfo active=ui.getRootInActiveWindow();
        if (active!=null && !WX.equals(String.valueOf(active.getPackageName()))) return f;
        if (active!=null) roots.put(active.getWindowId(),active);
        for (AccessibilityWindowInfo w:ui.getWindows()) {
            if (w.getType()!=AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo n=w.getRoot();
            if (n==null || !WX.equals(String.valueOf(n.getPackageName()))) continue;
            AccessibilityNodeInfo old=roots.get(n.getWindowId());
            if (old==null || old.getChildCount()<n.getChildCount()) roots.put(n.getWindowId(),n);
        }
        for (AccessibilityNodeInfo n:roots.values()) {
            n.refresh();
            if (n.getChildCount()==0) continue;
            f.roots++;
            f.visit(n,0,pin);
        }
        return f;
    }

    static void out(String key,int n){ System.out.println(key+"="+n); }
    static void measure(UiAutomation ui,String pin,int seconds) throws Exception {
        int seen=0, withTitle=0, hit=0, menu=0, edit=0, complete=0, consecutive=0, longest=0, many=0;
        int peak=0, visible=0;
        long end=android.os.SystemClock.elapsedRealtime()+seconds*1000L;
        out("ready",1);
        while (android.os.SystemClock.elapsedRealtime()<end) {
            Frame f=observe(ui,pin);
            peak=Math.max(peak,f.nodes);
            if(f.visibleEditors>0) visible++;
            if (f.roots>0) seen++;
            if (f.roots>1) many++;
            if (f.textHeaders>0) withTitle++;
            if (f.titles>0) hit++;
            if (f.menus>0) menu++;
            if (f.editors>0) edit++;
            if (f.candidate()) {
                complete++;
                longest=Math.max(longest,++consecutive);
            } else consecutive=0;
            if (longest>=3) break;
            Thread.sleep(400);
        }
        out("peak_nodes",peak);
        out("visible_editors",visible);
        out("with_tree",seen);
        out("multi_root",many);
        out("header_text",withTitle);
        out("exact_header",hit);
        out("menu",menu);
        out("editor",edit);
        out("joint",complete);
        out("consecutive",longest);
    }
    public static void main(String[] args) {
        try {
            byte[] b=new byte[96];
            new DataInputStream(System.in).readFully(b);
            String pin=new String(b,StandardCharsets.US_ASCII);
            int seconds=Integer.parseInt(args[0]);
            if (!HeaderGate.acceptsPin(pin) || seconds<1 || seconds>150) return;
            if (Looper.getMainLooper()==null) Looper.prepareMainLooper();
            HandlerThread thread=new HandlerThread("header-only");
            thread.start();
            try {
                Class<?> api=UiAutomation.class;
                Object conn=Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance();
                UiAutomation ui=(UiAutomation)api.getConstructor(Looper.class,
                    Class.forName("android.app.IUiAutomationConnection")).newInstance(thread.getLooper(),conn);
                api.getMethod("connect",int.class).invoke(ui,UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
                try {
                    AccessibilityServiceInfo info=ui.getServiceInfo();
                    info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
                    ui.setServiceInfo(info);
                    if(args.length==2 && "profile".equals(args[1])) ProfileCheck.run(ui,pin);
                    else measure(ui,pin,seconds);
                } finally {
                    api.getMethod("disconnect").invoke(ui);
                    out("disconnected",1);
                }
            } finally { thread.quit(); }
        } catch(Throwable e) { out("failed",1); }
        finally {
            System.out.flush();
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }
}
