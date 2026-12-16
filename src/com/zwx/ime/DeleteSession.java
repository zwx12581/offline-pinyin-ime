package com.zwx.ime;
/** Delete-boundary state machine (v2.7.14 field bug): while a
 *  sentence's pinyin is still composing (not yet committed),
 *  backspace -- tap or long-press hold -- may ONLY delete the
 *  composing pinyin, never the committed text before it. A hold
 *  that starts with composing present stays composing-only for
 *  the WHOLE hold: when the pinyin runs out mid-hold it stops,
 *  it does not continue into earlier sentences. Only a fresh
 *  press with no composing deletes committed text (long-press
 *  then crosses sentences to empty, v2.7.9 behaviour kept). */
public class DeleteSession{
    public static final int NONE=0,COMPOSING=1,EDITOR=2;
    private boolean holding=false;
    private boolean composingOnly=false;
    /** One long-press repeat step. composingLen = current
     *  composing length before this step. */
    public int longStep(int composingLen){
        if(!holding){holding=true;composingOnly=composingLen>0;}
        if(composingOnly)return composingLen>0?COMPOSING:NONE;
        return composingLen>0?COMPOSING:EDITOR;
    }
    /** Finger lifted / any other key: session over, next press
     *  re-decides from the then-current composing state. */
    public void end(){holding=false;composingOnly=false;}
    public boolean isHolding(){return holding;}
    /** Single tap: composing present -> composing only, even
     *  when one letter remains or the edit cursor sits at the
     *  composing start; no composing -> committed text. */
    public static int tap(int composingLen){
        return composingLen>0?COMPOSING:EDITOR;
    }
}
