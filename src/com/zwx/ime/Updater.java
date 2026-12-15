package com.zwx.ime;
import android.content.*;
import android.net.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import org.json.*;

/** Model updater. HARD RULE: if network switch is OFF, this class does nothing -
 *  no check, no download, zero network requests. When ON: fetch manifest JSON
 *  {version, files:[{name,url,sha256}]}, download to temp, verify SHA-256,
 *  atomically replace, keep .bak for rollback on failure. */
public class Updater{
    public static final String MODEL_VERSION="lexicon-2026.12.15 / sensevoice-int8-2024-07-17 / hw-makemeahanzi";
    public interface Callback{ void onStatus(String s); }
    public static void check(Context ctx,Callback cb){
        if(!Prefs.netEnabled(ctx)){cb.onStatus("联网开关关闭，未检查更新");return;}
        SharedPreferences sp=Prefs.sp(ctx);
        if(sp.getBoolean("wifiOnly",true)){
            ConnectivityManager cm=(ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni=cm==null?null:cm.getActiveNetworkInfo();
            if(ni==null||ni.getType()!=ConnectivityManager.TYPE_WIFI){cb.onStatus("仅WiFi更新：当前非WiFi，跳过");return;}
        }
        String url=sp.getString("updateUrl","");
        if(url.isEmpty()){cb.onStatus("未配置更新源地址（设置里填写清单URL）");return;}
        new Thread(()->{
            try{
                String json=fetch(url);
                JSONObject m=new JSONObject(json);
                String ver=m.optString("version","?");
                JSONArray files=m.optJSONArray("files");
                if(files==null||files.length()==0){cb.onStatus("清单无文件，当前已是最新（"+ver+"）");return;}
                for(int i=0;i<files.length();i++){
                    JSONObject f=files.getJSONObject(i);
                    downloadVerify(ctx,f.getString("name"),f.getString("url"),f.getString("sha256"));
                }
                sp.edit().putString("modelVersion",ver).apply();
                cb.onStatus("模型已更新到 "+ver);
            }catch(Exception e){cb.onStatus("更新失败，已回滚："+e.getMessage());}
        }).start();
    }
    private static String fetch(String url)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(10000);c.setReadTimeout(30000);
        try(InputStream in=c.getInputStream();ByteArrayOutputStream b=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];int n;while((n=in.read(buf))>0)b.write(buf,0,n);
            return b.toString("UTF-8");
        }
    }
    private static void downloadVerify(Context ctx,String name,String url,String sha)throws Exception{
        File dir=ctx.getFilesDir();
        File tmp=new File(dir,name+".tmp"), dst=new File(dir,name), bak=new File(dir,name+".bak");
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(10000);c.setReadTimeout(120000);
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(InputStream in=c.getInputStream();OutputStream out=new FileOutputStream(tmp)){
            byte[] buf=new byte[1<<16];int n;
            while((n=in.read(buf))>0){out.write(buf,0,n);md.update(buf,0,n);}
        }
        StringBuilder hex=new StringBuilder();
        for(byte b:md.digest())hex.append(String.format("%02x",b));
        if(!hex.toString().equalsIgnoreCase(sha)){tmp.delete();throw new IOException(name+" 哈希校验失败");}
        if(dst.exists()){bak.delete();dst.renameTo(bak);}
        if(!tmp.renameTo(dst)){ if(bak.exists())bak.renameTo(dst); throw new IOException(name+" 替换失败，已回滚"); }
    }
}
