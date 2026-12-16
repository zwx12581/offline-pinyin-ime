package com.zwx.ime;
import java.util.*;

/** Long-press selection narrowing (v2.7.12 field feedback):
 *  long-pressing committed text made the editor select the WHOLE
 *  sentence, but pick-again needs the one character/word under
 *  the finger. The IME cannot see the touch point; it knows the
 *  selection text, where the cursor was before (anchor offset
 *  inside the selection, -1 if unknown) and the segments it
 *  recently committed (recentSegs). Narrow to the word segment
 *  (2-4 chars) containing the anchor, else the single character
 *  at the anchor. Pure logic, desktop-tested in data/PunctTest. */
public class SelectionNarrower{
    /** Returns {offset,length} inside sel, or null if sel empty. */
    public static int[] narrow(String sel,int anchor,List<String> segs){
        if(sel==null||sel.isEmpty())return null;
        int n=sel.length();
        if(n<=4)return new int[]{0,n}; // already a word/char
        int a=(anchor>=0&&anchor<n)?anchor:-1;
        String best=null;int bestAt=-1;
        if(segs!=null)for(String seg:segs){
            if(seg==null||seg.length()<2||seg.length()>4)continue;
            for(int at=sel.indexOf(seg);at>=0;at=sel.indexOf(seg,at+1)){
                if(a>=0&&!(at<=a&&a<at+seg.length()))continue;
                if(best==null||seg.length()>best.length()
                   ||(seg.length()==best.length()&&at<bestAt)){
                    best=seg;bestAt=at;
                }
                if(a<0)break; // unknown anchor: first occurrence only
            }
        }
        if(best!=null)return new int[]{bestAt,best.length()};
        return new int[]{a>=0?a:0,1}; // single character
    }
    /** After narrowing, the native selection handles stay: the
     *  user drags them to expand to a whole sentence for copying
     *  (2026-12-16 spec). A selection that grows beyond one word
     *  segment and no longer matches the narrowed range is that
     *  drag: exit pick-again, restore ordinary selection (the
     *  editor's copy/cut menu owns it, IME must not intercept).
     *  Only a selection that IS one char/word segment re-opens
     *  pick-again. */
    public static boolean isDragExpand(int selLen,boolean reselectActive,
                                       boolean matchesNarrowedRange,
                                       boolean containsNarrowedRange){
        // contains: a drag grows OUT of the narrowed word; a fresh
        // long-press elsewhere does not contain it and re-narrows
        return reselectActive&&selLen>4&&!matchesNarrowedRange
            &&containsNarrowedRange;
    }
}
