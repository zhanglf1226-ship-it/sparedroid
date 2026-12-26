import java.util.regex.*;

final class ProfileGate {
    static final class Reads {
        private String first;
        private int window;
        int count;
        boolean conflict;
        void add(int current,String value) {
            if(value==null || conflict)return;
            if(count==0){ first=value; window=current; }
            if(window!=current || !first.equals(value)){ conflict=true; return; }
            count++;
        }
        boolean passed(){return count>=3 && !conflict;}
    }

    static boolean chat(int menus,int editors,int exactTitles,int exactAvatars,int conflicts) {
        return menus==1 && editors==1 && conflicts==0 &&
            (exactTitles==1 || exactTitles==0 && exactAvatars>0);
    }
    static boolean info(boolean title,boolean group,int candidates) {
        return title && !group && candidates==1;
    }
    static boolean label(String v) {
        return v.matches("(?i)(微信号|微信ID|WeChat ID|ID)\\s*[:：]?");
    }
    static String value(String v) {
        return v.matches("[a-zA-Z][a-zA-Z0-9_-]{5,31}") ? v : null;
    }
    static String inline(String v) {
        Matcher m=Pattern.compile("(?i)^(微信号|微信ID|WeChat ID|ID)\\s*[:：]\\s*(\\S+)$").matcher(v);
        return m.matches()?value(m.group(2)):null;
    }
    static String avatar(String v) {
        for(String suffix:new String[]{"头像","'s profile photo"," profile photo"})
            if(v.endsWith(suffix) && v.length()>suffix.length())
                return v.substring(0,v.length()-suffix.length()).trim();
        return null;
    }
}
