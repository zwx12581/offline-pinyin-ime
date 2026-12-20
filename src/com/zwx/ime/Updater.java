package com.zwx.ime;
import android.content.*;
import android.net.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Model/lexicon updater. PRIVACY HARD RULES:
 *  - Network switch OFF: zero network requests, this class does nothing.
 *  - Switch ON: still nothing happens until user taps "检查模型更新".
 *  - Download ONLY: plain HTTPS GET of a static manifest + static files.
 *    No request body, no POST, no cookies, no account, no device ID,
 *    no input content, no usage habits, no telemetry of any kind.
 *    User-Agent is a fixed generic string (the platform default would
 *    leak Android version + device model, so it is overridden).
 *    Note: as with any download, the server necessarily sees the
 *    connecting IP address and time; nothing else is sent.
 *  - Only whitelisted file names, HTTPS only, GitHub hosts only,
 *    SHA-256 verified, size capped, atomic replace with .bak rollback. */
public class Updater{
    public static final String MODEL_VERSION="lexicon-2026.12.15 / sensevoice-int8-2024-07-17 / hw-makemeahanzi";
    public static final String DEFAULT_MANIFEST_URL=
        "https://github.com/zwx12581/offline-pinyin-ime/releases/download/model-v1/manifest.json";
    private static final Set<String> ALLOWED=new HashSet<>(Arrays.asList(
        "lexicon.tsv.gz","bigram.tsv.gz","english.txt","handwriting.tsv.gz"));
    private static final long MAX_FILE_BYTES=16L*1024*1024;
    public interface Callback{ void onStatus(String s); }

    public static void check(Context ctx,Callback cb){
        // rimeice build: lexicon ships with the APK; online model update would
        // overwrite the rime-ice lexicon with the master lexicon, so it is off.
        if(true){cb.onStatus("Rust版词库随安装包更新，不走在线模型更新");return;}
        SharedPreferences sp=Prefs.sp(ctx);
        if(sp.getBoolean("wifiOnly",true)){
            ConnectivityManager cm=(ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni=cm==null?null:cm.getActiveNetworkInfo();
            if(ni==null||ni.getType()!=ConnectivityManager.TYPE_WIFI){cb.onStatus("仅WiFi更新：当前非WiFi，跳过");return;}
        }
        String url=sp.getString("updateUrl","");
        if(url==null||url.trim().isEmpty())url=DEFAULT_MANIFEST_URL;
        final String manifestUrl=url.trim();
        new Thread(()->{
            try{
                String json=fetchText(manifestUrl);
                JSONObject m=new JSONObject(json);
                String ver=m.optString("version","?");
                String cur=sp.getString("modelVersion",MODEL_VERSION);
                if(ver.equals(cur)){cb.onStatus("已是最新（"+ver+"），未下载文件");return;}
                JSONArray files=m.optJSONArray("files");
                if(files==null||files.length()==0){cb.onStatus("清单无文件，当前已是最新（"+ver+"）");return;}
                for(int i=0;i<files.length();i++){
                    JSONObject f=files.getJSONObject(i);
                    String name=f.getString("name");
                    if(!ALLOWED.contains(name))throw new IOException("不允许的文件："+name);
                    if(!Prefs.lexUpdate(ctx))continue; // 词库更新开关关：跳过词库类文件
                    downloadVerify(ctx,name,f.getString("url"),f.getString("sha256"));
                }
                sp.edit().putString("modelVersion",ver).apply();
                cb.onStatus("模型已更新到 "+ver+"（重启输入法后生效）");
            }catch(Exception e){cb.onStatus("更新失败，已回滚："+e.getMessage());}
        }).start();
    }

    /** Open a download-only HTTPS GET with zero identifying data. */
    private static HttpURLConnection openGet(String url)throws Exception{
        URL u=new URL(url);
        if(!"https".equalsIgnoreCase(u.getProtocol()))throw new IOException("只允许 HTTPS 下载");
        String host=u.getHost()==null?"":u.getHost().toLowerCase(Locale.ROOT);
        if(!(host.equals("github.com")||host.endsWith(".githubusercontent.com")))
            throw new IOException("更新源只允许 GitHub："+host);
        HttpURLConnection c=(HttpURLConnection)u.openConnection();
        c.setRequestMethod("GET");
        c.setDoOutput(false);
        c.setUseCaches(false);
        // Fixed generic UA: no app version, no Android version, no device model.
        c.setRequestProperty("User-Agent","offline-pinyin-ime-updater");
        c.setRequestProperty("Accept","*/*");
        c.setConnectTimeout(10000);
        return c;
    }

    private static String fetchText(String url)throws Exception{
        HttpURLConnection c=openGet(url);
        c.setReadTimeout(30000);
        try(InputStream in=c.getInputStream();ByteArrayOutputStream b=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];int n;long total=0;
            while((n=in.read(buf))>0){
                total+=n; if(total>1024*1024)throw new IOException("清单过大");
                b.write(buf,0,n);
            }
            return b.toString("UTF-8");
        }
    }

    private static void downloadVerify(Context ctx,String name,String url,String sha)throws Exception{
        File dir=ctx.getFilesDir();
        File tmp=new File(dir,name+".tmp"), dst=new File(dir,name), bak=new File(dir,name+".bak");
        HttpURLConnection c=openGet(url);
        c.setReadTimeout(120000);
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        long total=0;
        try(InputStream in=c.getInputStream();OutputStream out=new FileOutputStream(tmp)){
            byte[] buf=new byte[1<<16];int n;
            while((n=in.read(buf))>0){
                total+=n; if(total>MAX_FILE_BYTES){tmp.delete();throw new IOException(name+" 文件过大");}
                out.write(buf,0,n);md.update(buf,0,n);
            }
        }
        StringBuilder hex=new StringBuilder();
        for(byte b:md.digest())hex.append(String.format("%02x",b));
        if(!hex.toString().equalsIgnoreCase(sha)){tmp.delete();throw new IOException(name+" 哈希校验失败");}
        if(dst.exists()){bak.delete();dst.renameTo(bak);}
        if(!tmp.renameTo(dst)){ if(bak.exists())bak.renameTo(dst); throw new IOException(name+" 替换失败，已回滚"); }
    }
}
