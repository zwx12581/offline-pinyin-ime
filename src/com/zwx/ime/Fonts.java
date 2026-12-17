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
    /** Non-blocking: returns the parsed font if ready, else system
     *  sans WITHOUT parsing the 2.8MB OTF on the calling (UI) thread.
     *  Cold process + first keyboard show used to parse it inline in
     *  KeyboardView's constructor = seconds of blank lag (2026-12-17
     *  v2.7.18). preload() parses on a background thread; draw paths
     *  call peek() every frame so the real font swaps in when ready. */
    public static Typeface peek(Context c){
        int ch=choice(c);
        synchronized(Fonts.class){
            if(cached!=null&&cachedChoice==ch)return cached;
        }
        switch(ch){
            case 1: return Typeface.SANS_SERIF;
            case 2: return Typeface.SERIF;
            case 3: return Typeface.MONOSPACE;
            default: preload(c); return Typeface.SANS_SERIF;
        }
    }
    private static volatile boolean preloading=false;
    public static void preload(final Context c){
        synchronized(Fonts.class){
            if(cached!=null&&cachedChoice==choice(c))return;
            if(preloading)return; preloading=true;
        }
        final Context app=c.getApplicationContext();
        Thread t=new Thread(()->{
            try{get(app);bold(app);}catch(Throwable ignored){}
            synchronized(Fonts.class){preloading=false;}
        },"font-preload");
        t.setPriority(Thread.MAX_PRIORITY-1); t.start();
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
    public static Typeface boldPeek(Context c){
        Typeface b; synchronized(Fonts.class){b=cachedBold;}
        if(b!=null)return b;
        Typeface base=peek(c);
        // only synthesize bold from the real font; system fallback
        // bold would stick in cache after preload finishes
        synchronized(Fonts.class){
            if(cached!=null&&cachedChoice==choice(c)){
                if(cachedBold==null)cachedBold=Typeface.create(cached,Typeface.BOLD);
                return cachedBold;
            }
        }
        return Typeface.create(base,Typeface.BOLD);
    }
    public static synchronized Typeface bold(Context c){
        if(cachedBold==null)cachedBold=Typeface.create(get(c),Typeface.BOLD);
        return cachedBold;
    }
    public static void apply(View v){
        if(v instanceof TextView)((TextView)v).setTypeface(peek(v.getContext()));
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)apply(g.getChildAt(i));
        }
    }
}
