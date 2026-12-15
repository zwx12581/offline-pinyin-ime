package com.zwx.ime;
import android.content.*;
import android.content.res.Configuration;
public class Prefs{
    public static SharedPreferences sp(Context c){return c.getSharedPreferences("ime",Context.MODE_PRIVATE);}
    public static boolean dark(Context c){
        int mode=sp(c).getInt("theme",0); //0 auto 1 light 2 dark
        if(mode==1)return false; if(mode==2)return true;
        return (c.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
    }
    public static boolean netEnabled(Context c){return sp(c).getBoolean("net",false);} // default OFF
}
