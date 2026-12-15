package com.zwx.ime;
import android.app.*;
import android.content.*;
import android.hardware.biometrics.*;
import android.os.*;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.concurrent.Executors;

/** Password vault UI: biometric / device-PIN unlock, then list/add/edit/delete.
 *  Pick mode (from keyboard password field): tap entry -> fill via ImeService callback.
 *  Local only, never network. */
public class VaultActivity extends Activity{
    public static java.util.function.Consumer<String> fillCallback;
    private Vault vault;
    private List<Vault.Entry> entries=new ArrayList<>();
    private LinearLayout root;
    private boolean pick=false;
    protected void onCreate(Bundle b){
        super.onCreate(b);
        vault=new Vault(this);
        pick=getIntent().getBooleanExtra("pick",false);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(40,40,40,40);
        ScrollView sv=new ScrollView(this);sv.addView(root);Fonts.apply(sv);setContentView(sv);
        TextView t=new TextView(this);t.setText(pick?"选择要填充的密码":"本地密码库");t.setTextSize(22);root.addView(t);
        TextView s=new TextView(this);s.setText("只存本机 · Keystore 加密 · 不联网不同步");root.addView(s);
        authenticate();
    }
    private void authenticate(){
        KeyguardManager km=(KeyguardManager)getSystemService(KEYGUARD_SERVICE);
        if(km==null||!km.isDeviceSecure()){
            new AlertDialog.Builder(this).setTitle("未设置锁屏密码")
                .setMessage("密码库需要先在系统设置里设置锁屏 PIN/指纹，才能安全隔离保存。设置后再回来。")
                .setPositiveButton("知道了",(d,w)->finish()).show();
            return;
        }
        if(Build.VERSION.SDK_INT>=28){
            BiometricPrompt.Builder bb=new BiometricPrompt.Builder(this)
                .setTitle("解锁密码库").setSubtitle("验证指纹或锁屏密码");
            if(Build.VERSION.SDK_INT>=30)bb.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG|BiometricManager.Authenticators.DEVICE_CREDENTIAL);
            else bb.setDeviceCredentialAllowed(true);
            bb.build().authenticate(new CancellationSignal(),Executors.newSingleThreadExecutor(),
                new BiometricPrompt.AuthenticationCallback(){
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r){runOnUiThread(()->unlock());}
                    public void onAuthenticationError(int code,CharSequence msg){runOnUiThread(()->{toast("已取消");finish();});}
                });
        }else{
            Intent i=km.createConfirmDeviceCredentialIntent("解锁密码库","");
            if(i!=null)startActivityForResult(i,7);else unlock();
        }
    }
    protected void onActivityResult(int req,int res,Intent data){
        if(req==7){if(res==RESULT_OK)unlock();else finish();}
    }
    private void unlock(){
        try{entries=vault.load();}
        catch(Exception e){toast("解密失败："+e.getMessage());finish();return;}
        render();
    }
    private void render(){
        while(root.getChildCount()>2)root.removeViewAt(2);
        if(entries.isEmpty()){
            TextView tv=new TextView(this);tv.setText("暂无保存的账号，点下面「添加账号」手动录入。");root.addView(tv);
        }
        for(int ii=0;ii<entries.size();ii++){final int i=ii;
            Vault.Entry e=entries.get(i);
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(24,20,24,20);
            TextView a=new TextView(this);a.setText(e.site.isEmpty()?"（未命名）":e.site);a.setTextSize(18);row.addView(a);
            TextView u=new TextView(this);u.setText(e.username);row.addView(u);
            TextView pw=new TextView(this);pw.setText("••••••••");row.addView(pw);
            LinearLayout btns=new LinearLayout(this);btns.setOrientation(LinearLayout.HORIZONTAL);
            if(pick){
                Button fill=new Button(this);fill.setText("填充密码");
                fill.setOnClickListener(v->{
                    if(fillCallback!=null)fillCallback.accept(e.password);
                    fillCallback=null;finish();
                });
                btns.addView(fill);
                Button fillU=new Button(this);fillU.setText("填充账号");
                fillU.setOnClickListener(v->{
                    if(fillCallback!=null)fillCallback.accept(e.username);
                    fillCallback=null;finish();
                });
                btns.addView(fillU);
            }else{
                Button show=new Button(this);show.setText("显示");
                show.setOnClickListener(v->pw.setText(pw.getText().toString().startsWith("•")?e.password:"••••••••"));
                btns.addView(show);
                Button edit=new Button(this);edit.setText("修改");
                edit.setOnClickListener(v->editDialog(i));
                btns.addView(edit);
                Button del=new Button(this);del.setText("删除");
                del.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("删除这条？")
                    .setMessage(e.site+" / "+e.username)
                    .setPositiveButton("删除",(d,w)->{entries.remove(i);persist();render();})
                    .setNegativeButton("取消",null).show());
                btns.addView(del);
            }
            row.addView(btns);
            root.addView(row);
        }
        if(!pick){
            Button add=new Button(this);add.setText("＋ 添加账号");
            add.setOnClickListener(v->editDialog(-1));
            root.addView(add);
        }
        Fonts.apply(root);
    }
    private void editDialog(int idx){
        Vault.Entry e=idx>=0?entries.get(idx):new Vault.Entry();
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(48,24,48,8);
        EditText site=field(form,"网站/应用（如 github.com）",e.site,false);
        EditText user=field(form,"账号",e.username,false);
        EditText pass=field(form,"密码",e.password,true);
        EditText note=field(form,"备注（可选）",e.note,false);
        new AlertDialog.Builder(this).setTitle(idx>=0?"修改账号":"添加账号").setView(form)
            .setPositiveButton("保存",(d,w)->{
                e.site=site.getText().toString().trim();
                e.username=user.getText().toString().trim();
                e.password=pass.getText().toString();
                e.note=note.getText().toString().trim();
                e.updated=System.currentTimeMillis();
                if(idx<0)entries.add(e);
                persist();render();
            })
            .setNegativeButton("取消",null).show();
    }
    private EditText field(LinearLayout form,String hint,String val,boolean password){
        EditText et=new EditText(this);et.setHint(hint);et.setText(val);
        if(password)et.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(et);return et;
    }
    private void persist(){
        try{vault.save(entries);toast("已加密保存");}
        catch(Exception ex){toast("保存失败："+ex.getMessage());}
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
}
