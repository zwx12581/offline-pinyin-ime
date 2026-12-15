package com.zwx.ime;
import android.content.Context;
import android.security.keystore.*;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Local-only password vault. Entries JSON encrypted with AES-256-GCM,
 *  key in Android Keystore (never leaves device, requires user auth when
 *  biometric/PIN enrolled). Stored as vault.dat = base64(iv):base64(ciphertext).
 *  No network, no plaintext on disk. */
public class Vault{
    public static class Entry{
        public String site="",username="",password="",note="";
        public long updated=0;
        JSONObject toJson()throws Exception{JSONObject o=new JSONObject();o.put("s",site);o.put("u",username);o.put("p",password);o.put("n",note);o.put("t",updated);return o;}
        static Entry fromJson(JSONObject o){Entry e=new Entry();e.site=o.optString("s");e.username=o.optString("u");e.password=o.optString("p");e.note=o.optString("n");e.updated=o.optLong("t");return e;}
    }
    private static final String ALIAS="zwx_ime_vault_key";
    private final Context ctx;
    public Vault(Context c){ctx=c.getApplicationContext();}
    private File file(){return new File(ctx.getFilesDir(),"vault.dat");}
    public boolean exists(){return file().exists();}
    private SecretKey key()throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))return ((KeyStore.SecretKeyEntry)ks.getEntry(ALIAS,null)).getSecretKey();
        KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        KeyGenParameterSpec.Builder b=new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256);
        // Require device unlock / biometric for key use when a secure lock exists.
        try{
            android.app.KeyguardManager km=(android.app.KeyguardManager)ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if(km!=null&&km.isDeviceSecure()){
                b.setUserAuthenticationRequired(true);
                if(android.os.Build.VERSION.SDK_INT>=30)
                    b.setUserAuthenticationParameters(120,KeyProperties.AUTH_BIOMETRIC_STRONG|KeyProperties.AUTH_DEVICE_CREDENTIAL);
                else b.setUserAuthenticationValidityDurationSeconds(120);
            }
        }catch(Exception ignored){}
        kg.init(b.build());
        return kg.generateKey();
    }
    public List<Entry> load()throws Exception{
        List<Entry> out=new ArrayList<>();
        if(!exists())return out;
        String raw=new String(readAll(file()),StandardCharsets.UTF_8).trim();
        String[] parts=raw.split(":");
        byte[] iv=Base64.decode(parts[0],Base64.NO_WRAP);
        byte[] ct=Base64.decode(parts[1],Base64.NO_WRAP);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,iv));
        String json=new String(c.doFinal(ct),StandardCharsets.UTF_8);
        JSONArray arr=new JSONArray(json);
        for(int i=0;i<arr.length();i++)out.add(Entry.fromJson(arr.getJSONObject(i)));
        return out;
    }
    public void save(List<Entry> entries)throws Exception{
        JSONArray arr=new JSONArray();
        for(Entry e:entries)arr.put(e.toJson());
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key());
        byte[] iv=c.getIV();
        byte[] ct=c.doFinal(arr.toString().getBytes(StandardCharsets.UTF_8));
        String raw=Base64.encodeToString(iv,Base64.NO_WRAP)+":"+Base64.encodeToString(ct,Base64.NO_WRAP);
        File tmp=new File(ctx.getFilesDir(),"vault.tmp");
        try(FileOutputStream fos=new FileOutputStream(tmp)){fos.write(raw.getBytes(StandardCharsets.UTF_8));}
        if(!tmp.renameTo(file())){try(FileOutputStream fos=new FileOutputStream(file())){fos.write(raw.getBytes(StandardCharsets.UTF_8));}tmp.delete();}
    }
    private byte[] readAll(File f)throws IOException{
        try(FileInputStream in=new FileInputStream(f);ByteArrayOutputStream bos=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];int n;while((n=in.read(buf))>0)bos.write(buf,0,n);return bos.toByteArray();
        }
    }
}
