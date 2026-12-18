package com.zwx.ime;
import java.util.*;
/** Segments already picked from candidates while the rest of the
 *  sentence still composes (v2.7.30; held model v2.7.32, user
 *  spec): a picked word/character replaces its pinyin in the
 *  pinyin line inside a dark block and is NOT committed to the
 *  input box yet. Closing the candidate dropdown leaves the held
 *  segments editable in the line: tapping one reverts it (and any
 *  picked after it) back to pinyin for a second pick in the
 *  candidate bar. Only when every segment is picked does the
 *  whole sentence commit to the editor at once. Pure logic,
 *  desktop-testable. */
public final class PickedSegments{
    public static final class Seg{
        public final String text;   // held text (core, no punct)
        public final String code;   // composing code it consumed
        public final int sylCount;  // session syllables it contributed
        Seg(String t,String c,int s){text=t;code=c;sylCount=s;}
    }
    private final List<Seg> segs=new ArrayList<>();
    public void push(String text,String code,int sylCount){
        if(text==null||text.isEmpty()||code==null||code.isEmpty())return;
        segs.add(new Seg(text,code,Math.max(0,sylCount)));
    }
    public void clear(){segs.clear();}
    public boolean isEmpty(){return segs.isEmpty();}
    public int size(){return segs.size();}
    public List<String> texts(){
        List<String> out=new ArrayList<>();
        for(Seg s:segs)out.add(s.text);
        return out;
    }
    public String allText(){
        StringBuilder sb=new StringBuilder();
        for(Seg s:segs)sb.append(s.text);
        return sb.toString();
    }
    /** Plan reverting from segment idx to the end, WITHOUT mutating:
     *  returns {heldText, codeToRestore} or null. Held text was
     *  never committed, so reverting touches no editor text. */
    public String[] planRevert(int idx){
        if(idx<0||idx>=segs.size())return null;
        StringBuilder text=new StringBuilder(),code=new StringBuilder();
        for(int i=idx;i<segs.size();i++){
            text.append(segs.get(i).text);
            code.append(segs.get(i).code);
        }
        return new String[]{text.toString(),code.toString()};
    }
    /** Session syllables contributed by segments idx..end. */
    public int sylCountFrom(int idx){
        int n=0;
        for(int i=Math.max(0,idx);i<segs.size();i++)n+=segs.get(i).sylCount;
        return n;
    }
    /** Drop segments idx..end after a successful revert. */
    public void truncate(int idx){
        if(idx<0)idx=0;
        while(segs.size()>idx)segs.remove(segs.size()-1);
    }
}
