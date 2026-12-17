package com.zwx.ime;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** Font selection (v2.3): 0=embedded Noto Sans CJK SC subset (default,
 *  immune to HyperOS/MIUI theme fonts), 1=system sans (follows theme),
 *  2=system serif, 3=system monospace. Choice stored in prefs "fontChoice",
 *  size scale in "fontScale" (percent). reload() after settings change. */
public class Fonts{
    private static Typeface cached,cachedBold;
    private static int cachedChoice=-1;
    public static int choice(Context c){return Prefs.sp(c).getInt("fontChoice",0);}
    public static synchronized void reload(){cached=null;cachedBold=null;cachedChoice=-1;}
    /** Pick up a settings change WITHOUT dropping the parsed font:
     *  onStartInput used to call reload() every show, so the first
     *  frame re-parsed the 2.8MB embedded OTF on the UI thread
     *  (1-2s keyboard-appear lag, 2026-12-17). Only a real choice
     *  change invalidates the cache. */
    public static synchronized void reloadIfChanged(Context c){
        if(cached!=null&&cachedChoice==choice(c))return;
        reload();
    }
    public static synchronized Typeface get(Context c){
        int ch=choice(c);
        if(cached!=null&&cachedChoice==ch)return cached;
        cachedChoice=ch;cachedBold=null;
        switch(ch){
            case 1: cached=Typeface.SANS_SERIF;break;
            case 2: cached=Typeface.SERIF;break;
            case 3: cached=Typeface.MONOSPACE;break;
            default:
                try{cached=Typeface.createFromAsset(c.getAssets(),"font.otf");}
                catch(Exception e){cached=Typeface.SANS_SERIF;}
        }
        return cached;
    }
    public static synchronized Typeface bold(Context c){
        if(cachedBold==null)cachedBold=Typeface.create(get(c),Typeface.BOLD);
        return cachedBold;
    }
    public static void apply(View v){
        if(v instanceof TextView)((TextView)v).setTypeface(get(v.getContext()));
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)apply(g.getChildAt(i));
        }
    }
}
