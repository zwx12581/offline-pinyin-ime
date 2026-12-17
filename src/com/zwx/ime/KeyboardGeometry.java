package com.zwx.ime;
/** Fixed keyboard geometry (v2.7.24): key area NEVER moves between
 *  idle and typing. Only the top strip content changes inside its
 *  fixed 66dp: typing = pinyin 22 + candidates 44; idle = toolbar/
 *  predictions 44 vertically centred. Height % scales uniformly. */
public final class KeyboardGeometry{
    public static final float TOP_DP=66f, PINYIN_DP=22f, CAND_DP=44f;
    public static float clampScale(float s){return Math.max(0.7f,Math.min(1.4f,s));}
    /** Key area top: identical idle vs typing, by construction. */
    public static float keysTopDp(float scale,boolean typing){return TOP_DP*clampScale(scale);}
    public static float topHeightDp(float scale){return TOP_DP*clampScale(scale);}
    /** Candidate/toolbar row top inside strip. */
    public static float candRowTopDp(float scale,boolean typing){
        float s=clampScale(scale);
        return typing?PINYIN_DP*s:(TOP_DP-CAND_DP)/2f*s; // idle centred
    }
    public static float candRowHeightDp(float scale){return CAND_DP*clampScale(scale);}
    /** Key row height given total height px and density: state-free. */
    public static float keyRowHeightPx(float totalH,float scale,float density){
        return (totalH-topHeightDp(scale)*density-12f*density)/4f;
    }
    /** Top of key row r (0..3) in px: state-free. */
    public static float keyRowTopPx(int r,float totalH,float scale,float density){
        return keysTopDp(scale,false)*density+6f*density+r*keyRowHeightPx(totalH,scale,density);
    }
}
