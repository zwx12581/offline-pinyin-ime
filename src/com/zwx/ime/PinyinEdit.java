package com.zwx.ime;
/** Pure logic for tap-to-edit on the composing pinyin line
 *  (v2.7.26): tap the small pinyin row -> it enlarges to normal
 *  size with a letter-level cursor; tap anywhere to move the
 *  cursor; typing inserts at the cursor, delete removes the
 *  letter before it. Positions are LETTER indices into the
 *  composing string (9-key: one digit per letter, 26-key: the
 *  letters themselves), separators in the display excluded. */
public final class PinyinEdit{
    private PinyinEdit(){}
    public static int letterCount(String disp){
        if(disp==null)return 0;
        int n=0;for(int i=0;i<disp.length();i++)if(disp.charAt(i)!='\'')n++;
        return n;
    }
    public static int clampPos(int pos,int len){
        return Math.max(0,Math.min(len,pos));
    }
    /** Nearest cursor position for tap x given letter boundary
     *  x-coordinates bounds[0..letters] (bounds[i] = left edge of
     *  letter i, last = right edge of last letter). Tapping the
     *  left half of a letter puts the cursor before it, right
     *  half after it. */
    public static int posForX(float[] bounds,float x){
        if(bounds==null||bounds.length==0)return 0;
        int best=0;float bd=Math.abs(x-bounds[0]);
        for(int i=1;i<bounds.length;i++){
            float d=Math.abs(x-bounds[i]);
            if(d<bd){bd=d;best=i;}
        }
        return best;
    }
    /** Letter index where the syllable containing pos starts
     *  (pos at a syllable boundary belongs to the syllable that
     *  starts there; pos at end belongs to the last syllable).
     *  Used to keep the left syllable-option column targeted at
     *  the syllable under the cursor. */
    public static int syllableStart(String disp,int pos){
        if(disp==null||disp.isEmpty())return 0;
        int letters=letterCount(disp);
        pos=clampPos(pos,letters);
        int start=0,seen=0;
        for(String sy:disp.split("'")){
            int end=start+sy.length();
            if(pos<end||end>=letters)return start;
            start=end;seen++;
        }
        return start;
    }
    /** Insert ch at cursor; returns new cursor. */
    public static int insert(StringBuilder comp,int pos,char ch){
        pos=clampPos(pos,comp.length());
        comp.insert(pos,ch);
        return pos+1;
    }
    /** Delete letter before cursor; returns new cursor.
     *  Cursor at 0 deletes NOTHING (never eats committed text
     *  or the last letter of the sentence). */
    public static int deleteBefore(StringBuilder comp,int pos){
        pos=clampPos(pos,comp.length());
        if(pos==0)return 0;
        comp.deleteCharAt(pos-1);
        return pos-1;
    }
}
