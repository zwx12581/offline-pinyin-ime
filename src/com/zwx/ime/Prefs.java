package com.zwx.ime;
import android.content.*;
import android.content.res.Configuration;
public class Prefs{
    private static volatile SharedPreferences cachedSp;
    public static SharedPreferences sp(Context c){
        SharedPreferences s=cachedSp;
        if(s==null){s=c.getApplicationContext().getSharedPreferences("ime",Context.MODE_PRIVATE);cachedSp=s;}
        return s;
    }
    public static boolean dark(Context c){
        int mode=sp(c).getInt("theme",0); //0 auto 1 light 2 dark
        if(mode==1)return false; if(mode==2)return true;
        return (c.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
    }
    /** Network switch: default ON (user-approved), but a manual choice always wins.
     *  ON alone makes zero requests; only tapping "检查模型更新" downloads. */
    /** Handwriting auto-commit: stop writing for this long and the
     *  top candidate is committed automatically. Default ON, 2s. */
    public static boolean hwAutoCommit(Context c){return sp(c).getBoolean("hwAutoCommit",true);}
    public static int hwAutoDelayMs(Context c){
        int ms=sp(c).getInt("hwAutoDelayMs",2000);
        return Math.max(500,Math.min(4000,ms));
    }
    /** abc key English-prediction toggle: permanent until the user
     *  toggles it back. Written with commit() (synchronous) so a
     *  reboot right after toggling cannot lose it; read on every
     *  KeyboardView creation / IME init. Default off. */
    public static boolean englishAssoc(Context c){
        return sp(c).getBoolean("englishAssoc",false);
    }
    public static void setEnglishAssoc(Context c,boolean on){
        sp(c).edit().putBoolean("englishAssoc",on).commit();
    }
    /** Keyboard skin: 0=跟随系统深/浅色 (default, unchanged look),
     *  1..6 fixed skins (Skin.SKINS). commit() so reboot keeps it. */
    public static int skinId(Context c){
        int id=sp(c).getInt("skin",0);
        return (id>=0&&id<=Skin.SKINS.length)?id:0;
    }
    public static void setSkinId(Context c,int id){
        sp(c).edit().putInt("skin",id).commit();
    }
    public static Skin palette(Context c){
        return Skin.resolve(skinId(c),dark(c));
    }
    /** Lexicon/model update toggles (v2.7.20): persisted, default ON.
     *  They only gate the manual "检查更新" download; nothing is
     *  fetched automatically and input is never uploaded. */
    public static boolean lexUpdate(Context c){return sp(c).getBoolean("lexUpdate",true);}
    public static boolean modelUpdate(Context c){return sp(c).getBoolean("modelUpdate",true);}
    public static boolean netEnabled(Context c){
        SharedPreferences s=sp(c);
        return s.contains("net")?s.getBoolean("net",true):true;
    }
}
