import android.app.UiAutomation;
import android.view.accessibility.AccessibilityNodeInfo;
import android.graphics.Rect;
import android.os.SystemClock;
import java.io.*;
import java.util.*;

/** One user-triggered lookup, no input, conversation text, screenshots or persistent IDs. */
final class ProfileCheck {
    static final String WX="com.tencent.mm";
    static void out(String k,int n){NativeRoute.out(k,n);}
    static boolean focus(String pattern) throws Exception {
        Process proc=new ProcessBuilder("/system/bin/sh","-c",
            "dumpsys window | grep 'mCurrentFocus=' | grep -E -c 'com[.]tencent[.]mm/[^ ]*("+pattern+")'").start();
        BufferedReader br=new BufferedReader(new InputStreamReader(proc.getInputStream()));
        String count=br.readLine();
        return proc.waitFor()==0 && "1".equals(count);
    }
    static boolean wx(AccessibilityNodeInfo n){
        return n!=null && WX.equals(String.valueOf(n.getPackageName()));
    }
    static Rect box(AccessibilityNodeInfo n){
        Rect r=new Rect();n.getBoundsInScreen(r);return r;
    }
    static String str(CharSequence cs){return cs==null?"":cs.toString();}
    static AccessibilityNodeInfo button(AccessibilityNodeInfo n,int limit){
        for(int i=0;i<5 && wx(n);i++,n=n.getParent()){
            Rect r=box(n);
            if(r.isEmpty() || r.height()>limit || r.width()>400) return null;
            if(n.isVisibleToUser() && n.isClickable() && n.isEnabled())return n;
        }
        return null;
    }
    static class Frame {
        final int mode;
        final String pin;
        int window, nodes, editors, titles, avatars, conflicts, menus, labels;
        boolean infoTitle, group, truncated;
        AccessibilityNodeInfo menu;
        Set<AccessibilityNodeInfo> cards=new HashSet<>();
        List<String> ids=new ArrayList<>();
        List<Rect> labelBoxes=new ArrayList<>();
        List<AccessibilityNodeInfo> fields=new ArrayList<>();
        Frame(int m,String p){mode=m;pin=p;}
        void visit(AccessibilityNodeInfo n,int depth) throws Exception {
            if(!wx(n))return;
            if(++nodes>900||depth>42){truncated=true;return;}
            Rect r=box(n);
            if(n.isVisibleToUser() && !r.isEmpty()){
                if(mode==0)chat(n,r);
                if(mode==1 && r.top>=90 && r.bottom<=920 && !n.isEditable())info(n,r);
                if(mode==2 && r.top>=165 && r.bottom<=1040 && !n.isEditable())profile(n,r);
            }
            for(int i=0;i<n.getChildCount()&&!truncated;i++)visit(n.getChild(i),depth+1);
        }
        void chat(AccessibilityNodeInfo n,Rect r) throws Exception {
            if(n.isEditable()){if(r.top>300)editors++;return;}
            if(HeaderGate.toolbar(r.left,r.top,r.right,r.bottom)){
                if(r.left>=900){
                    String d=str(n.getContentDescription());
                    if(d.equals("更多信息")||d.equals("聊天信息")||d.equals("Chat info")){
                        menus++;menu=button(n,180);
                    }
                }else if(r.left>=135 && r.right<=1030){
                    String v=str(n.getText());
                    if(HeaderGate.exact(v,pin))titles++;
                    else if(!v.isEmpty())conflicts++;
                }
            }else if(r.left>=0 && r.right<=210 && r.top>=265 && r.bottom<=2440 &&
                r.width()>=65 && r.width()<=170 && Math.abs(r.width()-r.height())<=12 &&
                str(n.getClassName()).endsWith("ImageView")){
                String a=ProfileGate.avatar(str(n.getContentDescription()));
                if(a!=null){if(HeaderGate.exact(a,pin))avatars++;else conflicts++;}
            }
        }
        void info(AccessibilityNodeInfo n,Rect r) throws Exception {
            for(String v:new String[]{str(n.getText()),str(n.getContentDescription())}){
                if(v.isEmpty())continue;
                if(r.bottom<=280 && (v.equals("聊天信息")||v.equals("Chat Info")))infoTitle=true;
                if(v.contains("群聊")||v.contains("群成员")||v.contains("群公告")||v.startsWith("聊天信息(")
                    ||v.startsWith("聊天信息（")||v.contains("Group Chat")) group=true;
                if(r.top<260||r.bottom>760)continue;
                String a=ProfileGate.avatar(v);
                if(a!=null && !HeaderGate.exact(a,pin))group=true;
                if(HeaderGate.exact(v,pin)||HeaderGate.exact(a,pin)){
                    AccessibilityNodeInfo card=button(n,350);
                    if(card!=null && box(card).top>=250 && box(card).bottom<=780)cards.add(card);
                }
            }
        }
        void profile(AccessibilityNodeInfo n,Rect r){
            fields.add(n);
            for(String v:new String[]{str(n.getText()),str(n.getContentDescription())}){
                if(v.isEmpty())continue;
                String id=ProfileGate.inline(v);
                if(id!=null){ids.add(id);labels++;}
                else if(ProfileGate.label(v)){labelBoxes.add(r);labels++;}
            }
        }
        String id(){
            if(truncated||labels!=1)return null;
            for(Rect row:labelBoxes)for(AccessibilityNodeInfo f:fields){
                Rect b=box(f);
                if(b.left>=row.right && Math.abs(b.centerY()-row.centerY())<22){
                    String v=ProfileGate.value(str(f.getText()));
                    if(v!=null)ids.add(v);
                }
            }
            return ids.size()==1?ids.get(0):null;
        }
    }
    static Frame frame(UiAutomation ui,int mode,String pin) throws Exception {
        Frame f=new Frame(mode,pin);
        AccessibilityNodeInfo n=ui.getRootInActiveWindow();
        if(!wx(n))return f;
        if(!n.refresh())return f;
        f.window=n.getWindowId();
        f.visit(n,0);
        return f;
    }
    static boolean click(UiAutomation ui, AccessibilityNodeInfo b,String page) throws Exception {
        if(b==null || !focus(page) || !b.refresh() || !b.isVisibleToUser() || !b.isEnabled() ||
           !b.isClickable() || !wx(b))return false;
        AccessibilityNodeInfo live=ui.getRootInActiveWindow();
        return wx(live) && live.getWindowId()==b.getWindowId() &&
            b.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }
    static final String CHAT="Chatting", INFO="SingleChatInfoUI|[.]ChatInfoUI", PROFILE="ContactInfoUI|ContactProfileUI|ContactInfoNewUI";
    static void run(UiAutomation ui,String pin) throws Exception {
        boolean opened=false,card=false;
        long start=SystemClock.elapsedRealtime();
        int menu=0,title=0,avatar=0,bad=0,edit=0;
        while(SystemClock.elapsedRealtime()-start<3300){
            Frame f=frame(ui,0,pin);
            menu=Math.max(menu,f.menus);title=Math.max(title,f.titles);
            avatar=Math.max(avatar,f.avatars);bad=Math.max(bad,f.conflicts);edit=Math.max(edit,f.editors);
            if(!f.truncated && ProfileGate.chat(f.menus,f.editors,f.titles,f.avatars,f.conflicts)){
                opened=click(ui,f.menu,CHAT);break;
            }
            Thread.sleep(90);
        }
        out("menu",menu);out("editors",edit);out("titles",title);out("avatar_matches",avatar);
        out("conflicts",bad);out("menu_clicked",opened?1:0);
        if(!opened)return;
        try {
            int titles=0,cards=0,groups=0,info=0;
            for(int i=0;i<9;i++){
                Thread.sleep(170);
                if(!focus(INFO))continue;
                info=1;
                Frame f=frame(ui,1,pin);
                if(f.infoTitle)titles=1;
                cards=Math.max(cards,f.cards.size());
                if(f.group){groups=1;break;}
                if(!f.truncated && ProfileGate.info(f.infoTitle,f.group,f.cards.size())){
                    card=click(ui,f.cards.iterator().next(),INFO);break;
                }
            }
            out("info_window",info);out("info_title",titles);out("group_warning",groups);
            out("owner_cards",cards);out("card_clicked",card?1:0);
            if(!card)return;
            int seen=0, labels=0;
            ProfileGate.Reads reads=new ProfileGate.Reads();
            for(int i=0;i<12;i++){
                Thread.sleep(90);
                if(!focus(PROFILE)){
                    if(seen!=0)break;
                    continue;
                }
                seen=1;
                Frame f=frame(ui,2,pin);
                String id=f.id();
                labels=Math.max(labels,f.labels);
                if(f.labels>1 || f.truncated){reads.conflict=true;break;}
                if(!focus(PROFILE))break;
                reads.add(f.window,id);
                if(reads.passed() || reads.conflict)break;
            }
            out("profile_window",seen);out("id_labels",labels);out("id_reads",reads.count);
            out("id_conflict",reads.conflict?1:0);
            out("id_incomplete",!reads.conflict && reads.count<3?1:0);
            out("id_consistent",reads.passed()?1:0);
        } finally {
            if(card && focus(PROFILE)){ui.performGlobalAction(1);Thread.sleep(450);}
            if(focus(INFO))ui.performGlobalAction(1);
        }
    }
}
