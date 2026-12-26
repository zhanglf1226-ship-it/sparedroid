package io.github.tonieeie.sparedroid.ownercheck;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.security.keystore.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.security.*;
import java.util.Arrays;
import javax.crypto.KeyGenerator;

public final class LocalOwner extends Activity {
  private static final String ALIAS="device-owner-v1";
  private final byte[] buffer=new byte[32];
  private byte[] first;
  private int size;
  private boolean upper, bound, waiting, editing;
  private LinearLayout page;
  private TextView hint, dots;
  private File file;

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    file=new File(getNoBackupFilesDir(),"owner.v1");
    ScrollView scroll=new ScrollView(this);
    page=new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    int pad=(int)(16*getResources().getDisplayMetrics().density);
    page.setPadding(pad,pad,pad,pad);
    scroll.addView(page);
    setContentView(scroll);
    home("");
  }

  private TextView label(String text,int sp) {
    TextView v=new TextView(this);
    v.setTextSize(sp);
    v.setText(text);
    v.setPadding(0,10,0,10);
    page.addView(v);
    return v;
  }

  private void button(LinearLayout parent,String text,Runnable job) {
    Button b=new Button(this);
    b.setText(text);
    b.setAllCaps(false);
    b.setPadding(0,0,0,0);
    b.setFilterTouchesWhenObscured(true);
    b.setOnClickListener(v -> job.run());
    if (parent==page) parent.addView(b);
    else parent.addView(b,new LinearLayout.LayoutParams(0,-2,1));
  }

  private void wipe() {
    Arrays.fill(buffer,(byte)0);
    size=0;
    if (first!=null) Arrays.fill(first,(byte)0);
    first=null;
    editing=false;
    upper=false;
  }

  private KeyStore store() throws Exception {
    KeyStore k=KeyStore.getInstance("AndroidKeyStore");
    k.load(null);
    return k;
  }

  private void home(String message) {
    wipe();
    page.removeAllViews();
    label("主人 ID 本机核对",24);
    label("仅供本机核对，不控制微信，不启用发送。",16);
    if (!message.isEmpty()) label(message,18);
    bound=file.exists();
    try {
      if (bound!=store().containsAlias(ALIAS) || (bound && file.length()!=32))
        throw new IOException();
    } catch (Exception e) {
      label("本机记录不可用。无法验证或覆盖，请核实后在系统设置中清除此工具的数据。",16);
      return;
    }
    label(bound?"已有本机基准，尚未关联微信会话。":"未录入。请用主人的微信号，不要用机器人小号、昵称或备注。",17);
    KeyguardManager km=getSystemService(KeyguardManager.class);
    if (!km.isDeviceSecure()) label("本机未设置系统锁屏凭据，能操作本机的人也能录入。",15);
    button(page,bound?"核对已保存的微信号":"录入主人微信号",() -> {
      if (!km.isDeviceSecure()) { keyboard(); return; }
      Intent intent=km.createConfirmDeviceCredentialIntent("主人 ID 本机核对","请验证手机锁屏凭据");
      if (intent==null) { home("未能启动系统验证"); return; }
      waiting=true;
      startActivityForResult(intent,71);
    });
    label("更换或删除基准时，在安卓应用设置中仅清除此工具的数据。勿清除微信或 SpareDroid 数据。",15);
  }

  @Override protected void onActivityResult(int request,int result,Intent data) {
    super.onActivityResult(request,result,data);
    if (request!=71 || !waiting) return;
    waiting=false;
    if (result==RESULT_OK) keyboard(); else home("已取消");
  }

  private void keyboard() {
    editing=true;
    page.removeAllViews();
    label(bound?"核对主人微信号":first==null?"输入主人微信号":"再次输入同一个微信号",21);
    hint=label("区分大小写。仅支持字母开头的 6–32 位字母、数字、下划线和短横线。",15);
    dots=label("",19);
    redraw();
    for (String row:new String[]{"1234567890","qwertyuiop","asdfghjkl","zxcvbnm_-"}) {
      LinearLayout keys=new LinearLayout(this);
      page.addView(keys);
      for (char ch:row.toCharArray()) {
        char key=upper?Character.toUpperCase(ch):ch;
        button(keys,String.valueOf(key),() -> {
          if (size==buffer.length) { hint.setText("已达长度上限"); return; }
          buffer[size++]=(byte)key;
          redraw();
        });
      }
    }
    LinearLayout tools=new LinearLayout(this);
    page.addView(tools);
    button(tools,upper?"切到小写":"切到大写",() -> { upper=!upper; keyboard(); });
    button(tools,"退格",() -> { if (size>0) buffer[--size]=0; redraw(); });
    button(page,bound?"本机比对":first==null?"下一步":"保存本机基准",this::submit);
    button(page,"取消",() -> home("已取消"));
  }

  private void redraw() {
    dots.setText("已输入 "+size+" 位");
  }

  private void submit() {
    if (!editing) return;
    byte[] entry=Arrays.copyOf(buffer,size);
    try {
      if (!Binding.valid(entry)) { hint.setText("格式不符，请核对微信号。"); return; }
      if (!bound && first==null) {
        first=entry.clone();
        Arrays.fill(buffer,(byte)0);
        size=0;
        upper=false;
        keyboard();
        return;
      }
      KeyStore ks=store();
      if (bound) {
        byte[] tag=new byte[32];
        try (DataInputStream in=new DataInputStream(new FileInputStream(file))) {
          in.readFully(tag);
          if (in.read()!=-1) throw new IOException();
        }
        boolean ok=Binding.matches(ks.getKey(ALIAS,null),tag,entry);
        home(ok?"与本机基准一致。尚未验证微信会话。":"不一致，原基准保持不变。");
        return;
      }
      if (!MessageDigest.isEqual(first,entry)) { home("两次输入不同，未保存。"); return; }
      if (file.exists() || ks.containsAlias(ALIAS)) { home("已有记录，未覆盖。"); return; }
      KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore");
      gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN)
          .setDigests(KeyProperties.DIGEST_SHA256).build());
      Key key=gen.generateKey();
      byte[] tag=Binding.tag(key,entry);
      if (!file.createNewFile()) throw new IOException();
      try (FileOutputStream out=new FileOutputStream(file)) {
        out.write(tag);
        out.getFD().sync();
      }
      home("已保存本机基准。请重新核对一次。");
    } catch (Exception e) { home("操作失败，不能确认绑定。"); }
    finally { Arrays.fill(entry,(byte)0); }
  }

  @Override protected void onPause() {
    if (editing) home("已清空临时输入。");
    super.onPause();
  }
}
