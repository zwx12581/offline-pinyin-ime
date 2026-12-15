package com.zwx.ime;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** Embedded font (Noto Sans CJK SC subset, SIL OFL 1.1, see assets/FONT-LICENSE.txt).
 *  Loaded from APK assets so HyperOS/MIUI theme fonts (e.g. handwriting) can
 *  never hijack the keyboard UI: Typeface.SANS_SERIF maps to the theme font
 *  on those ROMs, an asset typeface does not. */
public class Fonts{
    private static Typeface cached;
    public static synchronized Typeface get(Context c){
        if(cached!=null)return cached;
        try{cached=Typeface.createFromAsset(c.getAssets(),"font.otf");}
        catch(Exception e){cached=Typeface.SANS_SERIF;}
        return cached;
    }
    /** Apply embedded font to a whole view tree (settings / vault pages). */
    public static void apply(View v){
        if(v instanceof TextView)((TextView)v).setTypeface(get(v.getContext()));
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)apply(g.getChildAt(i));
        }
    }
    private static Typeface cachedBold;
    public static synchronized Typeface bold(Context c){
        if(cachedBold==null)cachedBold=Typeface.create(get(c),Typeface.BOLD);
        return cachedBold;
    }
}
