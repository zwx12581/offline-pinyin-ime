package com.zwx.ime;
import java.util.*;

/** Pure touch-decision logic for KeyboardView (v2.7.16), split out
 *  so the multi-touch / gesture rules are desktop-testable
 *  (data/TouchTest.java).
 *
 *  Diagnosis behind this version: missed taps were NOT a dead
 *  digitiser. Two mechanisms swallowed real taps:
 *  (1) gesture thresholds were too sensitive -- a space tap sliding
 *      14dp became cursor-slide and committed nothing, a candidate
 *      tap dragging 16dp became a scroll and selected nothing,
 *      list taps died at 12dp, and a 46dp finger drag on 26-key
 *      turned a tap into swipe-typing;
 *  (2) multi-touch was half-handled -- ACTION_POINTER_UP was
 *      ignored (second finger's key only committed when the FIRST
 *      finger lifted), a first finger on SPACE/DEL or in the
 *      candidate/left-column area made the second finger's tap
 *      vanish entirely, and MOVE coordinates always came from
 *      pointer 0 even after rollover to the second finger.
 *  Keys also had 6dp dead gaps between rects: a tap landing in a
 *  gap hit nothing. */
public class TouchLogic{
    // gesture thresholds (dp). Raised from 14/16/12/46: a normal tap
    // easily drifts 10-20dp on a phone, especially one-handed.
    public static final float SPACE_SLIDE_DP=26f; // space tap -> cursor slide
    public static final float CAND_DRAG_DP=26f;   // candidate tap -> scroll
    public static final float LIST_DRAG_DP=20f;   // left/sym/cat tap -> scroll
    public static final float SWIPE_DP=70f;       // 26-key drag -> swipe typing
    public static final float HIT_EXPAND_DP=4f;   // gap tolerance around keys

    public static boolean dragged(float dx,float dy,float threshDp,float density){
        return Math.hypot(dx,dy)>threshDp*density;
    }

    /** Hit test with gap tolerance: exact rect first; otherwise the
     *  nearest rect whose bounds expanded by `expand` px contain the
     *  point (taps in the 6dp gaps between keys still land). */
    public static int hitIndex(float[][] rects,float x,float y,float expand){
        for(int i=0;i<rects.length;i++){
            float[] r=rects[i];
            if(x>=r[0]&&x<r[2]&&y>=r[1]&&y<r[3])return i;
        }
        int best=-1;double bestD=Double.MAX_VALUE;
        for(int i=0;i<rects.length;i++){
            float[] r=rects[i];
            if(x>=r[0]-expand&&x<r[2]+expand&&y>=r[1]-expand&&y<r[3]+expand){
                double cx=(r[0]+r[2])/2.0,cy=(r[1]+r[3])/2.0;
                double d=(x-cx)*(x-cx)+(y-cy)*(y-cy);
                if(d<bestD){bestD=d;best=i;}
            }
        }
        return best;
    }

    // touch regions
    public static final int R_KEY=0,R_TOP=1,R_LEFT=2,R_SYM=3,R_CAT=4;
    // onDown verdicts
    public static final int ACCEPT=0,ROLLOVER=1,IGNORE=2;

    /** Per-pointer region tracker. One active pointer per region;
     *  different regions may be touched concurrently (candidate tap
     *  + key tap). A second finger on the KEY region while the
     *  first is still down is rollover typing: the caller commits
     *  the first key immediately (ROLLOVER) and the new finger
     *  takes over; the old finger's later UP is dead. */
    public static class Tracker{
        private final Map<Integer,Integer> regionByPtr=new HashMap<>();
        private final int[] ptrByRegion={-1,-1,-1,-1,-1};
        public int onDown(int pid,int region){
            if(regionByPtr.containsKey(pid))return IGNORE;
            int cur=ptrByRegion[region];
            if(cur!=-1&&cur!=pid){
                if(region!=R_KEY)return IGNORE; // region busy
                regionByPtr.remove(cur);        // old finger now dead
                ptrByRegion[region]=pid;
                regionByPtr.put(pid,region);
                return ROLLOVER;
            }
            ptrByRegion[region]=pid;
            regionByPtr.put(pid,region);
            return ACCEPT;
        }
        /** Returns the region the pointer owned, or -1 if it was
         *  dead/unknown (its UP must do nothing). */
        public int onUp(int pid){
            Integer r=regionByPtr.remove(pid);
            if(r==null)return -1;
            if(ptrByRegion[r]==pid)ptrByRegion[r]=-1;
            return r;
        }
        public int regionOf(int pid){
            Integer r=regionByPtr.get(pid);
            return r==null?-1:r;
        }
        public void clear(){
            regionByPtr.clear();
            Arrays.fill(ptrByRegion,-1);
        }
    }

    /** Long-press Enter opens settings (v2.7.21), anti-mistouch:
     *  800ms threshold (well past a tap), progress shown while
     *  holding, sliding off the key cancels, release before the
     *  threshold is a normal Enter, reaching it opens settings
     *  INSTEAD of Enter (never both). Pure decision logic. */
    public static class EnterHold{
        public static final long THRESHOLD_MS=800;
        public static final float CANCEL_DP=18f;
        private long downAt=-1;private boolean cancelled=false,fired=false;
        public void down(long now){downAt=now;cancelled=false;fired=false;}
        public void move(float dx,float dy,float density){
            if(downAt>=0&&Math.hypot(dx,dy)>CANCEL_DP*density)cancelled=true;
        }
        /** 0..1 hold progress for the fill animation; 0 when idle/cancelled. */
        public float progress(long now){
            if(downAt<0||cancelled)return 0f;
            return Math.min(1f,(now-downAt)/(float)THRESHOLD_MS);
        }
        public boolean shouldFire(long now){
            return downAt>=0&&!cancelled&&!fired&&now-downAt>=THRESHOLD_MS;
        }
        public void markFired(){fired=true;}
        public boolean fired(){return fired;}
        public boolean cancelled(){return cancelled;}
        /** Release decision: true = normal Enter, false = settings
         *  already opened or gesture cancelled (do nothing). */
        public boolean releaseIsEnter(){
            boolean enter=downAt>=0&&!cancelled&&!fired;
            downAt=-1;return enter;
        }
        public void reset(){downAt=-1;cancelled=false;fired=false;}
    }
}
