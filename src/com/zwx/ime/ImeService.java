package com.zwx.ime;
import android.app.AlertDialog;
import android.content.*;
import android.inputmethodservice.InputMethodService;
import android.media.AudioManager;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;

public class ImeService extends InputMethodService{
    private Engine engine;
    private KeyboardView kb;
    private HandwritingView hw;
    private LinearLayout root,panelBox;
    private FrameLayout inputFrame; // cached input view, reused across shows
    private String lastComposingSent=null;
    private int fbVib=40; private boolean fbSound=false;
    private String lastEditorKey=null;
    /** setComposingText deduped: quick display + async exact display
     *  often send the identical string; each call is a binder IPC into
     *  the host app and WebView/RN hosts relayout per call. */
    private void sendComposing(String disp){
        if(disp==null)disp="";
        if(disp.equals(lastComposingSent))return;
        if(ic()==null)return;
        if(webEditor){lastComposingSent=disp;composingShown=false;return;} // keyboard UI shows pinyin; host gets committed text only
        if(disp.isEmpty()){
            // clearHostComposing needs the OLD sent display to verify
            // what to delete, so clear before overwriting it
            if(composingShown)clearHostComposing();
            lastComposingSent="";
        }else{
            lastComposingSent=disp;
            ic().setComposingText(disp,1);composingShown=true;
        }
    }
    /** Remove the composing display from the host field, verified:
     *  only delete when the text before the cursor ends with exactly
     *  the display we sent (CommitPolicy.planClear). Editors that
     *  ignore empty commitText / append on commit (X search field
     *  bug v2.7.34) otherwise keep the pinyin and append the hanzi
     *  after it. Unverified text is never deleted. */
    private void clearHostComposing(){
        if(!composingShown)return;
        composingShown=false;
        if(ic()==null||webEditor)return;
        String sent=lastComposingSent;
        String before=null;
        if(sent!=null&&!sent.isEmpty()){
            try{
                CharSequence bc=ic().getTextBeforeCursor(sent.length(),0);
                before=bc==null?null:bc.toString();
            }catch(Throwable ignored){}
        }
        int plan=CommitPolicy.planClear(true,sent,before);
        if(plan==CommitPolicy.CLEAR_DELETE_SENT){
            ic().beginBatchEdit();
            ic().finishComposingText();
            ic().deleteSurroundingText(sent.length(),0);
            ic().endBatchEdit();
        }else if(plan==CommitPolicy.CLEAR_COMMIT_EMPTY){
            ic().commitText("",1);
        }
    }
    private FrameLayout layoutDrop; // layout dropdown overlay on the keyboard main page
    private boolean composingShown=false;
    // Web code editors (Monaco in browsers) mishandle composing text:
    // auto-indent/bracket turns pinyin into junk lines, and
    // deleteSurroundingText/getTextBeforeCursor may no-op. In known
    // browsers keep composing in the keyboard UI only and delete via
    // real KEYCODE_DEL events (v2.7.25).
    private boolean webEditor=false;
    private void sendKey(int code){
        if(ic()==null)return;
        ic().sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
        ic().sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
    }
    private int imeAction=0; // current field's EditorInfo action (search/send/...)
    private String pendingKey=""; private int pendingIdx=-1; private long pendingTime=0;
    private String compText="";
    private void setComp(String t){compText=t==null?"":t;if(kb!=null)kb.setCompText(compText);}
    private StringBuilder composing=new StringBuilder();
    private int selStart=-1,selEnd=-1; // selected syllable span in composing
    // Insertion point inside the composing string after the user taps
    // a syllable / deletes letters from it: retyping must go back to
    // THAT position, not append at the end of the sentence (v2.5.2
    // field bug). -1 = append at end (normal typing).
    private int editPos=-1;
    // Pinyin-line edit mode (v2.7.26): user tapped the pinyin row,
    // it shows normal font size with a letter cursor at editPos;
    // typing inserts there, delete removes before it, candidates
    // refresh on every change. Exits on commit / composing empty.
    private boolean pyEdit=false;
    private void exitPyEdit(){pyEdit=false;if(kb!=null)kb.setPinyinEdit(false,-1);}
    // Composing index where the syllable the left column is currently
    // confirming starts. Picking a pinyin option in the left column
    // advances it to the NEXT syllable automatically (user never has
    // to tap the bubble to switch); when it reaches the end of the
    // composing string every syllable is confirmed and the symbol
    // column returns. Typing more after that targets the new syllable.
    private int leftTargetStart=0;
    private void clearSel(){selStart=selEnd=-1;leftOptStart=leftOptEnd=-1;
        if(kb!=null){kb.setSelectedSyl(-1);kb.setLeftOptions(null);kb.setLeftOptCurrent(null);}}
    private void clearSelAndEdit(){clearSel();editPos=-1;exitPyEdit();}
    /** Composing offset where syllable idx starts, accounting for
     *  manual separator ' characters inside the composing string. */
    private static int sylOffset(String comp,String[] syls,int idx){
        int off=0;
        for(int i=0;i<idx&&i<syls.length;i++){
            off+=syls[i].length();
            if(off<comp.length()&&comp.charAt(off)=='\'')off++;
        }
        return off;
    }
    private static boolean sylSumMatches(String comp,String[] syls){
        int sum=0;for(String sy:syls)sum+=sy.length();
        int seps=0;for(char c:comp.toCharArray())if(c=='\'')seps++;
        return sum+seps==comp.length();
    }
    /** Left column = the NEXT UNCONFIRMED character's pinyin options.
     *  While a sentence is composing, the column shows every legal
     *  syllable the first character could be (ranked by context
     *  likelihood, most likely first; scrollable, tap to lock that
     *  syllable). Each time a character/word is picked, the remaining
     *  composing advances and the column automatically moves to the
     *  next character's options. Only when the last character is
     *  confirmed (composing empty) does the symbol column return.
     *  An explicitly tapped syllable in the bubble temporarily owns
     *  the column until deselected. */
    private void updateLeftColumn(String disp,String comp){
        if(kb==null)return;
        if(selStart>=0){
            // explicit syllable selection owns the column; keep its
            // options/highlight in sync as letters are deleted/retyped
            String[] ss=disp==null?new String[0]:disp.split("'");
            if(sylSumMatches(comp,ss)&&ss.length>0){
                int idx2=0,start2=0;
                while(idx2<ss.length-1&&sylOffset(comp,ss,idx2)+ss[idx2].length()<=selStart)idx2++;
                start2=sylOffset(comp,ss,idx2);
                leftOptStart=start2;
                leftOptEnd=Math.min(comp.length(),start2+ss[idx2].length());
                kb.setSelectedSyl(idx2);
                kb.setLeftOptCurrent(ss[idx2]);
                kb.setLeftOptions(engine.syllableColumnOptions(ss,idx2,nine&&!english,prevContext()));
            }
            return;
        }
        if(comp==null||comp.isEmpty()||disp==null||disp.isEmpty()||english||passwordField||handMode||inputKind!=0){
            if(comp==null||comp.isEmpty())leftTargetStart=0;
            leftOptStart=leftOptEnd=-1;kb.setLeftOptions(null);kb.setLeftOptCurrent(null);kb.setSelectedSyl(-1);return;
        }
        String[] syls=disp.split("'");
        // syllable letter counts map 1:1 onto composing chars in both
        // layouts (26-key letters; 9-key one digit per letter), plus
        // any manual separator ' characters
        if(!sylSumMatches(comp,syls))leftTargetStart=0; // display/composing mismatch: restart at first
        if(leftTargetStart>=comp.length()){
            // every syllable confirmed: symbol column returns
            leftOptStart=leftOptEnd=-1;
            kb.setLeftOptions(null);kb.setLeftOptCurrent(null);kb.setSelectedSyl(-1);
            return;
        }
        int idx=0;
        while(idx<syls.length-1&&sylOffset(comp,syls,idx)+syls[idx].length()<=leftTargetStart)idx++;
        int start=sylOffset(comp,syls,idx);
        String target=syls[idx];
        if(target.isEmpty())return;
        leftOptStart=start;
        leftOptEnd=Math.min(comp.length(),start+target.length());
        kb.setSelectedSyl(idx); // bubble highlights the character being confirmed
        kb.setLeftOptCurrent(target);
        // left column = first character's all possible pinyin
        // (mie/nie/mi/ni), same list as candidate page, scrollable
        kb.setLeftOptions(engine.syllableColumnOptions(syls,idx,nine&&!english,prevContext()));
    }
    private StringBuilder calcExpr=new StringBuilder();
    private boolean nine=false,english=false,handMode=false,passwordField=false,gameMode=false;
    // v2.7.36 sensitive field (password / number / phone / datetime /
    // NO_SUGGESTIONS): no learning, no association, no segment
    // record, no clipboard history -- input never leaves the device
    // and is not even kept in local learning data.
    private boolean sensitiveField=false;
    // v2.7.36 learning threshold: an auto-commit (space first
    // candidate, settle on switch, handwriting auto, voice result)
    // must not create a NEW personal word -- only an explicit
    // candidate tap teaches a word the first time; established
    // words keep counting. Repeated phrases already activate only
    // from their 2nd occurrence.
    private boolean autoCommit=false;
    private int inputKind=0; //0 pinyin 1 wubi 2 stroke
    private boolean assocOn=true; // 智能联想: association candidates after committing
    private boolean assocCleared=false; // ✕ tapped: hide association until next commit/typing
    // After committing "@" the candidate row offers common email
    // suffixes (qq.com / gmail.com / 163.com ...) to tap, Baidu-style;
    // any other key / pick / delete clears it.
    private boolean emailSuffixMode=false;
    private static final String[] EMAIL_SUFFIXES={
        "qq.com","gmail.com","163.com","126.com","outlook.com","hotmail.com",
        "foxmail.com","sina.com","sohu.com","yeah.net","icloud.com","139.com",
        "189.cn","aliyun.com","yahoo.com","live.com","msn.com","proton.me"};
    // Characters/words picked one by one within one composing
    // session （逐字选词）: when the session finishes, the combined
    // word is learned as a user word so it appears directly next
    // time （组+词 -> 组词）, even if the lexicon never had it.
    private final StringBuilder sessionPickText=new StringBuilder();
    private final List<String> sessionPickSyl=new ArrayList<>();
    private void clearSessionPick(){sessionPickText.setLength(0);sessionPickSyl.clear();}
    // Held picked segments (v2.7.30; held model v2.7.32, user
    // spec): picking a word/character from the candidate bar or
    // the dropdown （下拉候选区） puts it in the pinyin line in
    // place of its pinyin, dark-blocked, NOT into the input box.
    // Closing the dropdown leaves them editable there for a
    // second filter; tapping a wrong one reverts it to pinyin
    // and the candidate bar re-opens for re-pick. Only when the
    // whole sentence is picked does it commit at once.
    private final PickedSegments pickedSegs=new PickedSegments();
    // While settling a prefix for a dropdown syllable-span pick,
    // even the final prefix pick is held, not committed: the
    // sentence enters the input box only when fully picked.
    private boolean holdFinal=false;
    private void syncPicked(){if(kb!=null)kb.setPickedSegments(pickedSegs.texts());}
    private void clearPicked(){if(!pickedSegs.isEmpty()){pickedSegs.clear();syncPicked();}}
    /** Context for decoding the remainder: committed text plus
     *  the held segments (they are the sentence so far, just not
     *  in the editor yet). */
    private String prevContext(){
        if(pickedSegs.isEmpty())return lastCommitted;
        String c=lastCommitted+pickedSegs.allText();
        return c.length()>20?c.substring(c.length()-20):c;
    }
    /** Tap on a held segment: it (and any picked after it) turns
     *  back into pinyin at the front of the composing string;
     *  candidates re-open in the bar for a second pick. Held text
     *  was never committed, so no editor text is touched. */
    private void revertPicked(int idx){
        String[] plan=pickedSegs.planRevert(idx);
        if(plan==null)return;
        exitPyEdit();editPos=-1;clearSel();
        int sylN=pickedSegs.sylCountFrom(idx);
        int coreLen=0;
        List<String> texts=pickedSegs.texts();
        for(int i=idx;i<texts.size();i++)
            coreLen+=Engine.stripSentencePunct(texts.get(i)).length();
        // un-learn this session's tail so re-picking counts once
        if(sessionPickText.length()>=coreLen)
            sessionPickText.setLength(sessionPickText.length()-coreLen);
        for(int i=0;i<sylN&&!sessionPickSyl.isEmpty();i++)
            sessionPickSyl.remove(sessionPickSyl.size()-1);
        adjustForced(0,0,plan[1].length());
        composing.insert(0,plan[1]);
        leftTargetStart=0;
        pickedSegs.truncate(idx);syncPicked();
        feedback();
        refreshCandidates();
    }
    /** Delete exhausted the remaining pinyin while segments are
     *  held: revert the last held segment to pinyin instead of
     *  stranding/losing it, so deleting continues into it. */
    private boolean revertLastHeldIfStranded(){
        if(composing.length()==0&&!pickedSegs.isEmpty()){
            revertPicked(pickedSegs.size()-1);
            return true;
        }
        return false;
    }
    private void showEmailSuffixes(){
        List<Engine.Cand> out=new ArrayList<>();
        for(String s:EMAIL_SUFFIXES)out.add(new Engine.Cand(s,0));
        candGen++; // stale async results must not overwrite the suffixes
        setComp("");
        showCandObjs(out,false,"");
    }
    private String lastCommitted="";
    // ---- pick-again （选错重选）: recently committed segments ----
    // Every word/character picked from candidates is remembered with
    // the code that produced it (pinyin letters / 9-key digits / wubi
    // / stroke) and its context. When the user taps that committed
    // text in the editor (cursor lands inside it, or it gets
    // selected), candidates for the same code re-open in the
    // candidate row; tapping one replaces just that segment in place.
    private static class Seg{
        String text,code,ctx; boolean nine; int kind;
        Seg(String t,String c,String x,boolean n,int k){text=t;code=c;ctx=x;nine=n;kind=k;}
    }
    private final ArrayDeque<Seg> recentSegs=new ArrayDeque<>();
    private long lastCommitAt=0; // distinguishes our own commit cursor move from a user tap
    private Seg reselectSeg=null;      // segment currently re-opened
    private int reselectBefore=0;      // its chars before the cursor
    private int reselectAfter=0;       // its chars after the cursor
    private boolean reselectBySelection=false; // segment inside selection
    private String reselectSelText=null; private int reselectSelOffset=0;
    private String reselectGapBefore="",reselectGapAfter=""; // text between segment and cursor (explicit 改错字 entry)
    private long lastCursorSlideAt=0; // space-slide cursor moves must not trigger reselect
    private long narrowedAt=0; // long-press selection narrowed at
    private int narrowedStart=-1,narrowedEnd=-1; // narrowed range (handles stay draggable)
    // After OUR OWN delete (tap / long-press / batch / reselect-delete)
    // the editor echoes cursor AND sometimes selection changes; those
    // must NEVER auto-open reselect on the previous character. Only a
    // genuine user tap on a character (outside this window) opens it.
    // v2.7.9 field bug: deleting a re-picked wrong character auto-
    // selected the previous character every time, forcing an extra
    // tap per delete. The old 600ms cursor-only suppression missed
    // selection echoes and late echoes.
    private final DeleteEchoGuard deleteGuard=new DeleteEchoGuard();
    /** MUST be called BEFORE the editor mutation: editors may echo
     *  onUpdateSelection synchronously during deleteSurroundingText,
     *  before a post-delete stamp could exist (v2.7.11 field bug). */
    private void stampDelete(){stampDelete(1);}
    private void stampDelete(int cut){
        lastCommitAt=System.currentTimeMillis();
        int pre=-1;
        try{
            if(ic()!=null){
                ExtractedText et=ic().getExtractedText(new ExtractedTextRequest(),0);
                if(et!=null)pre=et.selectionStart;
            }
        }catch(Throwable ignored){}
        deleteGuard.stampDelete(pre,cut,lastCommitAt);
    }
    private void recordSeg(String text,String code,boolean nineLayout,int kind){
        if(passwordField||sensitiveField||text==null||text.isEmpty()||code==null||code.isEmpty())return;
        // only CJK segments are re-pickable
        if(text.charAt(0)<=0x4e00)return;
        recentSegs.removeIf(e->e.text.equals(text)); // refresh code/context, no duplicates
        recentSegs.addFirst(new Seg(text,code,lastCommitted,nineLayout,kind));
        // v2.7.4 field bug: a whole sentence picked at once was ONE
        // segment; tapping one wrong character inside it re-opened
        // whole-sentence candidates (often none -> silent no-op), so
        // the wrong character could not be fixed. Also remember
        // every character on its own (code = its pinyin), so a tap
        // on that character re-opens just its alternatives.
        if(kind==0&&text.length()>1){
            for(int i=0;i<text.length();i++){
                String ch=text.substring(i,i+1);
                if(ch.charAt(0)<=0x4e00)continue;
                String py=null;try{py=engine.pinyinOf(ch);}catch(Throwable ignored){}
                if(py==null||py.isEmpty())continue;
                recentSegs.removeIf(e->e.text.equals(ch));
                recentSegs.addFirst(new Seg(ch,py,lastCommitted,false,0));
            }
        }
        while(recentSegs.size()>60)recentSegs.removeLast();
    }
    private void cancelReselect(boolean refresh){
        if(kb!=null)kb.setCompHighlightAll(false);
        if(reselectSeg==null)return;
        reselectSeg=null;reselectBefore=reselectAfter=0;reselectBySelection=false;
        reselectSelText=null;reselectSelOffset=0;reselectGapBefore="";reselectGapAfter="";
        if(refresh)refreshCandidates();
    }
    /** Re-open candidates for a committed segment. Original text is
     *  first (tap it to keep), then same-code alternatives. */
    private void openReselect(Seg seg,int before,int after,boolean bySelection){
        List<Engine.Cand> raw;
        try{
            if(seg.kind==1||seg.kind==2){
                raw=new ArrayList<>();
                for(String w:(seg.kind==1?engine.wubiCandidates(seg.code,30):engine.strokeCandidates(seg.code,30)))
                    raw.add(new Engine.Cand(w,seg.code.length()));
            }else if(seg.nine)raw=engine.candidates9C(seg.code,seg.ctx,30,null);
            else raw=engine.candidatesC(seg.code,seg.ctx,30);
        }catch(Throwable t){logError("openReselect",t);return;}
        List<Engine.Cand> out=new ArrayList<>();
        out.add(new Engine.Cand(seg.text,seg.code.length()));
        for(Engine.Cand c:raw){
            if(c.consumed<seg.code.length())continue; // full-code only: replacement covers whole segment
            boolean dup=false;
            for(Engine.Cand o:out)if(o.text.equals(c.text)){dup=true;break;}
            if(!dup)out.add(c);
            if(out.size()>=30)break;
        }
        if(out.size()<2)return; // nothing to choose from
        reselectSeg=seg;reselectBefore=before;reselectAfter=after;
        reselectBySelection=bySelection;
        // v2.7.4: if the candidate-expand panel was open it covered
        // the keyboard + candidate row, so re-opened candidates were
        // invisible and the tap looked like it did nothing.
        try{hidePanel();}catch(Throwable ignored){}
        candGen++; // stale async candidate results must not overwrite
        // the segment's pinyin returns to the pinyin line (bubble
        // above the candidate row), then pick the correct character
        String disp=seg.kind==0?(seg.nine?engine.bestPy9(seg.code,seg.ctx,null).replaceAll("[0-9]","")
                                        :engine.segmentDisplay(seg.code)):seg.code;
        if(disp==null||disp.isEmpty())disp=seg.code;
        setComp(disp);
        if(kb!=null)kb.setCompHighlightAll(true); // corresponding pinyin highlighted in the pinyin line
        showCandObjs(out,false,"");
        highlightReselect();
        feedback();
    }
    /** Highlight the segment being re-picked in the editor with a
     *  contrasting selection box, so it is obvious at a glance which
     *  character is selected and editable. Uses the editor's native
     *  selection (coloured background + handles); the resulting
     *  onUpdateSelection is recognised as our own highlight and
     *  does not re-open reselect. Apps that do not report extracted
     *  text simply get no highlight -- replacement still works. */
    private void highlightReselect(){
        try{
            if(reselectSeg==null||ic()==null)return;
            ExtractedText et=ic().getExtractedText(new ExtractedTextRequest(),0);
            if(et==null||et.text==null)return;
            int cursor=et.selectionStart;
            if(cursor<0)return;
            int len=reselectSeg.text.length();
            int start;
            if(reselectBySelection){
                // selection already covers it (long-press / our highlight)
                if(et.selectionEnd-et.selectionStart==len)return;
                start=cursor+reselectSelOffset;
            }else{
                start=cursor-reselectBefore-reselectGapBefore.length()
                     +(reselectBefore==0?reselectGapAfter.length():0);
            }
            if(start<0||start+len>et.text.length())return;
            if(!et.text.subSequence(start,start+len).toString().equals(reselectSeg.text))return;
            ic().setSelection(start,start+len);
        }catch(Throwable t){logError("highlightReselect",t);}
    }
    private void openReselectSel(Seg seg,String sel,int at){
        reselectGapBefore="";reselectGapAfter="";
        openReselect(seg,seg.text.length(),0,true);
        if(reselectSeg==seg){reselectSelText=sel;reselectSelOffset=at;}
    }
    /** Replace the re-opened segment with the newly picked text,
     *  after re-verifying the editor still holds the original there. */
    private void applyReselect(Engine.Cand cand){
        Seg seg=reselectSeg;
        int before=reselectBefore,after=reselectAfter;
        boolean bySel=reselectBySelection;
        String selText=reselectSelText;int selOff=reselectSelOffset;
        String gapB=reselectGapBefore,gapA=reselectGapAfter;
        cancelReselect(false);
        if(seg==null||ic()==null){refreshCandidates();return;}
        // highlight selection covers exactly the segment: commitText
        // replaces it directly (cursor-relative delete would be off,
        // the highlight moved the cursor to the segment start)
        CharSequence curSel=ic().getSelectedText(0);
        boolean selIsSeg=curSel!=null&&curSel.toString().equals(seg.text);
        boolean ok;
        if(selIsSeg)ok=true;
        else if(bySel){
            CharSequence sel=ic().getSelectedText(0);
            ok=sel!=null&&selText!=null&&sel.toString().equals(selText)
               &&selText.regionMatches(selOff,seg.text,0,seg.text.length());
        }else{
            CharSequence b=ic().getTextBeforeCursor(before+gapB.length(),0);
            CharSequence a=ic().getTextAfterCursor(after+gapA.length(),0);
            ok=(b!=null&&b.toString().equals(seg.text.substring(0,before)+gapB))
              &&(a!=null&&a.toString().equals(gapA+seg.text.substring(before)));
        }
        if(!ok){refreshCandidates();return;} // text moved/changed: never guess-replace
        if(!cand.text.equals(seg.text)){
            String rejected=seg.text;
            stampDelete(0); // before mutation: echo must not re-open
            ic().beginBatchEdit();
            if(selIsSeg)ic().commitText(cand.text,1); // replaces highlighted segment
            else if(bySel)ic().commitText(selText.substring(0,selOff)+cand.text
                +selText.substring(selOff+seg.text.length()),1); // replaces selection
            else{
                ic().deleteSurroundingText(before+gapB.length(),after+gapA.length());
                ic().commitText(cand.text+gapB+gapA,1);
            }
            ic().endBatchEdit();
            stampDelete(); // echo must not auto-select previous char
            seg.text=cand.text; // re-tapping it re-opens with the new text
            assocCleared=false;
            CharSequence bc=ic().getTextBeforeCursor(20,0);
            lastCommitted=bc==null?"":bc.toString();
            if(cand.text.length()>=1&&cand.text.charAt(0)>0x4e00){
                engine.learn(cand.text);
                // correction ledger (v2.7.36): this code+context now
                // wants the replacement, locally, next time it leads
                if(seg.kind==0)engine.noteCorrection(seg.code,seg.ctx,
                    rejected,cand.text);
                saveUser();}
        }
        setComp("");
        refreshCandidates();
    }
    /** Cursor moved in the editor: if it landed on a recently
     *  committed segment (user tapped the wrong character/word to
     *  fix it), re-open that segment's candidates.
     *  v2.6.6 field bug: reselect never triggered. Causes fixed:
     *  (1) it was blocked while composing was non-empty, but the
     *      user picks characters one by one （逐个选字） and taps the
     *      wrong one while the rest of the sentence still composes;
     *  (2) cursor landing right AFTER the segment was excluded, but
     *      tapping a character usually lands the cursor after it
     *      (or does not move it at all, since it was already there);
     *  (3) recentSegs were wiped on every onStartInput, which many
     *      apps fire when the editor is tapped.
     *  Our own commit also moves the cursor after the segment: that
     *  event (selection unchanged from the commit, immediately
     *  after it) must not trigger, or association would never show. */
    public void onUpdateSelection(int oldSelStart,int oldSelEnd,int newSelStart,int newSelEnd,
                                  int candidatesStart,int candidatesEnd){
        super.onUpdateSelection(oldSelStart,oldSelEnd,newSelStart,newSelEnd,candidatesStart,candidatesEnd);
        try{
            if(passwordField||sensitiveField||handMode||ic()==null||recentSegs.isEmpty())return;
            // tap inside the composing pinyin itself: not a committed segment
            if(candidatesStart>=0&&newSelStart>=candidatesStart&&newSelStart<=candidatesEnd)return;
            boolean moved0=oldSelStart!=newSelStart||oldSelEnd!=newSelEnd;
            // v2.7.4: user tapped a committed character while the rest
            // of the sentence still composed (screenshot case). The
            // editor finishes the composing region on cursor move;
            // drop our composing state too, or refreshCandidates()
            // resurrects the remaining pinyin at the new cursor and
            // the fix never sticks.
            if(composing.length()>0&&moved0&&candidatesStart>=0
               &&(newSelStart<candidatesStart||newSelStart>candidatesEnd)){
                composing.setLength(0);forcedSyl.clear();clearSelAndEdit();
                leftTargetStart=0;pendingKey="";pendingIdx=-1;
                clearPicked();clearSessionPick();
                composingShown=false;lastComposingSent=null;
            }
            // space-slide cursor movement passes segment boundaries;
            // that is not a tap-to-fix
            if(newSelStart==newSelEnd&&System.currentTimeMillis()-lastCursorSlideAt<800)return;
            // echo of our own delete: never auto-select / auto-open
            // reselect on the previous character. Only the user
            // tapping a character themselves opens pick-again.
            if(deleteGuard.shouldSuppress(oldSelStart,oldSelEnd,
                    newSelStart,newSelEnd,System.currentTimeMillis())){
                if(reselectSeg!=null)cancelReselect(true);
                return;
            }
            // v2.6.8 field bug (three symptoms, one root cause): our
            // OWN commitText echoes back here as a cursor move landing
            // right after the just-picked segment, and it was mistaken
            // for the user tapping that segment to re-pick it.
            // openReselect then replaced the candidate row + pinyin
            // bubble with the segment's alternatives and candGen++
            // killed the pending refresh, so (1) the remaining
            // sentence pinyin vanished until delete forced a refresh,
            // (2) a candidate-page pick looked like it had not entered
            // the input box until tapped again on the 9-key page, and
            // (3) even a single 9-key character needed two taps.
            // The echo arrives right after the commit; a genuine user
            // tap on a wrong character comes later. Suppress the echo
            // window entirely (selection/long-press is not an echo).
            long sinceCommit=System.currentTimeMillis()-lastCommitAt;
            if(newSelStart==newSelEnd&&sinceCommit<600)return;
            boolean moved=oldSelStart!=newSelStart||oldSelEnd!=newSelEnd;
            boolean settled=sinceCommit>1200;
            if(DeleteEchoGuard.opensReselect(newSelStart,newSelEnd,false)){
                CharSequence selCs=ic().getSelectedText(0);
                if(selCs!=null){
                    String sel=selCs.toString();
                    // our own highlight selection: already re-opened
                    if(reselectSeg!=null&&sel.equals(reselectSeg.text))return;
                    // Dragging the handles to EXPAND the narrowed
                    // word/char selection (to a whole sentence for
                    // copying) exits pick-again and restores the
                    // ordinary selection: handles/menu are the
                    // editor's, IME does not intercept. Only a
                    // selection that is one char/word segment
                    // shows pick-again candidates.
                    // Native copy/select-all/cut/paste floating
                    // menu is the editor's: we never intercept or
                    // cover it (no extract-text override, panel is
                    // inside the IME window below the editor).
                    // Drag-expand cancels pick-again so the menu
                    // and handles behave exactly as stock.
                    if(SelectionNarrower.isDragExpand(sel.length(),
                           reselectSeg!=null&&reselectBySelection,
                           newSelStart==narrowedStart&&newSelEnd==narrowedEnd,
                           narrowedStart>=0&&newSelStart<=narrowedStart
                               &&newSelEnd>=narrowedEnd)){
                        cancelReselect(true);
                        return;
                    }
                    // Long-press often selects the WHOLE sentence
                    // (v2.7.12 field feedback): narrow to the word
                    // segment (2-4 chars) at the pre-press cursor,
                    // else the single character there. Highlight
                    // then shows exactly that word/char and
                    // replacement touches only it.
                    int anchor=(oldSelStart>=newSelStart&&oldSelStart<newSelEnd)
                        ?oldSelStart-newSelStart:-1;
                    List<String> segTexts=new ArrayList<>();
                    for(Seg seg:recentSegs)segTexts.add(seg.text);
                    int[] nar=SelectionNarrower.narrow(sel,anchor,segTexts);
                    if(nar!=null){
                        String target=sel.substring(nar[0],nar[0]+nar[1]);
                        Seg best=null;
                        for(Seg seg:recentSegs)if(seg.text.equals(target)){best=seg;break;}
                        if(best==null){
                            String code=engine.pinyinOf(target);
                            if(code==null||code.isEmpty()){
                                StringBuilder cb=new StringBuilder();
                                for(int i=0;i<target.length();i++){
                                    String py=engine.pinyinOf(target.substring(i,i+1));
                                    if(py==null){cb.setLength(0);break;}
                                    cb.append(py);
                                }
                                code=cb.toString();
                            }
                            if(!code.isEmpty())best=new Seg(target,code,lastCommitted,false,0);
                        }
                        if(best!=null){
                            narrowedAt=System.currentTimeMillis();
                            narrowedStart=newSelStart+nar[0];
                            narrowedEnd=narrowedStart+nar[1];
                            if(best!=reselectSeg||!reselectBySelection
                               ||!sel.equals(reselectSelText))
                                openReselectSel(best,sel,nar[0]);
                            return;
                        }
                    }
                }
                cancelReselect(true);return;
            }
            // Cursor landing (start==end): tap = place cursor only,
            // insert between characters. NEVER auto-select a
            // character or open pick-again (2026-12-16 final spec,
            // replaces tap-to-fix). Pick-again: long-press/drag
            // selection above, or the 改错字 dropdown entry.
            if(reselectSeg!=null)cancelReselect(true);
        }catch(Throwable t){logError("onUpdateSelection",t);}
    }
    private Voice voice;
    private final Handler ui=new Handler(Looper.getMainLooper());
    // ---- handwriting auto-commit (v2.6.4) ----
    // Stop writing for hwAutoDelayMs (default 2s, settings-adjustable,
    // default ON) and the top handwriting candidate is committed to
    // the input box and the pad cleared, ready for the next character.
    // Any new stroke, manual candidate pick, rewrite/undo, leaving
    // handwriting mode, or switching input field cancels/resets it.
    private List<String> handCands=new ArrayList<>();
    private final Runnable hwAutoTask=()->{
        try{
            if(!handMode||hw==null||!hw.hasStrokes()||handCands.isEmpty())return;
            if(!Prefs.hwAutoCommit(this))return;
            String top=handCands.get(0);
            handCands=new ArrayList<>();
            commitAuto(top);hw.clear();feedback();
        }catch(Throwable t){logError("hwAutoCommit",t);}
    };
    private void cancelHwAuto(){ui.removeCallbacks(hwAutoTask);}
    private void scheduleHwAuto(){
        cancelHwAuto();
        if(handMode&&!handCands.isEmpty()&&Prefs.hwAutoCommit(this))
            ui.postDelayed(hwAutoTask,Prefs.hwAutoDelayMs(this));
    }
    private List<String> currentCands=new ArrayList<>();
    private List<Engine.Cand> currentCandObjs=new ArrayList<>();
    // composing string currentCandObjs were computed for. Space /
    // punctuation must never pick from a STALE list (computed for an
    // earlier, shorter prefix while the user kept typing): that
    // committed only the first one or two characters and discarded
    // the rest of the sentence (v2.3.0 field bug).
    private String candForComposing=null;
    // v2.7.35: snapshot (gen+raw code+cursor) taken
    // when candidates render; a pick is validated against it.
    private CandidateSnapshot candSnapshot=null;
    private int leftOptStart=-1,leftOptEnd=-1; // span the left column options replace
    // Syllables the user explicitly tapped in the left column
    // (start index in composing digit code -> syllable). Decoding and
    // display must honour them: a same-code pick (da->fa, both 32)
    // leaves the digit string unchanged, so without this lock the
    // decoder kept the old syllable and the tap looked dead.
    private final TreeMap<Integer,String> forcedSyl=new TreeMap<>();
    private Map<Integer,String> forcedSnapshot(){
        return forcedSyl.isEmpty()?null:new TreeMap<>(forcedSyl);
    }
    /** Drop/shift forced spans after [a,b) in composing is replaced by
     *  newLen chars (or deleted when newLen=0). */
    private void adjustForced(int a,int b,int newLen){
        if(forcedSyl.isEmpty())return;
        TreeMap<Integer,String> next=new TreeMap<>();
        int delta=newLen-(b-a);
        for(Map.Entry<Integer,String> en:forcedSyl.entrySet()){
            int st=en.getKey(),en2=st+en.getValue().length();
            if(en2<=a)next.put(st,en.getValue());
            else if(st>=b)next.put(st+delta,en.getValue());
            // overlapping the replaced span: dropped (caller re-adds)
        }
        forcedSyl.clear();forcedSyl.putAll(next);
    }
    private final java.util.concurrent.ExecutorService candExec=java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile int candGen=0;
    private String emptyRetryComp=""; private int emptyRetryN=0; // v2.7.28 bounded self-heal
    // Coalescing: only the LATEST candidate request ever computes.
    // v2.2.5 queued one full Viterbi per keystroke on a single thread and
    // dropped stale results only AFTER computing them, so fast typing
    // built a seconds-long backlog and the candidate row stayed blank.
    private final java.util.concurrent.atomic.AtomicReference<Runnable> pendingCand=new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean candRunning=new java.util.concurrent.atomic.AtomicBoolean(false);
    private void submitCand(Runnable task){
        pendingCand.set(task);
        if(candRunning.compareAndSet(false,true)){
            candExec.execute(()->{
                try{
                    Runnable t;
                    while((t=pendingCand.getAndSet(null))!=null)t.run();
                }finally{
                    candRunning.set(false);
                    Runnable t=pendingCand.get();
                    if(t!=null)submitCand(t);
                }
            });
        }
    }
    private ClipboardManager clipboard;

    /** Updated data file if present (downloaded via Updater), else bundled asset. */
    private java.io.InputStream openData(String name)throws java.io.IOException{
        java.io.File f=new java.io.File(getFilesDir(),name);
        if(f.isFile()&&f.length()>0)return new java.io.FileInputStream(f);
        return getAssets().open(name);
    }
    private static byte[] readAll(java.io.InputStream in)throws java.io.IOException{
        java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
        byte[] buf=new byte[1<<16];int n;
        while((n=in.read(buf))>0)out.write(buf,0,n);
        in.close();return out.toByteArray();
    }
    public void onCreate(){
        super.onCreate();
        long t0=System.currentTimeMillis();
        engine=new Engine();
        applyFuzzy();
        Fonts.preload(this); // parse OTF in parallel, never on UI thread
        Thread loader=new Thread(()->{
            try{
                // Pinyin path first: lexicon+bigram+personal+indexes,
                // so first candidates are ready ASAP. Fonts/handwriting/
                // english/wubi/stroke load after and never gate typing
                // (2026-12-17: sentence typed before candidates appeared).
                // Bigram loads in parallel with the lexicon (cold start).
                // Same lexicon/bigram bytes feed the Java engine
                // and the Rust native engine (Rust edition), so
                // both rank from identical data.
                byte[][] bigBytes=new byte[1][];
                Thread bigram=new Thread(()->{
                    try{bigBytes[0]=readAll(openData("bigram.tsv.gz"));
                        engine.loadBigram(new java.io.ByteArrayInputStream(bigBytes[0]));
                    }catch(Exception ignored){}
                },"bigram-load");
                bigram.start();
                byte[] lexBytes=null;
                try{lexBytes=readAll(openData("lexicon.tsv.gz"));
                    engine.load(new java.io.ByteArrayInputStream(lexBytes));}
                catch(Exception lexFail){
                    // v2.7.28: a corrupt/partial downloaded lexicon
                    // must not leave the IME with pinyin but NO
                    // candidates forever (hao'de field screenshot).
                    // Fall back to the bundled asset.
                    logError("lexiconLoadFallback",lexFail);
                    lexBytes=readAll(getAssets().open("lexicon.tsv.gz"));
                    engine.load(new java.io.ByteArrayInputStream(lexBytes));
                }
                bigram.join();
                engine.loadRust(lexBytes,bigBytes[0]);
                android.util.Log.i("OfflineIME","rust engine ready="+engine.isRustReady());
                loadUser();
                engine.warmUp(); // indexes + first-decode paths ready
                android.util.Log.i("OfflineIME","cold load+warmUp "
                    +(System.currentTimeMillis()-t0)+"ms");
                ui.post(this::refreshCandidates);
            }catch(Exception loadFail){logError("lexiconLoad",loadFail);
                // one delayed retry from bundled assets
                ui.postDelayed(()->new Thread(()->{
                    try{if(!engine.isReady()){
                        byte[] lex=readAll(getAssets().open("lexicon.tsv.gz"));
                        byte[] big=null;
                        engine.load(new java.io.ByteArrayInputStream(lex));
                        try{big=readAll(getAssets().open("bigram.tsv.gz"));
                            engine.loadBigram(new java.io.ByteArrayInputStream(big));}catch(Exception ignored2){}
                        engine.loadRust(lex,big);
                        loadUser();engine.warmUp();
                        ui.post(this::refreshCandidates);
                    }}catch(Exception e2){logError("lexiconLoadRetry",e2);}
                },"lexicon-retry").start(),1500);
            }
            try{HandwritingView.loadTemplates(this);}catch(Exception ignored){}
            try{engine.loadEnglish(openData("english.txt"));}catch(Exception ignored){}
            try{engine.loadWubi(openData("wubi.tsv.gz"));}catch(Exception ignored){}
            try{engine.loadStroke(openData("stroke.tsv.gz"));}catch(Exception ignored){}
        },"lexicon-load");
        loader.setPriority(Thread.MAX_PRIORITY-1);
        loader.start();
        // Pre-build the input view now (service creation, before the
        // user taps a field) so first show is just window attach.
        try{buildInputView();}catch(Throwable t){logError("prebuildInputView",t);}
        voice=new Voice(this);
        nine=Prefs.sp(this).getBoolean("nine",false);
        clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        if(clipboard!=null)clipboard.addPrimaryClipChangedListener(()->{
            if(passwordField||sensitiveField)return;
            try{
                ClipData cd=clipboard.getPrimaryClip();
                if(cd!=null&&cd.getItemCount()>0){
                    CharSequence t=cd.getItemAt(0).coerceToText(this);
                    if(t!=null&&t.length()>0&&t.length()<=500)addClipHistory(t.toString());
                }
            }catch(Exception ignored){}
        });
    }
    private void applyFuzzy(){
        SharedPreferences sp=Prefs.sp(this);
        engine.fuzzyZCS=sp.getBoolean("fuzzyZCS",true);
        engine.fuzzyNL=sp.getBoolean("fuzzyNL",false);
        engine.fuzzyNasal=sp.getBoolean("fuzzyNasal",true);
        engine.fuzzyFH=sp.getBoolean("fuzzyFH",false);
        engine.autoPunct=sp.getBoolean("autoPunct",true);
    }
    private volatile boolean userLoaded=false;
    private void loadUser(){
        Map<String,Integer> m=new HashMap<>();
        String s=Prefs.sp(this).getString("userWords","");
        for(String kv:s.split(";")){String[] p=kv.split("=");if(p.length==2)try{m.put(p[0],Integer.parseInt(p[1]));}catch(Exception ignored){}}
        engine.setUserCount(m);
        // personal phrases (v2.7.11): word=count:wo'dao'jia'le;...
        Map<String,Integer> pc=new HashMap<>();Map<String,String> pp=new HashMap<>();
        for(String kv:Prefs.sp(this).getString("userPhrases","").split(";")){
            int eq=kv.indexOf('=');if(eq<0)continue;
            String[] v=kv.substring(eq+1).split(":");
            if(v.length!=2)continue;
            try{pc.put(kv.substring(0,eq),Integer.parseInt(v[0]));pp.put(kv.substring(0,eq),v[1]);}
            catch(Exception ignored){}
        }
        engine.setPhrases(pc,pp);
        // user-created words with their pinyin (逐字选词组词）: re-insert
        // as real entries so they are direct candidates after restart
        String up=Prefs.sp(this).getString("userWordPy","");
        for(String kv:up.split(";")){
            String[] p=kv.split("=");
            if(p.length!=2)continue;
            String[] syls=p[1].split("'");
            if(syls.length==p[0].length())engine.addUserWord(p[0],syls);
        }
        engine.setGovernance(Prefs.sp(this).getString("correctionLedger",""),
            Prefs.sp(this).getString("candPins",""),
            Prefs.sp(this).getString("candDemotes",""));
        userLoaded=true;
        // weekly decay tick (v2.7.36): compress runaway counts
        long lastDecay=Prefs.sp(this).getLong("lastDecayTick",0);
        if(System.currentTimeMillis()-lastDecay>7L*24*3600*1000){
            Prefs.sp(this).edit()
                .putLong("lastDecayTick",System.currentTimeMillis()).apply();
            if(engine.decayTick())saveUser();
        }
    }
    private final Runnable saveUserTask=this::saveUserNow;
    private void saveUser(){
        // coalesce: fast committing must not rebuild the whole
        // personal lexicon strings on the UI thread per commit
        ui.removeCallbacks(saveUserTask);
        ui.postDelayed(saveUserTask,800);
    }
    private void saveUserNow(){
        if(!userLoaded)return; // never wipe prefs before loadUser ran
        StringBuilder sb=new StringBuilder();
        for(Map.Entry<String,Integer> e:engine.userCounts().entrySet())
            sb.append(e.getKey()).append("=").append(e.getValue()).append(";");
        StringBuilder ub=new StringBuilder();
        for(Map.Entry<String,String> e:engine.userWordPinyin().entrySet())
            ub.append(e.getKey()).append("=").append(e.getValue()).append(";");
        StringBuilder pb=new StringBuilder();
        Map<String,String> pp=engine.phrasePinyin();
        for(Map.Entry<String,Integer> e:engine.phraseCounts().entrySet()){
            String py=pp.get(e.getKey());if(py==null)continue;
            pb.append(e.getKey()).append("=").append(e.getValue())
              .append(":").append(py).append(";");
        }
        Prefs.sp(this).edit().putString("userWords",sb.toString())
            .putString("userWordPy",ub.toString())
            .putString("userPhrases",pb.toString())
            .putString("correctionLedger",engine.encodeLedger())
            .putString("candPins",engine.encodePins())
            .putString("candDemotes",engine.encodeDemotes()).apply();
    }
    // ---------- feedback ----------
    private Vibrator vibSvc; private AudioManager audioSvc;
    private void feedback(){
        if(fbSound){
            try{if(audioSvc==null)audioSvc=(AudioManager)getSystemService(AUDIO_SERVICE);
                audioSvc.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD,0.6f);}catch(Exception ignored){}
        }
        int vib=fbVib;
        if(vib>0){
            try{
                if(vibSvc==null)vibSvc=(Vibrator)getSystemService(VIBRATOR_SERVICE);
                Vibrator v=vibSvc;
                if(v!=null&&v.hasVibrator()){
                    int amp=1+(int)(254*(vib/100.0));
                    if(Build.VERSION.SDK_INT>=26)v.vibrate(VibrationEffect.createOneShot(18,amp));
                    else v.vibrate(18);
                }
            }catch(Exception ignored){}
        }
    }
    private TextView sans(TextView tv){tv.setTypeface(Fonts.peek(this));return tv;}
    private Skin pal(){return Prefs.palette(this);}
    // ---------- view ----------
    public View onCreateInputView(){
        long t0=System.currentTimeMillis();
        if(inputFrame!=null){
            // Reuse: rebuilding the whole hierarchy (keyboard +
            // handwriting + buttons) on every show was a first-frame
            // cost on HyperOS. Refresh mutable state only.
            applyFuzzy();
            boolean dark=Prefs.dark(this);
            if(root!=null)root.setBackgroundColor(pal().bg);
            if(kb!=null){
                kb.skin=pal();kb.dark=kb.skin.dark;kb.nine=nine;kb.english=english;
                kb.inputKind=inputKind;kb.imeAction=imeAction;
                kb.assocOn=assocOn;kb.englishAssoc=Prefs.englishAssoc(this);
                kb.heightScale=Prefs.sp(this).getInt("kbHeight",100)/100f;
                kb.fontScale=Prefs.sp(this).getInt("fontScale",100)/100f;
                kb.resetTouchState();kb.invalidate();
            }
            if(hw!=null){hw.skin=pal();hw.dark=hw.skin.dark;}
            // reset visibility: a leftover panel/hand mode must not
            // reopen as a blank keyboard (field: keyboard won't show)
            if(panelBox!=null)panelBox.setVisibility(openPanel.isEmpty()?View.GONE:View.VISIBLE);
            if(kb!=null)kb.setVisibility(handMode?View.GONE:View.VISIBLE);
            if(root!=null)root.setVisibility(View.VISIBLE);
            inputFrame.setVisibility(View.VISIBLE);
            ViewGroup parent=(ViewGroup)inputFrame.getParent();
            if(parent!=null)parent.removeView(inputFrame);
            long dt=System.currentTimeMillis()-t0;
            if(dt>16)android.util.Log.i("OfflineIME","onCreateInputView reuse "+dt+"ms");
            return inputFrame;
        }
        View v=buildInputView();
        android.util.Log.i("OfflineIME","onCreateInputView build "
            +(System.currentTimeMillis()-t0)+"ms");
        return v;
    }
    private View buildInputView(){
        applyFuzzy();
        boolean dark=Prefs.dark(this);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        // let the keyboard's long-press popup draw above the top key row,
        // over the candidate-bar area, without being clipped
        root.setClipChildren(false);root.setClipToPadding(false);
        root.setBackgroundColor(pal().bg);
        // Candidate row + always-visible toolbar are drawn inside
        // KeyboardView's canvas (top strip), not as separate TextViews:
        // on HyperOS those views rendered blank, hiding pinyin/candidates
        // and the 9/26-key switch. Same canvas as keys = always visible.
        panelBox=new LinearLayout(this);panelBox.setOrientation(LinearLayout.VERTICAL);
        panelBox.setVisibility(View.GONE);
        root.addView(panelBox);
        inputKind=Prefs.sp(this).getInt("inputKind",0);
        kb=new KeyboardView(this);kb.skin=pal();kb.dark=kb.skin.dark;kb.nine=nine;kb.english=english;kb.inputKind=inputKind;kb.imeAction=imeAction;
        assocOn=Prefs.sp(this).getBoolean("assoc",true);kb.assocOn=assocOn;
        kb.englishAssoc=Prefs.englishAssoc(this);
        kb.heightScale=Prefs.sp(this).getInt("kbHeight",100)/100f;
        kb.fontScale=Prefs.sp(this).getInt("fontScale",100)/100f;
        syncPicked();
        kb.listener=new KeyboardView.Listener(){
            public void onKey(String code){try{ImeService.this.onKey(code);}catch(Throwable t){logError("onKey "+code,t);}}
            public void onSwipe(String letters){
                List<String> c=engine.swipeCandidates(letters,lastCommitted,20);
                setComp("滑行："+letters);
                showCandidates(c,false);
            }
            public void onCursorMove(int dir){
                lastCursorSlideAt=System.currentTimeMillis();
                if(ic()!=null)sendKey(dir>0?KeyEvent.KEYCODE_DPAD_RIGHT:KeyEvent.KEYCODE_DPAD_LEFT);
            }
            public void onBatchDelete(){
                // swipe batch-delete obeys the same rule as long-press:
                // only the current sentence, never earlier text. During
                // a long-press delete session (finger drifting left
                // while holding DEL) it must NEVER expand the scope to
                // committed text: that ate earlier sentences (v2.5.1
                // field bug).
                if(longDelRemaining>=0){
                    if(composing.length()>0){
                        composing.setLength(0);forcedSyl.clear();clearSelAndEdit();
                        leftTargetStart=0;longDelRemaining=0;
                    }
                    refreshCandidates();return;
                }
                if(composing.length()>0){
                    stampDelete(composing.length());
                    composing.setLength(0);forcedSyl.clear();clearSelAndEdit();leftTargetStart=0;
                }else if(ic()!=null){
                    if(reselectSeg!=null){deleteReselectSeg();return;}
                    int cut=currentSentenceDeletable();
                    stampDelete(cut); // BEFORE mutation
                    if(cut>0)ic().deleteSurroundingText(cut,0);
                }
                refreshCandidates();
            }
            public void onKeyDownFeedback(){feedback();}
            public void onCandidate(int i){
                if(i<0||i>=currentCandObjs.size())return;
                // v2.7.35 snapshot guard: candidates rendered for an
                // older composing code must not commit (refresh raced
                // the tap). Reselect/hand rows are exempt: their code
                // is not the live composing string.
                if(reselectSeg==null&&!handMode&&candSnapshot!=null
                   &&!candSnapshot.matches(composing.toString(),editPos)){
                    refreshCandidates();return;
                }
                Engine.Cand c=currentCandObjs.get(i);
                emailSuffixMode=false; // suffix picked (or any candidate): done offering
                if(reselectSeg!=null)applyReselect(c);
                else if(handMode){cancelHwAuto();handCands=new ArrayList<>();commit(c.text);hw.clear();}else pick(c);
            }
            public void onCandidateLongPress(int i){
                if(i<0||i>=currentCandObjs.size())return;
                try{showCandidateMenu(currentCandObjs.get(i).text);}
                catch(Throwable t){logError("candMenu",t);}
            }
            public void onTool(String act){try{ImeService.this.onTool(act);}catch(Throwable t){logError("onTool "+act,t);}}
            public void onExpand(){try{ImeService.this.onTool("EXPAND");}catch(Throwable t){logError("onExpand",t);}}
            public void onSyllable(int idx){
                // tap a syllable in the floating bubble: select it and the
                // left column shows its options (da/ta/fa...); tap again
                // to deselect (punctuation column returns). Backspace
                // deletes just it, typing replaces just it.
                String[] syls=compText.split("'");
                if(idx<0||idx>=syls.length)return;
                int start=sylOffset(composing.toString(),syls,idx);
                if(selStart==start){clearSelAndEdit();updateLeftColumn(compText,composing.toString());feedback();return;}
                selStart=start;selEnd=Math.min(composing.length(),start+syls[idx].length());
                editPos=selEnd; // delete/retype acts at this syllable
                leftOptStart=selStart;leftOptEnd=selEnd;
                if(kb!=null){
                    kb.setSelectedSyl(idx);
                    kb.setLeftOptCurrent(syls[idx]);
                    kb.setLeftOptions(engine.syllableColumnOptions(syls,idx,nine&&!english,prevContext()));
                }
                feedback();
            }
            public void onPickedSegment(int index){
                try{revertPicked(index);}catch(Throwable t){logError("revertPicked",t);}
            }
            public void onPinyinCursor(int letterPos){
                if(composing.length()==0)return;
                pyEdit=true;
                clearSel();
                editPos=PinyinEdit.clampPos(letterPos,composing.length());
                leftTargetStart=PinyinEdit.syllableStart(compText,editPos);
                if(kb!=null)kb.setPinyinEdit(true,editPos);
                updateLeftColumn(compText,composing.toString());
                feedback();
            }
            public void onSyllableOption(String opt){
                int a=selStart>=0?selStart:leftOptStart;
                int b=selStart>=0?selEnd:leftOptEnd;
                if(a<0||b<=a||b>composing.length()){
                    // span went stale (refresh raced the tap): fall back
                    // to the last syllable of the current display
                    String[] syls=compText.split("'");
                    String last=syls.length>0?syls[syls.length-1]:"";
                    if(last.isEmpty()||composing.length()==0)return;
                    b=composing.length();a=Math.max(0,b-last.length());
                }
                boolean ninePy=nine&&!english&&!passwordField;
                String repl=ninePy?Engine.digitCode(opt):opt;
                // Left-column option may absorb following keys
                // (mie = ni + next digit d): the typed stream
                // already starts with its code, so just LOCK that
                // syllable and advance -- replacing the span would
                // duplicate the absorbed key.
                if(composing.length()>=a+repl.length()
                   &&composing.substring(a,a+repl.length()).equals(repl)
                   &&repl.length()!=(b-a)){
                    final int lockFrom=a;forcedSyl.keySet().removeIf(k->k>=lockFrom);
                    if(ninePy)forcedSyl.put(a,opt);
                    clearSelAndEdit();
                    leftTargetStart=a+repl.length();
                    feedback();refreshCandidates();return;
                }
                // Lock the whole visible segmentation, not just the
                // tapped syllable: otherwise the decoder may flip a
                // neighbouring syllable to another same-code reading
                // (gan->hao) when the tapped one changes. What the
                // user sees stays; only the tapped syllable changes.
                // Incomplete tail letters (no standalone entry) are
                // left free so typing can still complete them.
                TreeMap<Integer,String> lock=new TreeMap<>();
                if(ninePy){
                    String[] syls=compText.split("'");
                    int sum=0;for(String sy:syls)sum+=sy.length();
                    if(sum==composing.length()){
                        int off=0,delta=repl.length()-(b-a);
                        for(String sy:syls){
                            int st=off;off+=sy.length();
                            if(st==a)lock.put(a,opt);
                            else if(engine.hasSyllableEntry(sy))
                                lock.put(st+(st>=b?delta:0),sy);
                        }
                    }
                }
                adjustForced(a,b,repl.length());
                composing.replace(a,b,repl);
                if(ninePy){forcedSyl.putAll(lock);forcedSyl.put(a,opt);}
                clearSelAndEdit();
                // confirmed: left column + bubble highlight jump to
                // the NEXT syllable on their own, no manual switching
                leftTargetStart=a+repl.length();
                feedback();refreshCandidates();
            }
        };
        root.addView(kb);
        // Handwriting candidate bar: kb (which draws the normal
        // candidate row) is hidden in hand mode, so without this
        // the recognized candidates were invisible/unpickable.
        android.widget.HorizontalScrollView hwScroll=new android.widget.HorizontalScrollView(this);
        hwScroll.setHorizontalScrollBarEnabled(false);
        hwScroll.setVisibility(View.GONE);hwScroll.setTag("hwCandScroll");
        LinearLayout hwCandBar=new LinearLayout(this);
        hwCandBar.setOrientation(LinearLayout.HORIZONTAL);hwCandBar.setTag("hwCandBar");
        hwScroll.addView(hwCandBar);
        root.addView(hwScroll,new LinearLayout.LayoutParams(-1,dp(48)));
        hw=new HandwritingView(this);hw.skin=pal();hw.dark=hw.skin.dark;hw.setVisibility(View.GONE);
        hw.listener=new HandwritingView.Listener(){
            public void onCandidates(List<String> cands){
                handCands=new ArrayList<>(cands);
                showCandidates(cands,true);updateHwCandBar();
                scheduleHwAuto(); // empty list -> cancel only
            }
            public void onStrokeStart(){cancelHwAuto();}
        };
        root.addView(hw);
        LinearLayout hwBar=new LinearLayout(this);hwBar.setOrientation(LinearLayout.HORIZONTAL);
        hwBar.setVisibility(View.GONE);hwBar.setTag("hwBar");
        for(String t:new String[]{"返回键盘","重写","退一笔","空格","删除","回车"}){
            Button b=new Button(this);b.setTypeface(Fonts.peek(this));b.setText(t);b.setTextSize(14);b.setTypeface(Fonts.peek(this));
            b.setOnClickListener(v->{
                switch(t){
                    case "返回键盘": setHandMode(false);break;
                    case "重写": hw.clear();break;
                    case "退一笔": hw.undo();break;
                    case "空格": cancelHwAuto();commit(" ");break;
                    case "删除": cancelHwAuto();deleteOne();break;
                    case "回车": cancelHwAuto();enter();break;
                }
            });
            hwBar.addView(b,new LinearLayout.LayoutParams(0,dp(48),1));
        }
        root.addView(hwBar);
        refreshCandidates();
        // Frame so the layout dropdown can pop up OVER the keyboard
        // main page (keyboard stays visible behind it) instead of
        // replacing it with a separate panel page.
        FrameLayout frame=new FrameLayout(this);
        frame.setClipChildren(false);frame.setClipToPadding(false);
        frame.addView(root,new FrameLayout.LayoutParams(-1,-2));
        inputFrame=frame;
        return frame;
    }
    private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density);}
    /** Record (never crash on) unexpected errors: logcat + lastCrash pref
     *  so a field failure can be diagnosed from settings/logcat. */
    private void logError(String where,Throwable t){
        try{android.util.Log.e("OfflineIME",where,t);}catch(Exception ignored){}
        try{Prefs.sp(this).edit().putString("lastCrash",
            System.currentTimeMillis()+" "+where+": "+t).apply();}catch(Exception ignored){}
    }
    private void updateHwCandBar(){
        if(root==null)return;
        LinearLayout bar=(LinearLayout)root.findViewWithTag("hwCandBar");
        if(bar==null)return;
        bar.removeAllViews();
        boolean dark=Prefs.dark(this);
        for(String cand:handCands){
            TextView tv=sans(new TextView(this));
            tv.setText(cand);tv.setTextSize(20);tv.setSingleLine(true);
            tv.setIncludeFontPadding(false);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(14),0,dp(14),0);
            tv.setTextColor(pal().fg);
            tv.setOnClickListener(v->{
                cancelHwAuto();handCands=new ArrayList<>();
                commit(cand);hw.clear();feedback();
            });
            bar.addView(tv,new LinearLayout.LayoutParams(-2,dp(48)));
        }
    }
    private void setHandMode(boolean on){
        cancelHwAuto();handCands=new ArrayList<>();
        handMode=on;hidePanel();
        kb.setVisibility(on?View.GONE:View.VISIBLE);
        hw.setVisibility(on?View.VISIBLE:View.GONE);
        View cs=root.findViewWithTag("hwCandScroll");
        if(cs!=null)cs.setVisibility(on?View.VISIBLE:View.GONE);
        if(on)updateHwCandBar();
        View bar=root.findViewWithTag("hwBar");
        if(bar!=null)bar.setVisibility(on?View.VISIBLE:View.GONE);
        if(on){if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();setComp("手写输入（离线识别）");showCandidates(Collections.emptyList(),true);}
        else refreshCandidates();
    }
    private InputConnection ic(){return getCurrentInputConnection();}
    // Personal phrase learning (v2.7.11): every committed Chinese
    // sequence feeds Engine's run buffer; punctuation / space /
    // newline / English / digits break the run and count it.
    // pick() feeds with the syllables actually typed (polyphones
    // keep the reading used); commit() feeds the rest (handwriting
    // / voice / association) with lexicon readings. Password
    // fields never feed. All local, nothing uploaded.
    private String phraseFedText=null;private long phraseFedAt=0;
    private void feedPhrase(String text,String[] syl){
        if(passwordField||sensitiveField||text==null)return;
        if(syl!=null){engine.noteCommittedPhrase(text,syl,System.currentTimeMillis());
            phraseFedText=text;phraseFedAt=System.currentTimeMillis();}
    }
    private void breakPhrase(){engine.breakPhraseRun();saveUser();}
    private void commit(String text){
        if(ic()!=null){
            // Never rely on the editor replacing the composing
            // region: clear our verified pinyin display first, then
            // commit only the picked text (v2.7.34 X-search bug:
            // pinyin stayed, hanzi appended after it). Reselect
            // replacement goes through applyReselect, not here, and
            // its highlight selection must not be cleared.
            if(composingShown&&reselectSeg==null)clearHostComposing();
            ic().commitText(text,1);composingShown=false;lastComposingSent=null;
        }
        lastCommitAt=System.currentTimeMillis();
        // "@" just committed (symbol keyboard / long-press popup /
        // left column): offer email suffixes in the candidate row.
        // Callers refreshCandidates() right after; refresh honours
        // emailSuffixMode instead of overwriting with association.
        if("@".equals(text)&&!passwordField&&!sensitiveField){
            emailSuffixMode=true;
            showEmailSuffixes();
        }
        if(passwordField||sensitiveField)return; // never learn/record here
        // auto-punctuated candidate （我到家了。): learning counts
        // the BARE text, with/without punctuation is one phrase
        String core=Engine.stripSentencePunct(text);
        boolean han=core.length()>=1&&core.charAt(0)>0x4e00&&core.length()<=24
            &&core.chars().allMatch(c->c>=0x4e00&&c<=0x9fff);
        if(han){
            boolean fed=core.equals(phraseFedText)
                &&System.currentTimeMillis()-phraseFedAt<2000;
            phraseFedText=null;
            if(!fed)feedPhrase(core,engine.syllablesOf(core));
            if(core.length()<text.length())breakPhrase(); // sentence ended
        }else{
            breakPhrase();
            engine.learnSymbol(text);saveUser(); // symbol frequency (local)
        }
        if(core.length()>=1&&core.charAt(0)>0x4e00){
            boolean known=false;
            for(Seg e:recentSegs)if(e.text.equals(core)){known=true;break;}
            if(!known)recordSeg(core,engine.pinyinOf(core),false,0);
        }
        assocCleared=false;
        lastCommitted+=text;
        if(lastCommitted.length()>20)lastCommitted=lastCommitted.substring(lastCommitted.length()-20);
        if(core.length()>=1&&core.charAt(0)>0x4e00){
            // auto-commit never creates a new personal word (v2.7.36)
            if(!autoCommit||engine.hasUserCount(core)){engine.learn(core);saveUser();}
        }
        else if(english){
            // English personal memory (local only): whole committed
            // words are learned, so a frequently used word rises to
            // the front of the abc association list from its prefix.
            // Single letters (letter-by-letter mode) are not learned.
            boolean learned=false;
            for(String w:text.toLowerCase(Locale.ROOT).split("[^a-z']+"))
                if(w.length()>=2&&(!autoCommit||engine.hasUserCount(w)))
                    {engine.learn(w);learned=true;}
            if(learned)saveUser();
        }
    }
    /** Characters of the CURRENT sentence before the cursor: text
     *  after the previous sentence-ending punctuation (。！？； or
     *  newline), including this sentence's own trailing punctuation
     *  if present. Earlier sentences are never counted. */
    private int currentSentenceDeletable(){
        if(ic()==null)return 0;
        CharSequence before=ic().getTextBeforeCursor(300,0);
        if(before==null||before.length()==0)return 0;
        String s=before.toString();
        int end=s.length(), i=end;
        if(i>0&&"。！？；…\n".indexOf(s.charAt(i-1))>=0)i--; // own trailing punct belongs to this sentence
        int start=0;
        for(int j=i-1;j>=0;j--){
            if("。！？；\n".indexOf(s.charAt(j))>=0){start=j+1;break;}
        }
        return end-start;
    }
    // Long-press delete (v2.7.9, user request): tap deletes one,
    // HOLD keeps deleting until the input box before the cursor is
    // empty -- composing pinyin first, then committed text, across
    // sentence boundaries, accelerating the longer it is held
    // (KeyboardView repeat interval 90ms -> 25ms, chunk size here
    // 1 -> 2 -> 4 chars/step). Previously scope was capped at the
    // composing pinyin / current sentence and stopped, which read
    // as "long-press does not delete". longDelRemaining is now the
    // step counter of the current hold session (-1 = not holding).
    private int longDelRemaining=-1;
    private final DeleteSession deleteSession=new DeleteSession();
    private void deleteLongStep(){
        if(longDelRemaining<0)longDelRemaining=0;
        longDelRemaining++;
        stampDelete(); // echoes during/after the hold never auto-select
        // v2.7.14 boundary: a hold that starts while pinyin is
        // composing deletes ONLY that pinyin; when it runs out
        // mid-hold it stops instead of eating committed text
        if(revertLastHeldIfStranded())return;
        int act=deleteSession.longStep(composing.length());
        // Pinyin exhausted mid-hold: stop (boundary kept), and do
        // NOT refresh per repeat step -- each refresh bumps candGen
        // and supersedes the async clear/association result, which
        // froze the last letter on screen until release.
        if(act==DeleteSession.NONE)return;
        if(reselectSeg!=null&&composing.length()==0){
            // first step deletes the re-opened wrong segment itself;
            // holding on keeps deleting the text before it
            deleteReselectSeg();
            return;
        }
        if(composing.length()>0){
            // delete composing chars directly, one per step
            if(pyEdit){
                editPos=PinyinEdit.clampPos(editPos<0?composing.length():editPos,composing.length());
                if(editPos>0){
                    adjustForced(editPos-1,editPos,0);
                    editPos=PinyinEdit.deleteBefore(composing,editPos);
                }
                if(composing.length()==0){exitPyEdit();editPos=-1;}
                else if(kb!=null)kb.setPinyinEdit(true,editPos);
            }else if(selStart>=0&&selEnd>selStart&&selEnd<=composing.length()){
                int at=selEnd-1;
                adjustForced(at,at+1,0);
                composing.deleteCharAt(at);
                selEnd--;editPos=at;leftTargetStart=selStart;
                if(selEnd<=selStart)clearSel(); // editPos retained
            }else if(editPos>0&&editPos<=composing.length()){
                adjustForced(editPos-1,editPos,0);
                composing.deleteCharAt(editPos-1);
                editPos--;leftTargetStart=Math.min(editPos,composing.length());
            }else if(editPos==0){
                // cursor at composing start: still composing-only,
                // never the committed text before it (v2.7.14)
                adjustForced(composing.length()-1,composing.length(),0);
                composing.deleteCharAt(composing.length()-1);
            }else{
                adjustForced(composing.length()-1,composing.length(),0);
                composing.deleteCharAt(composing.length()-1);
            }
            pendingKey="";pendingIdx=-1;
            if(composing.length()==0)leftTargetStart=0;
            refreshCandidates();
            return;
        }
        deleteEditorChars(longDelChunk());
        refreshCandidates();
    }
    private int longDelChunk(){
        return longDelRemaining<15?1:longDelRemaining<30?2:4;
    }
    /** Delete up to n chars before the cursor (selection deletes
     *  itself first). Stops naturally when nothing is before the
     *  cursor -- the input box is empty. Never splits a surrogate
     *  pair at the chunk boundary. */
    private void deleteEditorChars(int n){
        if(ic()==null)return;
        CharSequence sel=ic().getSelectedText(0);
        if(sel!=null&&sel.length()>0){stampDelete(0);if(!ic().commitText("",1))sendKey(KeyEvent.KEYCODE_DEL);}
        else{
            CharSequence before=ic().getTextBeforeCursor(n+1,0);
            if(before==null||before.length()==0){
                // surrounding-text API unreliable (web editor) or box
                // truly empty: real DEL key is a no-op when empty and
                // deletes in Monaco; composing already handled above,
                // so this never eats composing/committed beyond intent
                stampDelete(n);for(int i=0;i<n;i++)sendKey(KeyEvent.KEYCODE_DEL);
                return;
            }
            int cut=Math.min(n,before.length());
            // do not leave a lone high surrogate behind
            if(before.length()>cut
               &&Character.isHighSurrogate(before.charAt(before.length()-cut-1))
               &&Character.isLowSurrogate(before.charAt(before.length()-cut)))
                cut++;
            stampDelete(cut); // BEFORE mutation
            if(!ic().deleteSurroundingText(cut,0))for(int i=0;i<cut;i++)sendKey(KeyEvent.KEYCODE_DEL);
        }
        CharSequence bc=ic().getTextBeforeCursor(20,0);
        lastCommitted=bc==null?"":bc.toString();
    }
    /** Delete while a wrong character/word is re-opened (highlighted
     *  selection in the editor): delete THAT segment itself, once.
     *  v2.7.7 field bug: deleteSurroundingText(1,0) with a selection
     *  active deletes the character BEFORE the selection in many
     *  editors, so the wrong character survived while earlier text
     *  was eaten one by one, and each cursor move re-opened the
     *  previous character as the new reselect target. Fix: verify
     *  and replace exactly the segment (selection replace, or
     *  cursor-relative delete of the whole segment), cancel
     *  reselect, and stamp lastCommitAt so the cursor echo cannot
     *  auto-select the previous character. */
    private boolean deleteReselectSeg(){
        Seg seg=reselectSeg;
        if(seg==null||ic()==null)return false;
        int before=reselectBefore,after=reselectAfter;
        boolean bySel=reselectBySelection;
        String selText=reselectSelText;int selOff=reselectSelOffset;
        String gapB=reselectGapBefore,gapA=reselectGapAfter;
        cancelReselect(false);
        emailSuffixMode=false;
        CharSequence curSel=ic().getSelectedText(0);
        boolean selIsSeg=curSel!=null&&curSel.toString().equals(seg.text);
        stampDelete(selIsSeg?0:before); // BEFORE mutation
        ic().beginBatchEdit();
        if(selIsSeg){
            ic().commitText("",1); // deletes exactly the highlighted segment
        }else if(bySel&&curSel!=null&&selText!=null&&curSel.toString().equals(selText)
                 &&selText.regionMatches(selOff,seg.text,0,seg.text.length())){
            ic().commitText(selText.substring(0,selOff)
                +selText.substring(selOff+seg.text.length()),1);
        }else{
            CharSequence b=ic().getTextBeforeCursor(before+gapB.length(),0);
            CharSequence a=ic().getTextAfterCursor(after+gapA.length(),0);
            boolean ok=(b!=null&&b.toString().equals(seg.text.substring(0,before)+gapB))
                      &&(a!=null&&a.toString().equals(gapA+seg.text.substring(before)));
            if(ok){
                ic().deleteSurroundingText(before+gapB.length(),after+gapA.length());
                if(!gapB.isEmpty()||!gapA.isEmpty())ic().commitText(gapB+gapA,1);
            }else if(curSel!=null&&curSel.length()>0){
                ic().commitText("",1); // a selection exists: delete it, never text before it
            }else{
                ic().endBatchEdit();
                stampDelete(); // echo must not auto-select previous char
                setComp("");refreshCandidates();
                return true; // text moved: delete nothing rather than the wrong character
            }
        }
        ic().endBatchEdit();
        stampDelete(); // echo must not auto-select previous char
        recentSegs.remove(seg);
        CharSequence bc=ic().getTextBeforeCursor(20,0);
        lastCommitted=bc==null?"":bc.toString();
        setComp("");refreshCandidates();
        return true;
    }
    private void deleteOne(){
        stampDelete(1); // every delete path, composing included, BEFORE mutation
        // remainder pinyin already deleted, held segments remain:
        // this delete reverts the last held segment to pinyin
        if(revertLastHeldIfStranded())return;
        if(reselectSeg!=null&&composing.length()==0&&deleteReselectSeg())return;
        if(reselectSeg!=null)cancelReselect(false);
        emailSuffixMode=false;
        if(pyEdit&&composing.length()>0){
            // delete letter before pinyin-line cursor; cursor at
            // start deletes nothing (never committed text / tail)
            editPos=PinyinEdit.clampPos(editPos<0?composing.length():editPos,composing.length());
            if(editPos>0){
                adjustForced(editPos-1,editPos,0);
                editPos=PinyinEdit.deleteBefore(composing,editPos);
                pendingKey="";pendingIdx=-1;
                leftTargetStart=PinyinEdit.syllableStart(compText,editPos);
            }
            if(composing.length()==0){exitPyEdit();editPos=-1;leftTargetStart=0;}
            else if(kb!=null)kb.setPinyinEdit(true,editPos);
            refreshCandidates();return;
        }
        if(selStart>=0&&selEnd>selStart&&selEnd<=composing.length()){
            // ONE letter per tap (the last letter of the selected
            // syllable), never the whole syllable at once (v2.5.2
            // field bug). Selection shrinks; when its last letter is
            // gone, editPos stays at that spot so retyping inserts
            // there instead of at the end of the sentence.
            int at=selEnd-1;
            adjustForced(at,at+1,0);
            composing.deleteCharAt(at);pendingKey="";pendingIdx=-1;
            selEnd--;editPos=at;
            leftTargetStart=selStart;
            if(selEnd<=selStart)clearSel(); // editPos retained
            refreshCandidates();return;
        }
        if(editPos>0&&editPos<=composing.length()){
            // deleting at the retype position (syllable already gone)
            adjustForced(editPos-1,editPos,0);
            composing.deleteCharAt(editPos-1);pendingKey="";pendingIdx=-1;
            editPos--;leftTargetStart=Math.min(editPos,composing.length());
            if(composing.length()==0){leftTargetStart=0;editPos=-1;}
            refreshCandidates();return;
        }
        if(composing.length()>0){
            adjustForced(composing.length()-1,composing.length(),0);
            composing.deleteCharAt(composing.length()-1);pendingKey="";pendingIdx=-1;
            if(composing.length()==0)leftTargetStart=0;
            else if(leftTargetStart>composing.length()){
                // deleted into the confirmed prefix: re-target its
                // last syllable so the left column shows its options
                String[] syls=composingDisplay().split("'");
                int sum=0;for(String sy:syls)sum+=sy.length();
                leftTargetStart=sum==composing.length()&&syls.length>0
                    ?composing.length()-syls[syls.length-1].length():0;
            }
            refreshCandidates();
        }
        else if(ic()!=null){
            // a selection deletes itself, never the character before
            // it; and the cursor echo after any editor delete must
            // not auto-open reselect on the previous character
            CharSequence sel=ic().getSelectedText(0);
            stampDelete(sel!=null&&sel.length()>0?0:1); // BEFORE mutation
            if(sel!=null&&sel.length()>0){if(!ic().commitText("",1))sendKey(KeyEvent.KEYCODE_DEL);}
            else if(!ic().deleteSurroundingText(1,0))sendKey(KeyEvent.KEYCODE_DEL);
            CharSequence bc=ic().getTextBeforeCursor(20,0);
            lastCommitted=bc==null?"":bc.toString();
            refreshCandidates();
        }
    }
    private void enter(){
        boolean hadComposing=composing.length()>0||!pickedSegs.isEmpty();
        if(hadComposing)commitAllComposing();
        if(ic()==null)return;
        // Search/send/go/next/done field: bottom-right key is that
        // action (blue 搜索 etc.), one tap commits composing text
        // then triggers the action. Plain/multiline field: newline,
        // and while composing the first tap only commits (as before).
        if(imeAction>=EditorInfo.IME_ACTION_GO&&imeAction<=EditorInfo.IME_ACTION_PREVIOUS)
            ic().performEditorAction(imeAction);
        else if(!hadComposing)
            sendKey(KeyEvent.KEYCODE_ENTER);
    }
    private List<Engine.Cand> freshCands(int limit){
        String comp=composing.toString();
        if(inputKind==1||inputKind==2){
            List<Engine.Cand> out=new ArrayList<>();
            for(String w:(inputKind==1?engine.wubiCandidates(comp,limit):engine.strokeCandidates(comp,limit)))
                out.add(new Engine.Cand(w,comp.length()));
            return out;
        }
        if(english){
            List<Engine.Cand> out=new ArrayList<>();
            for(String w:engine.englishCandidates(comp,limit))out.add(new Engine.Cand(w,comp.length()));
            return out;
        }
        return nine?engine.candidates9C(comp,prevContext(),limit,forcedSnapshot())
                   :engine.candidatesC(comp,prevContext(),limit);
    }
    /** Commit the first candidate for the CURRENT composing string.
     *  If the visible candidate list is stale (computed for an earlier
     *  prefix while typing continued) or still computing, recompute
     *  synchronously instead of committing a short stale word and
     *  throwing away the rest of the sentence. A partial candidate
     *  (first word only) keeps the remaining pinyin composing. */
    private void pickFirst(){pickFirst(true);}
    /** userSpace=true only for the space key itself: committing an
     *  English word then adds the space the user just pressed.
     *  Settling on a layout/language/mode switch passes false so the
     *  word lands exactly as typed, no invented trailing space. */
    private void pickFirst(boolean userSpace){
        if(composing.length()==0)return;
        if(passwordField){ // never dictionary-correct a password
            String t=composing.toString();composing.setLength(0);pendingKey="";pendingIdx=-1;clearSelAndEdit();
            commit(t);setComp("");refreshCandidates();return;
        }
        if(composing.toString().equals(candForComposing)&&!currentCandObjs.isEmpty()){
            pickAuto(currentCandObjs.get(0),userSpace);return;
        }
        try{
            List<Engine.Cand> c=freshCands(5);
            if(!c.isEmpty()){pickAuto(c.get(0),userSpace);return;}
        }catch(Throwable t){logError("pickFirstSync",t);}
        String raw=composing.toString();
        String disp=composingDisplay();
        String held=pickedSegs.allText();clearPicked();
        composing.setLength(0);pendingKey="";pendingIdx=-1;clearSelAndEdit();
        commit(held+(disp.isEmpty()?raw:disp)
            +(english&&!passwordField&&userSpace?" ":""));
        setComp("");refreshCandidates();
    }
    /** Commit the whole composing sentence, piece by piece if the
     *  decoder can only take it in parts (punctuation / enter /
     *  long-press symbol): nothing typed is ever discarded. */
    private void commitAllComposing(){commitAllComposing(false);}
    /** userSpace=true only for the space key: the whole sentence
     *  settles into the box at once (v2.7.34; space used to pick
     *  only the first word into the held line, so a finished
     *  sentence never entered the box on space). English keeps
     *  the one trailing space the user pressed; every other
     *  settle path passes false and invents nothing. */
    private void commitAllComposing(boolean userSpace){
        exitPyEdit();editPos=-1;
        int guard=0;
        while(composing.length()>0&&guard++<64){
            int before=composing.length();
            pickFirst(userSpace&&guard==1); // settle: space only on explicit space key
            if(composing.length()>=before){ // no progress: commit as-is
                String raw=composing.toString();
                String disp=composingDisplay();
                String held=pickedSegs.allText();clearPicked();
                composing.setLength(0);pendingKey="";pendingIdx=-1;clearSelAndEdit();
                commit(held+(disp.isEmpty()?raw:disp)
                    +(english&&!passwordField&&userSpace?" ":""));
                setComp("");refreshCandidates();
                break;
            }
        }
        // held segments with no remainder left (delete/stranded):
        // settling commits them, never strands them
        if(composing.length()==0&&!pickedSegs.isEmpty()){
            String held=pickedSegs.allText();clearPicked();
            commit(held);setComp("");clearSessionPick();
            refreshCandidates();
        }
    }
    private void pickAuto(Engine.Cand cand,boolean userSpace){
        boolean old=autoCommit;autoCommit=true;
        try{pick(cand,userSpace);}finally{autoCommit=old;}
    }
    private void commitAuto(String text){
        boolean old=autoCommit;autoCommit=true;
        try{commit(text);}finally{autoCommit=old;}
    }
    private void pick(Engine.Cand cand){pick(cand,true);}
    private void pick(Engine.Cand cand,boolean userSpace){
        emailSuffixMode=false;exitPyEdit();editPos=-1;
        if(composing.length()==0){
            // association / swipe pick: no typed code, derive pinyin
            // so the segment can still be re-picked later
            String core0=Engine.stripSentencePunct(cand.text);
            if(!english&&core0.length()>=1&&core0.charAt(0)>0x4e00){
                recordSeg(core0,engine.pinyinOf(core0),false,0);
                feedPhrase(core0,engine.syllablesOf(core0));}
            String held0=pickedSegs.allText();clearPicked();
            commit(held0+cand.text);setComp("");refreshCandidates();return;
        }
        int consumed=cand.consumed;
        int pickSylCount=0;
        String core=Engine.stripSentencePunct(cand.text);
        if(!english&&!passwordField){
            int n=consumed<=0||consumed>=composing.length()?composing.length():consumed;
            if(core.length()>=1&&core.charAt(0)>0x4e00)
                recordSeg(core,composing.substring(0,n),nine&&inputKind==0,inputKind);
            // accumulate this session's picks for user-word learning
            if(inputKind==0&&core.length()>=1&&core.charAt(0)>0x4e00){
                String code=composing.substring(0,n).replace("'","");
                String disp=nine?engine.bestPy9(code,prevContext(),null).replaceAll("[0-9]","")
                                 :engine.segmentDisplay(code);
                String[] syls=disp.split("'");
                if(syls.length!=core.length()){
                    syls=new String[core.length()];
                    for(int i=0;i<syls.length;i++){
                        String py=engine.pinyinOf(core.substring(i,i+1));
                        syls[i]=py==null?"":py;
                    }
                }
                boolean ok=true;
                for(String sy:syls)if(sy.isEmpty()||!Engine.isLegalSyllable(sy))ok=false;
                if(ok){sessionPickText.append(core);sessionPickSyl.addAll(Arrays.asList(syls));
                    pickSylCount=syls.length;
                    feedPhrase(core,syls);} // actual typed reading
                else clearSessionPick();
            }
        }
        pendingKey="";pendingIdx=-1;clearSelAndEdit();
        boolean pinyinMode=inputKind==0&&!english&&!passwordField;
        boolean partial=consumed>0&&consumed<composing.length();
        if(pinyinMode&&(partial||holdFinal)){
            // HELD pick (v2.7.32): the word/character replaces its
            // pinyin in the pinyin line (dark block), the rest
            // stays composing; NOTHING enters the input box until
            // the whole sentence is picked. Works the same from
            // the candidate bar and the dropdown; closing the
            // dropdown leaves the held blocks editable in the line.
            int n=partial?consumed:composing.length();
            String rest=partial?composing.substring(consumed):"";
            String pickedCode=composing.substring(0,n);
            leftTargetStart=Math.max(0,leftTargetStart-n);
            adjustForced(0,n,0);
            composing.setLength(0);composing.append(rest);
            pickedSegs.push(cand.text,pickedCode,pickSylCount);
            syncPicked();
            sendComposing(""); // held sentence stays out of the box
            setComp(composingDisplay());
        }else if(!partial){
            // sentence fully picked: held segments + this final
            // pick commit to the input box in ONE commit
            String held=pickedSegs.allText();
            clearPicked();
            composing.setLength(0);forcedSyl.clear();leftTargetStart=0;
            commit(held+(english&&!passwordField
                ?CommitPolicy.englishText(cand.text,userSpace):cand.text));
            setComp("");
            // session finished: a word assembled character by
            // character becomes a user word, direct candidate next
            // time; a single whole-word pick is already counted by
            // commit()/learn() and addUserWord no-ops for lexicon words
            if(sessionPickText.length()>=2
               &&sessionPickSyl.size()==sessionPickText.length()){
                String w=sessionPickText.toString();
                engine.addUserWord(w,sessionPickSyl.toArray(new String[0]));
                engine.learn(w);saveUser();
            }
            clearSessionPick();
        }else{
            // non-pinyin partial pick (wubi/stroke/english): old
            // behaviour, commit this word, rest keeps composing
            leftTargetStart=Math.max(0,leftTargetStart-consumed);
            String rest=composing.substring(consumed);
            adjustForced(0,consumed,0);
            composing.setLength(0);composing.append(rest);
            commit(cand.text);
            String restDisp=composingDisplay();
            setComp(restDisp);
            if(ic()!=null&&!restDisp.isEmpty())sendComposing(restDisp);
        }
        refreshCandidates();
    }
    private String composingDisplay(){
        if(composing.length()==0)return "";
        if(inputKind==2){
            StringBuilder sb=new StringBuilder();
            for(char c:composing.toString().toCharArray())
                sb.append(c=='1'?"一":c=='2'?"丨":c=='3'?"丿":c=='4'?"丶":"乙");
            return sb.toString();
        }
        if(inputKind==1)return composing.toString();
        if(nine&&!english&&!passwordField){
            // composing in the editor must be pinyin, never the digit code
            return engine.bestPy9(composing.toString(),prevContext(),forcedSnapshot(),compText).replaceAll("[0-9]","");
        }
        if(english||passwordField)return composing.toString();
        return engine.segmentDisplay(composing.toString(),compText);
    }
    private void refreshCandidates(){
        try{refreshCandidatesInner();}catch(Throwable t){logError("refreshCandidates",t);}
    }
    private void refreshCandidatesInner(){
        if(reselectSeg==null&&kb!=null)kb.setCompHighlightAll(false);
        if(passwordField){candGen++;setComp("密码");showCandidates(Collections.emptyList(),false);return;}
        if(emailSuffixMode&&composing.length()==0){showEmailSuffixes();return;}
        if(composing.length()==0&&pickedSegs.isEmpty())clearSessionPick();
        // held segments survive an empty remainder (delete path
        // reverts the last one to pinyin instead of losing it)
        // Candidate computation (Viterbi over the lexicon) runs on a
        // background thread so key taps / vibration / layout switch on
        // the UI thread never wait for it. Generation guard drops stale
        // results when typing fast.
        final int gen=++candGen;
        final String comp=composing.toString(), last=prevContext();
        final boolean isNine=nine,isEnglish=english,
            isAssoc=assocOn&&!sensitiveField&&!passwordField;
        final int kind=inputKind;
        final Map<Integer,String> forced=forcedSnapshot();
        final String prevDisp=compText; // last bubble display (tie-break only)
        // Show the pinyin line IMMEDIATELY on every keystroke, both
        // layouts: 26-key cheap segmentation, 9-key quick static-table
        // segmentation (no lexicon decode). The async result replaces
        // it with the exact display + candidates. Waiting for decode
        // left the composing line blank for a whole sentence when the
        // first decode was cold (2026-12-17).
        if(comp.isEmpty()){
            // Clear bubble + host composing NOW, synchronously.
            // Deferring to the async result stuck the last pinyin
            // letter on screen during a delete hold: every repeat
            // step (25ms) bumped candGen, so the queued empty-result
            // task always found itself superseded and dropped the
            // clear; it only landed after finger release stopped
            // the repeats (2026-12-17 field bug).
            setComp("");sendComposing("");
            if(pyEdit){exitPyEdit();editPos=-1;}
        }
        if(!comp.isEmpty()){
            String d;
            if(isEnglish||inputKind!=0)d=composingDisplay();
            else if(isNine){
                // keep already-decoded syllables stable, quick-segment
                // only the new tail (static table cannot tell xiang
                // from wang on 94264; the decoder already did)
                String prevCode=prevDisp==null?"":Engine.digitCode(prevDisp.replace("'",""));
                if(!prevCode.isEmpty()&&comp.startsWith(prevCode)&&comp.length()>prevCode.length()){
                    String tail=Engine.quickPy9(comp.substring(prevCode.length()));
                    d=prevDisp+(tail.isEmpty()?"":"'"+tail);
                }else d=Engine.quickPy9(comp);
            }
            else d=engine.segmentDisplay(comp,prevDisp);
            if(d==null||d.isEmpty())d=comp; // never blank pinyin line
            {
                setComp(d);
                if(pyEdit&&kb!=null){editPos=PinyinEdit.clampPos(editPos<0?comp.length():editPos,comp.length());kb.setPinyinEdit(true,editPos);}
                updateLeftColumn(d,comp);
                // Show composing pinyin in the host field NOW, not
                // after decode: waiting made typed text appear late
                // in the input box itself (2026-12-17). While
                // segments are HELD the sentence stays out of the
                // box entirely until fully picked (v2.7.32).
                sendComposing(pickedSegs.isEmpty()?d:"");
            }
        }
        submitCand(()->{
            if(gen!=candGen)return; // superseded before computing: skip entirely
            try{
                String disp; List<Engine.Cand> cands=new ArrayList<>();
                if(comp.isEmpty()){
                    disp="";
                    if(isAssoc&&!assocCleared)for(String w:engine.associate(last,14))cands.add(new Engine.Cand(w,0));
                    // idle (not typing): no symbol row on top; symbols
                    // live in the left column / symbol keyboard
                }else if(kind==1||kind==2){
                    disp=kind==2?comp.replace('1','一').replace('2','丨').replace('3','丿').replace('4','丶').replace('5','乙'):comp;
                    for(String w:(kind==1?engine.wubiCandidates(comp,30):engine.strokeCandidates(comp,30)))
                        cands.add(new Engine.Cand(w,comp.length()));
                }else if(isEnglish){
                    disp=comp;
                    // abc association OFF by default: letter-by-letter,
                    // no word candidates; abc underlined = association on
                    if(kb!=null&&kb.englishAssoc)
                        for(String w:engine.englishCandidates(comp,20))cands.add(new Engine.Cand(w,comp.length()));
                }else if(isNine){
                    disp=engine.bestPy9(comp,last,forced,prevDisp).replaceAll("[0-9]","");
                    cands=engine.candidates9C(comp,last,30,forced);
                }else{
                    disp=engine.segmentDisplay(comp,prevDisp);
                    cands=engine.candidatesC(comp,last,30);
                }
                // Engine not loaded yet: bestPy9 returns "" and the
                // async result wiped the quick pinyin line the user
                // just typed. Never blank a non-empty composing.
                if((disp==null||disp.isEmpty())&&!comp.isEmpty())
                    disp=isNine&&!isEnglish?Engine.quickPy9(comp):comp;
                final String fdisp=disp; final List<Engine.Cand> fcands=cands;
                ui.post(()->{
                    if(gen!=candGen)return;
                    setComp(fdisp);
                    sendComposing(pickedSegs.isEmpty()?fdisp:"");
                    showCandObjs(fcands,false,comp);
                    updateLeftColumn(fdisp,comp);
                    // v2.7.28: pinyin shown but candidates empty
                    // because the lexicon was still loading (or a
                    // transient empty result) must self-heal without
                    // another keystroke: re-refresh shortly while
                    // the same composing is still on screen.
                    if(!comp.equals(emptyRetryComp)){emptyRetryComp=comp;emptyRetryN=0;}
                    if(!comp.isEmpty()&&fcands.isEmpty()&&kind==0&&!isEnglish
                       &&emptyRetryN<20
                       &&comp.equals(composing.toString())){
                        emptyRetryN++;
                        ui.postDelayed(()->{
                            if(comp.equals(composing.toString())&&currentCands.isEmpty())
                                refreshCandidates();
                        },engine.isReady()?250:500);
                    }
                });
            }catch(Throwable t){logError("refreshCandidatesAsync",t);
                ui.post(()->{if(gen!=candGen)return;
                    setComp(comp.isEmpty()?"":comp);
                    if(!comp.isEmpty()){try{showCandObjs(freshCands(30),false,comp);}catch(Throwable ignored){}}});}
        });
    }
    private void showCandidates(List<String> cands,boolean hand){
        List<Engine.Cand> objs=new ArrayList<>();
        for(String c:cands)objs.add(new Engine.Cand(c,composing.length()));
        showCandObjs(objs,hand,composing.toString());
    }
    private void showCandObjs(List<Engine.Cand> cands,boolean hand,String forComp){
        currentCandObjs=new ArrayList<>(cands);
        currentCands=new ArrayList<>();
        for(Engine.Cand c:cands)currentCands.add(c.text);
        candForComposing=forComp;
        candSnapshot=new CandidateSnapshot(candGen,forComp,editPos);
        if(kb!=null)kb.setCandidates(compText,currentCands,hand);
    }
    // ---------- panels ----------
    private String openPanel="";
    private void hidePanel(){openPanel="";hideLayoutDropdown();if(panelBox!=null){panelBox.setVisibility(View.GONE);panelBox.removeAllViews();}if(kb!=null)kb.setVisibility(handMode?View.GONE:View.VISIBLE);}
    private void hideLayoutDropdown(){
        if(layoutDrop!=null&&layoutDrop.getParent()!=null)
            ((ViewGroup)layoutDrop.getParent()).removeView(layoutDrop);
        layoutDrop=null;
    }
    /** Layout dropdown ON the keyboard main page: tapping the layout
     *  button drops this list over the keyboard (which stays visible
     *  behind it); tap an item and the keyboard becomes that layout,
     *  tap anywhere else to dismiss. No separate page. */
    private void toggleLayoutDropdown(){
        if(layoutDrop!=null){hideLayoutDropdown();return;}
        if(kb==null||kb.getParent()==null)return;
        ViewGroup frame=(ViewGroup)root.getParent();
        if(frame==null)return;
        boolean dark=Prefs.dark(this);
        layoutDrop=new FrameLayout(this);
        layoutDrop.setOnClickListener(v->hideLayoutDropdown()); // outside tap
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(pal().panel);bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1),pal().panelStroke);
        card.setBackground(bg);card.setElevation(dp(8));
        card.setPadding(0,dp(2),0,dp(2));
        card.setOnClickListener(v->{}); // consume taps inside the card
        String[][] items={
            {"九宫格拼音","9"},{"26键拼音","26"},{"五笔","WUBI"},
            {"笔画","STROKE"},{"手写","HAND"},{"语音","VOICE"},{"剪贴板","CLIP"},{"常用语","PHRASE"},{"表情","EMOJI"},{"计算器","CALC"},{"游戏","GAME"},{"改错字","FIX"},{"高度调节","HEIGHT"},{"皮肤与设置","SETTINGS"}};
        for(int i=0;i<items.length;i++){
            String[] it=items[i];
            boolean cur=(it[1].equals("9")&&inputKind==0&&nine&&!english&&!handMode)
                ||(it[1].equals("26")&&inputKind==0&&!nine&&!handMode)
                ||(it[1].equals("WUBI")&&inputKind==1&&!handMode)
                ||(it[1].equals("STROKE")&&inputKind==2&&!handMode)
                ||(it[1].equals("HAND")&&handMode);
            TextView tv=sans(new TextView(this));
            tv.setText((cur?"✓ ":"    ")+it[0]);tv.setTextSize(15);
            tv.setSingleLine(true);tv.setIncludeFontPadding(false);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(dp(14),0,dp(14),0);
            tv.setTextColor(cur?pal().accent:pal().fg);
            tv.setOnClickListener(v->{
                hideLayoutDropdown();hidePanel();
                switch(it[1]){
                    case "9": if(handMode)setHandMode(false);setInputKind(0,true);break;
                    case "26": if(handMode)setHandMode(false);setInputKind(0,false);break;
                    case "WUBI": if(handMode)setHandMode(false);setInputKind(1,false);break;
                    case "STROKE": if(handMode)setHandMode(false);setInputKind(2,false);break;
                    case "HAND": setHandMode(true);break;
                    case "FIX": showFixOverlay();break;
                    case "HEIGHT": showHeightOverlay();break;
                    case "SETTINGS": showPanel("SETTINGS");break;
                    default: onTool(it[1]);break;
                }
            });
            card.addView(tv,new LinearLayout.LayoutParams(-1,dp(32))); // tighter row spacing
            if(i<items.length-1){
                View div=new View(this);
                div.setBackgroundColor(pal().divider);
                LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,1);
                dlp.leftMargin=dp(14);card.addView(div,dlp);
            }
        }
        FrameLayout.LayoutParams clp=new FrameLayout.LayoutParams(dp(152),-2);
        clp.gravity=Gravity.TOP|Gravity.END;
        clp.topMargin=dp(44);clp.rightMargin=dp(6); // drops from the layout button
        layoutDrop.addView(card,clp);
        frame.addView(layoutDrop,new FrameLayout.LayoutParams(-1,-1));
    }
    /** Keyboard height adjustable ON the keyboard: slider card pops
     *  up over the keyboard main page (keyboard stays visible behind
     *  it), dragging resizes live. Reached from the layout dropdown
     *  （高度调节）; no trip into Settings needed. */
    /** Compact tappable chip (Button's min height/padding made the
     *  height card huge with text floating in oversized boxes). */
    private TextView chip(String text,boolean dark){
        TextView tv=sans(new TextView(this));
        tv.setText(text);tv.setTextSize(13);tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);tv.setGravity(Gravity.CENTER);
        tv.setTextColor(pal().fg);
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(pal().chip);bg.setCornerRadius(dp(8));
        tv.setBackground(bg);
        return tv;
    }
    /** Explicit pick-again entry （改错字， v2.7.4): tap-to-fix in the
     *  editor is undiscoverable and some apps swallow the cursor
     *  event, so the layout dropdown also lists recently committed
     *  characters/words; tapping one locates it in the editor
     *  (nearest occurrence to the cursor) and re-opens its
     *  candidates for replacement. */
    private void showFixOverlay(){
        hideLayoutDropdown();
        if(passwordField){Toast.makeText(this,"密码框不记录，不能改错字",Toast.LENGTH_SHORT).show();return;}
        if(recentSegs.isEmpty()){
            Toast.makeText(this,"还没有可改的字，先打几个字再来",Toast.LENGTH_SHORT).show();return;
        }
        if(kb==null||root==null||root.getParent()==null)return;
        ViewGroup frame=(ViewGroup)root.getParent();
        boolean dark=Prefs.dark(this);
        layoutDrop=new FrameLayout(this);
        layoutDrop.setOnClickListener(v->hideLayoutDropdown());
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(pal().panel);bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1),pal().panelStroke);
        card.setBackground(bg);card.setElevation(dp(8));
        card.setPadding(dp(10),dp(6),dp(10),dp(6));
        card.setOnClickListener(v->{});
        TextView title=sans(new TextView(this));
        title.setText("改错字：点选错的字/词，再点正确的替换");
        title.setTextSize(14);title.setSingleLine(true);title.setIncludeFontPadding(false);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setTextColor(pal().fg);
        card.addView(title,new LinearLayout.LayoutParams(-1,dp(24)));
        // recent segments, newest first, de-duplicated, flowing chips
        List<Seg> segs=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(Seg seg:recentSegs){
            if(seen.add(seg.text))segs.add(seg);
            if(segs.size()>=18)break;
        }
        int maxW=getResources().getDisplayMetrics().widthPixels-dp(60);
        LinearLayout row=null;int rowW=0;
        for(final Seg seg:segs){
            TextView tv=chip(seg.text,dark);tv.setTextSize(16);
            tv.setPadding(dp(10),0,dp(10),0);
            tv.setOnClickListener(v->{hideLayoutDropdown();fixSeg(seg);});
            tv.measure(View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED),
                       View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            int w=tv.getMeasuredWidth()+dp(4);
            if(row==null||rowW+w>maxW){
                row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
                card.addView(row);rowW=0;
            }
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(34));
            lp.setMargins(dp(2),dp(2),dp(2),dp(2));
            row.addView(tv,lp);rowW+=w;
        }
        FrameLayout.LayoutParams clp=new FrameLayout.LayoutParams(maxW+dp(20),-2);
        clp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;
        clp.topMargin=dp(44);
        layoutDrop.addView(card,clp);
        frame.addView(layoutDrop,new FrameLayout.LayoutParams(-1,-1));
    }
    /** Locate a committed segment in the editor and re-open it. */
    private void fixSeg(Seg seg){
        try{
            if(ic()==null)return;
            // finish any composing sentence first (best decode), so
            // the segment search/replacement never eats live pinyin
            if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
            CharSequence bcs=ic().getTextBeforeCursor(300,0);
            CharSequence acs=ic().getTextAfterCursor(300,0);
            String before=bcs==null?"":bcs.toString();
            String after=acs==null?"":acs.toString();
            int bi=before.lastIndexOf(seg.text);
            int ai=after.indexOf(seg.text);
            if(bi<0&&ai<0){
                Toast.makeText(this,"输入框里没找到「"+seg.text+"」，可能已删掉或换了输入框",Toast.LENGTH_SHORT).show();
                return;
            }
            String gapB="",gapA="";int pre;
            int distB=bi<0?Integer.MAX_VALUE:before.length()-(bi+seg.text.length());
            int distA=ai<0?Integer.MAX_VALUE:ai;
            if(distB<=distA){pre=seg.text.length();gapB=before.substring(bi+seg.text.length());}
            else{pre=0;gapA=after.substring(0,ai);}
            openReselect(seg,pre,seg.text.length()-pre,false);
            if(reselectSeg==seg){reselectGapBefore=gapB;reselectGapAfter=gapA;highlightReselect();}
            else Toast.makeText(this,"「"+seg.text+"」没有其他候选",Toast.LENGTH_SHORT).show();
        }catch(Throwable t){logError("fixSeg",t);}
    }
    private void showHeightOverlay(){
        hideLayoutDropdown();
        if(kb==null||root==null||root.getParent()==null)return;
        ViewGroup frame=(ViewGroup)root.getParent();
        boolean dark=Prefs.dark(this);
        layoutDrop=new FrameLayout(this);
        layoutDrop.setOnClickListener(v->hideLayoutDropdown()); // outside tap closes
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(pal().panel);bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1),pal().panelStroke);
        card.setBackground(bg);card.setElevation(dp(8));
        card.setPadding(dp(10),dp(6),dp(10),dp(6));
        card.setOnClickListener(v->{}); // consume taps inside
        final int cur=Prefs.sp(this).getInt("kbHeight",100);
        final TextView label=sans(new TextView(this));
        label.setText("键盘高度："+cur+"%（拖动即时生效）");label.setTextSize(14);
        label.setSingleLine(true);label.setIncludeFontPadding(false);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setTextColor(pal().fg);
        card.addView(label,new LinearLayout.LayoutParams(-1,dp(20)));
        final SeekBar bar=new SeekBar(this);bar.setMax(70);bar.setProgress(cur-70);
        bar.setPadding(dp(4),0,dp(4),0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                int pct=70+prog;
                Prefs.sp(ImeService.this).edit().putInt("kbHeight",pct).commit();
                label.setText("键盘高度："+pct+"%（拖动即时生效）");
                if(kb!=null){kb.heightScale=pct/100f;kb.requestLayout();kb.invalidate();}
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        card.addView(bar,new LinearLayout.LayoutParams(-1,dp(28)));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        for(final int pct:new int[]{80,90,100,110,120,130}){
            TextView btn=chip(pct+"%",dark);
            btn.setOnClickListener(v->{
                Prefs.sp(this).edit().putInt("kbHeight",pct).commit();
                label.setText("键盘高度："+pct+"%（拖动即时生效）");bar.setProgress(pct-70);
                if(kb!=null){kb.heightScale=pct/100f;kb.requestLayout();kb.invalidate();}
            });
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(0,dp(30),1);
            blp.setMargins(dp(2),0,dp(2),0);row.addView(btn,blp);
        }
        card.addView(row);
        TextView done=chip("完成",dark);
        done.setOnClickListener(v->hideLayoutDropdown());
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,dp(30));
        dlp.topMargin=dp(4);card.addView(done,dlp);
        int w=getResources().getDisplayMetrics().widthPixels-dp(40);
        FrameLayout.LayoutParams clp=new FrameLayout.LayoutParams(w,-2);
        clp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;
        clp.topMargin=dp(44);
        layoutDrop.addView(card,clp);
        frame.addView(layoutDrop,new FrameLayout.LayoutParams(-1,-1));
    }
    /** Candidate long-press menu (v2.7.36): 置顶 / 减少推荐 /
     *  删除学习记录. Only local learning data is touched; the
     *  lexicon itself is never modified. */
    private void showCandidateMenu(String raw){
        if(passwordField||sensitiveField||raw==null)return;
        final String word=Engine.stripSentencePunct(raw);
        if(word.isEmpty())return;
        hideLayoutDropdown();
        if(kb==null||root==null||root.getParent()==null)return;
        ViewGroup frame=(ViewGroup)root.getParent();
        layoutDrop=new FrameLayout(this);
        layoutDrop.setOnClickListener(v->hideLayoutDropdown());
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg=
            new android.graphics.drawable.GradientDrawable();
        bg.setColor(pal().panel);bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1),pal().panelStroke);
        card.setBackground(bg);card.setElevation(dp(8));
        card.setPadding(dp(14),dp(10),dp(14),dp(10));
        card.setOnClickListener(v->{});
        TextView title=sans(new TextView(this));
        title.setText("「"+word+"」");title.setTextSize(17);
        title.setIncludeFontPadding(false);title.setTextColor(pal().fg);
        card.addView(title);
        String[][] acts={{"置顶（以后优先出现）","pin"},
                         {"减少推荐（不再靠前）","demote"},
                         {"删除学习记录（忘掉这个词的习惯）","forget"}};
        for(String[] a:acts){
            TextView tv=sans(new TextView(this));
            tv.setText(a[0]);tv.setTextSize(15);
            tv.setIncludeFontPadding(false);
            tv.setPadding(0,dp(10),0,dp(10));
            tv.setTextColor(pal().fg);
            final String act=a[1];
            tv.setOnClickListener(v->{
                hideLayoutDropdown();
                switch(act){
                    case "pin":engine.pinCandidate(word);
                        Toast.makeText(this,"已置顶「"+word+"」",
                            Toast.LENGTH_SHORT).show();break;
                    case "demote":engine.demoteCandidate(word);
                        Toast.makeText(this,"已减少推荐「"+word+"」",
                            Toast.LENGTH_SHORT).show();break;
                    default:engine.forgetLearning(word);
                        Toast.makeText(this,"已删除「"+word+"」的学习记录",
                            Toast.LENGTH_SHORT).show();break;
                }
                saveUser();
                if("EXPAND".equals(openPanel))rebuildExpand();
                else refreshCandidates();
            });
            card.addView(tv);
        }
        FrameLayout.LayoutParams clp=new FrameLayout.LayoutParams(
            getResources().getDisplayMetrics().widthPixels-dp(80),-2);
        clp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;
        clp.topMargin=dp(64);
        layoutDrop.addView(card,clp);
        frame.addView(layoutDrop,new FrameLayout.LayoutParams(-1,-1));
    }
    private void showPanel(String name){
        if(openPanel.equals(name)){hidePanel();return;}
        openPanel=name;
        panelBox.removeAllViews();panelBox.setVisibility(View.VISIBLE);
        kb.setVisibility(View.GONE);
        switch(name){
            case "EXPAND": panelExpand();break;
            case "HEIGHT": panelHeight();break;
            case "SETTINGS": panelSettings();break;
            case "CLIP": panelClip();break;
            case "PHRASE": panelPhrase();break;
            case "EMOJI": panelEmoji();break;
        }
    }
    private TextView panelTitle(String t){
        TextView tv=sans(new TextView(this));tv.setText(t);tv.setTextSize(14);
        tv.setPadding(dp(12),dp(8),dp(12),dp(4));
        tv.setTextColor(pal().muted);
        return tv;
    }
    private ScrollView panelScroll(LinearLayout content){
        ScrollView sv=new ScrollView(this);sv.addView(content);
        sv.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(220)));
        return sv;
    }
    private void setInputKind(int kind,boolean nineLayout){
        if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
        inputKind=kind;english=false;
        if(kind==0)nine=nineLayout;
        pendingKey="";pendingIdx=-1;clearSelAndEdit();forcedSyl.clear();leftTargetStart=0;
        gameMode=false;
        Prefs.sp(this).edit().putInt("inputKind",kind).putBoolean("nine",nine).apply();
        if(kb!=null){kb.inputKind=kind;kb.nine=nine;kb.english=false;kb.mode=0;
            kb.resetTouchState();kb.requestLayout();kb.invalidate();}
        setComp(kind==1?"五笔输入（86版，基础可用）":kind==2?"笔画输入：一丨丿丶乙（基础可用）":"");
        refreshCandidates();
    }
    // ---- candidate expand page (screenshot layout, v2.6.7) ----
    // Pinyin small at upper-left; 拼音/笔画/英文 tab pill + ^ back.
    // Left: first character's all possible pinyin (mie/nie/mi/ni,
    // scrollable, tap to filter), 单字/全部 in the 5th-row cell.
    // Right: 5 candidate rows, fixed height, brighter divider
    // lines, delete cell bottom-right. Same panel, no new page.
    private int expandTab=0;          // 0 拼音 1 笔画 2 英文
    private int expandSylIdx=0;       // syllable position being filtered
    private String expandFilter=null; // tapped syllable / stroke digit
    private boolean expandSingle=false;
    private int expandKind=0; // 0全部 1单字 2纠错 3短语 (v2.7.36)
    private void rebuildExpand(){openPanel="";showPanel("EXPAND");}
    /** After a pick on the candidate page: if pinyin remains, stay
     *  on the page rebuilt for the remainder (filter reset to the
     *  new first syllable); sentence finished -> back to keyboard. */
    private void afterExpandPick(){
        if(composing.length()>0&&reselectSeg==null&&!handMode){
            expandFilter=null;expandSylIdx=0;
            rebuildExpand();
        }else hidePanel();
    }
    private TextView expandChip(String text,boolean active){
        TextView tv=chip(text,Prefs.dark(this));
        if(active){
            android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
            bg.setColor(pal().accent);bg.setCornerRadius(dp(8));tv.setBackground(bg);
            tv.setTextColor(0xFFFFFFFF);
        }
        return tv;
    }
    private void panelExpand(){
        cancelHwAuto();
        boolean dark=Prefs.dark(this);
        String comp=composing.toString();
        String[] syls=compText.isEmpty()?new String[0]:compText.split("'");
        if(expandSylIdx>=syls.length)expandSylIdx=0;
        int divider=pal().divider; // brighter row divider (screenshot)
        int fgCol=pal().fg;
        // ---- header: pinyin small at upper-left, then tab pill ----
        LinearLayout pyRow=new LinearLayout(this);
        pyRow.setOrientation(LinearLayout.HORIZONTAL);
        pyRow.setPadding(dp(10),0,dp(8),0);
        pyRow.setGravity(Gravity.CENTER_VERTICAL);
        // held segments first: dark blocks in the dropdown header
        // too, tap a wrong one -> back to pinyin, second pick here
        List<String> heldTexts=pickedSegs.texts();
        for(int hi=0;hi<heldTexts.size();hi++){
            final int hidx=hi;
            TextView hv=sans(new TextView(this));
            hv.setText(heldTexts.get(hi));hv.setTextSize(13);
            hv.setIncludeFontPadding(false);
            hv.setPadding(dp(6),dp(3),dp(6),dp(3));
            android.graphics.drawable.GradientDrawable hbg=
                new android.graphics.drawable.GradientDrawable();
            hbg.setColor(pal().dark?0xFF4B5563:0xFF374151);
            hbg.setCornerRadius(dp(4));hv.setBackground(hbg);
            hv.setTextColor(0xFFFFFFFF);
            hv.setOnClickListener(v->{
                revertPicked(hidx);
                expandFilter=null;expandSylIdx=0;
                rebuildExpand();
            });
            pyRow.addView(hv);
            View sp=new View(this);
            pyRow.addView(sp,new LinearLayout.LayoutParams(dp(3),dp(1)));
        }
        if(syls.length==0){
            TextView tv=sans(new TextView(this));
            tv.setText(handMode?"手写候选":(reselectSeg!=null?"重选":"候选"));
            tv.setTextSize(13);tv.setIncludeFontPadding(false);
            tv.setTextColor(fgCol);
            pyRow.addView(tv);
        }else{
            for(int i=0;i<syls.length;i++){
                final int idx=i;
                TextView tv=sans(new TextView(this));
                tv.setText(syls[i]+(i<syls.length-1?"'":""));
                tv.setTextSize(13);tv.setIncludeFontPadding(false);
                tv.setPadding(dp(1),dp(3),dp(1),dp(3));
                tv.setTextColor(idx==expandSylIdx&&expandTab==0?pal().accent:fgCol);
                tv.setOnClickListener(v->{
                    expandTab=0;expandSylIdx=idx;expandFilter=syls[idx];
                    rebuildExpand();
                });
                pyRow.addView(tv);
            }
        }
        HorizontalScrollView pyScroll=new HorizontalScrollView(this);
        pyScroll.setHorizontalScrollBarEnabled(false);
        pyScroll.addView(pyRow);
        panelBox.addView(pyScroll,new LinearLayout.LayoutParams(-1,dp(22)));
        // tab pill centred, ^ (back to keyboard) at right (screenshot)
        LinearLayout tabRow=new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setPadding(dp(8),dp(2),dp(4),dp(4));
        View spacerL=new View(this);
        tabRow.addView(spacerL,new LinearLayout.LayoutParams(0,dp(1),1));
        LinearLayout pill=new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        android.graphics.drawable.GradientDrawable pillBg=
            new android.graphics.drawable.GradientDrawable();
        pillBg.setColor(pal().chip);pillBg.setCornerRadius(dp(21));
        pill.setBackground(pillBg);pill.setPadding(dp(3),dp(3),dp(3),dp(3));
        String[] tabs={"拼音","笔画","英文"};
        for(int i=0;i<tabs.length;i++){
            final int tab=i;
            TextView tv=sans(new TextView(this));
            tv.setText(tabs[i]);tv.setTextSize(15);tv.setSingleLine(true);
            tv.setIncludeFontPadding(false);tv.setGravity(Gravity.CENTER);
            if(expandTab==tab){
                android.graphics.drawable.GradientDrawable ab=
                    new android.graphics.drawable.GradientDrawable();
                ab.setColor(pal().key);ab.setCornerRadius(dp(18));
                tv.setBackground(ab);tv.setTextColor(fgCol);
            }else tv.setTextColor(pal().muted);
            tv.setOnClickListener(v->{expandTab=tab;expandFilter=null;rebuildExpand();});
            pill.addView(tv,new LinearLayout.LayoutParams(dp(58),dp(36)));
        }
        tabRow.addView(pill);
        View spacerR=new View(this);
        tabRow.addView(spacerR,new LinearLayout.LayoutParams(0,dp(1),1));
        TextView up=sans(new TextView(this));
        up.setText("∧");up.setTextSize(20);up.setGravity(Gravity.CENTER);
        up.setIncludeFontPadding(false);up.setTextColor(fgCol);
        up.setOnClickListener(v->hidePanel());
        tabRow.addView(up,new LinearLayout.LayoutParams(dp(44),dp(40)));
        panelBox.addView(tabRow);
        // kind filter chips (v2.7.36): 全部/单字/纠错/短语.
        // 纠错 = reading does not spell the typed code exactly
        // (tolerant/jianpin/completion candidates); 短语 = 3+ chars.
        {
            LinearLayout chips=new LinearLayout(this);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            chips.setPadding(dp(10),0,dp(10),dp(4));
            String[] kinds={"全部","单字","纠错","短语"};
            for(int i=0;i<kinds.length;i++){
                final int k=i;
                TextView tv=expandChip(kinds[i],expandKind==k);
                tv.setTextSize(13);tv.setGravity(Gravity.CENTER);
                tv.setPadding(dp(14),dp(4),dp(14),dp(4));
                tv.setOnClickListener(v->{
                    expandKind=k;expandSingle=(k==1);rebuildExpand();});
                LinearLayout.LayoutParams lp=
                    new LinearLayout.LayoutParams(-2,-2);
                lp.setMargins(0,0,dp(8),0);
                chips.addView(tv,lp);
            }
            panelBox.addView(chips);
        }
        // ---- middle: left pinyin column + 5-row candidate grid ----
        // Row height 46dp x 5 rows; left column 4 option rows +
        // 单字/全部 in the 5th row; delete cell bottom-right.
        final int rowH=dp(46);
        LinearLayout middle=new LinearLayout(this);
        middle.setOrientation(LinearLayout.HORIZONTAL);
        String curSyl=syls.length>0?syls[expandSylIdx]:null;
        List<String> leftLabels=new ArrayList<>(),leftValues=new ArrayList<>();
        if(expandTab==0&&curSyl!=null&&inputKind==0&&!handMode){
            // same list as main keyboard left column: first
            // character's all possible pinyin, longest first
            for(String o:engine.syllableColumnOptions(syls,expandSylIdx,nine&&inputKind==0)){
                leftLabels.add(o);leftValues.add(o);
            }
        }else if(expandTab==1){
            String[] st={"一","丨","丿","丶","乙"};
            for(int i=0;i<st.length;i++){leftLabels.add(st[i]);leftValues.add(""+(i+1));}
        }
        LinearLayout leftBox=new LinearLayout(this);
        leftBox.setOrientation(LinearLayout.VERTICAL);
        leftBox.setBackgroundColor(pal().leftBg);
        {
            LinearLayout col=new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            for(int i=0;i<leftLabels.size();i++){
                final String val=leftValues.get(i);
                boolean active=val.equals(expandFilter)
                    ||(expandFilter==null&&expandTab==0&&val.equals(curSyl));
                TextView tv=sans(new TextView(this));
                tv.setText(leftLabels.get(i));tv.setTextSize(15);
                tv.setSingleLine(true);tv.setIncludeFontPadding(false);
                tv.setGravity(Gravity.CENTER);
                tv.setTextColor(active?pal().accent:fgCol);
                if(active)tv.setBackgroundColor(pal().accentSoft);
                tv.setOnClickListener(v->{expandFilter=val;rebuildExpand();});
                col.addView(tv,new LinearLayout.LayoutParams(-1,rowH-dp(1)));
                View div=new View(this);div.setBackgroundColor(divider);
                col.addView(div,new LinearLayout.LayoutParams(-1,dp(1)));
            }
            ScrollView colScroll=new ScrollView(this);
            colScroll.setVerticalScrollBarEnabled(false);
            colScroll.addView(col);
            leftBox.addView(colScroll,new LinearLayout.LayoutParams(-1,rowH*4));
            // 单字/全部 in the 5th-row left cell (screenshot)
            LinearLayout singleAll=new LinearLayout(this);
            singleAll.setOrientation(LinearLayout.HORIZONTAL);
            singleAll.setGravity(Gravity.CENTER);
            TextView single=sans(new TextView(this));
            single.setText("单字");single.setTextSize(13);single.setIncludeFontPadding(false);
            single.setTextColor(expandSingle?fgCol:pal().muted);
            single.setOnClickListener(v->{expandSingle=true;expandKind=1;rebuildExpand();});
            TextView slash=sans(new TextView(this));
            slash.setText("/");slash.setTextSize(13);slash.setIncludeFontPadding(false);
            slash.setTextColor(pal().muted);
            TextView allBtn=sans(new TextView(this));
            allBtn.setText("全部");allBtn.setTextSize(15);allBtn.setIncludeFontPadding(false);
            allBtn.setTextColor(!expandSingle?fgCol:pal().muted);
            allBtn.setOnClickListener(v->{expandSingle=false;expandKind=0;expandFilter=null;rebuildExpand();});
            singleAll.addView(single);singleAll.addView(slash);singleAll.addView(allBtn);
            leftBox.addView(singleAll,new LinearLayout.LayoutParams(-1,rowH));
        }
        middle.addView(leftBox,new LinearLayout.LayoutParams(dp(72),rowH*5));
        // candidate items: {text, kind, spanStart, spanEnd, candObj}
        // kind 0 normal pick, 1 syllable-span pick, 2 english, 3 reselect-char
        List<Object[]> items=new ArrayList<>();
        if(handMode){
            for(String c:handCands)items.add(new Object[]{c,0,0,0,new Engine.Cand(c,0)});
        }else if(expandTab==2){
            String letters=comp.replace("'","");
            if(nine&&inputKind==0)letters=compText.replace("'","");
            for(String w:engine.englishCandidates(letters,60))
                items.add(new Object[]{w,2,0,0,null});
            if(items.isEmpty()&&!letters.isEmpty())
                items.add(new Object[]{letters,2,0,0,null});
        }else if(expandTab==0&&expandFilter!=null&&curSyl!=null&&inputKind==0){
            int spanStart=sylOffset(comp,syls,expandSylIdx);
            // filter syllable may absorb following keys (mie = ni +
            // next digit): it consumes its own length, not curSyl's
            int spanEnd=Math.min(comp.length(),spanStart+expandFilter.length());
            for(String c:engine.charsForSyllable(expandFilter,80))
                items.add(new Object[]{c,reselectSeg!=null?3:1,spanStart,spanEnd,null});
            if(expandSylIdx+1<syls.length){
                int end2=Math.min(comp.length(),
                    spanEnd+syls[expandSylIdx+1].length());
                for(String w:engine.wordsForSyllablePair(expandFilter,syls[expandSylIdx+1],24))
                    items.add(new Object[]{w,reselectSeg!=null?3:1,spanStart,end2,null});
            }
        }else{
            List<Engine.Cand> all;
            if(reselectSeg!=null||comp.isEmpty())all=currentCandObjs;
            else all=freshCands(80);
            for(Engine.Cand c:all){
                if(expandTab==1&&expandFilter!=null){
                    String sc=c.text.isEmpty()?null:engine.strokeCodeOf(c.text.substring(0,1));
                    if(sc==null||!sc.startsWith(expandFilter))continue;
                }
                items.add(new Object[]{c.text,0,0,0,c});
            }
        }
        if(expandTab!=2&&expandKind==1)
            items.removeIf(o->((String)o[0]).length()!=1);
        else if(expandTab!=2&&expandKind==3)
            items.removeIf(o->Engine.stripSentencePunct((String)o[0]).length()<3);
        else if(expandTab!=2&&expandKind==2){
            final String compF=comp,curF=curSyl,filF=expandFilter;
            items.removeIf(o->{
                String core=Engine.stripSentencePunct((String)o[0]);
                int kind=(Integer)o[1];
                if(kind==1||kind==3) // syllable-span pick
                    return filF==null||filF.equals(curF);
                String[] syl=engine.syllablesOf(core);
                if(syl==null)return false; // unknown reading: keep
                String full=String.join("",syl);
                StringBuilder ini=new StringBuilder();
                for(String sy:syl)ini.append(sy.charAt(0));
                String typed=compF.replace("'","");
                if(nine&&inputKind==0)
                    return Engine.digitCode(full).equals(typed)
                        ||Engine.digitCode(ini.toString()).equals(typed);
                return full.equals(typed)||ini.toString().equals(typed);
            });
        }
        // right grid: exactly 5 rows visible, fixed row height,
        // brighter divider line between rows, scroll for more.
        // Order = whole sentence, front half, first words, then
        // alternatives (Engine tiers), flowing left to right.
        LinearLayout rows=new LinearLayout(this);rows.setOrientation(LinearLayout.VERTICAL);
        int gridW=getResources().getDisplayMetrics().widthPixels-dp(72);
        LinearLayout row=null;int rowW=0;
        if(items.isEmpty()){
            TextView tv=sans(new TextView(this));
            tv.setText("没有符合的候选，点左侧拼音或切到全部看看");
            tv.setTextSize(14);tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(dp(12),0,dp(12),0);
            tv.setTextColor(pal().muted);
            rows.addView(tv,new LinearLayout.LayoutParams(-1,rowH));
        }
        for(Object[] o:items){
            final String text=(String)o[0];final int kind=(Integer)o[1];
            final int spanStart=(Integer)o[2],spanEnd=(Integer)o[3];
            final Engine.Cand cand=(Engine.Cand)o[4];
            TextView tv=sans(new TextView(this));tv.setText(text);tv.setTextSize(19);
            tv.setSingleLine(true);tv.setIncludeFontPadding(false);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(dp(12),0,dp(12),0);
            tv.setTextColor(fgCol);
            tv.setOnClickListener(v->{
                // v2.6.9: picking on the candidate page must NOT bounce
                // back to the 9-key page after every character. Commit
                // first, then stay on this page (rebuilt for the
                // remaining pinyin) so the user keeps picking the rest
                // of the sentence here; only leave when nothing is
                // left composing (sentence done) or the pick was a
                // one-off (english / reselect / handwriting). Manual
                // return is the ^ button in the header.
                if(kind==2){
                    composing.setLength(0);forcedSyl.clear();clearSelAndEdit();
                    String heldExp=pickedSegs.allText();clearPicked();
                    commit(heldExp+text+" ");setComp("");refreshCandidates();
                    hidePanel();
                }else if(kind==1){
                    pickSyllableSpan(spanStart,spanEnd,text);
                    afterExpandPick();
                }else if(kind==3){
                    Seg seg=reselectSeg;
                    String[] ss=compText.split("'");
                    String nt=text;
                    if(seg!=null&&seg.text.length()==ss.length&&expandSylIdx<seg.text.length()
                       &&text.length()==1)
                        nt=seg.text.substring(0,expandSylIdx)+text
                          +seg.text.substring(expandSylIdx+1);
                    applyReselect(new Engine.Cand(nt,seg==null?0:seg.code.length()));
                    hidePanel();
                }else if(reselectSeg!=null){applyReselect(cand);hidePanel();}
                else if(handMode){cancelHwAuto();handCands=new ArrayList<>();commit(text);hw.clear();hidePanel();}
                else if(candSnapshot!=null&&!candSnapshot.matches(composing.toString(),editPos)){
                    hidePanel();refreshCandidates();
                }
                else{pick(cand);afterExpandPick();}
            });
            tv.setOnLongClickListener(v->{showCandidateMenu(text);return true;});
            tv.measure(View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED),
                       View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            int w=tv.getMeasuredWidth();
            if(row==null||rowW+w>gridW){
                if(row!=null){
                    View div=new View(this);div.setBackgroundColor(divider);
                    rows.addView(div,new LinearLayout.LayoutParams(-1,dp(1)));
                }
                row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                rows.addView(row,new LinearLayout.LayoutParams(-1,rowH-dp(1)));
                rowW=0;
            }
            row.addView(tv,new LinearLayout.LayoutParams(w,rowH-dp(1)));
            rowW+=w;
        }
        FrameLayout rightBox=new FrameLayout(this);
        ScrollView gridScroll=new ScrollView(this);
        gridScroll.setVerticalScrollBarEnabled(false);
        gridScroll.addView(rows);
        rightBox.addView(gridScroll,new FrameLayout.LayoutParams(-1,rowH*5));
        // delete cell bottom-right, 5th row (screenshot)
        TextView del=sans(new TextView(this));
        del.setText("⌫");del.setTextSize(20);del.setGravity(Gravity.CENTER);
        del.setIncludeFontPadding(false);del.setTextColor(fgCol);
        del.setBackgroundColor(pal().func);
        del.setOnClickListener(v->{
            deleteOne();
            if(composing.length()==0&&reselectSeg==null){hidePanel();refreshCandidates();}
            else rebuildExpand();
        });
        FrameLayout.LayoutParams dlp=new FrameLayout.LayoutParams(dp(72),rowH);
        dlp.gravity=Gravity.BOTTOM|Gravity.RIGHT;
        rightBox.addView(del,dlp);
        middle.addView(rightBox,new LinearLayout.LayoutParams(0,rowH*5,1));
        panelBox.addView(middle);
    }
    /** Pick a character/word for one syllable span of the composing
     *  sentence (dropdown filter): the prefix settles into HELD
     *  segments, this character is held too, the suffix keeps
     *  composing -- nothing enters the input box until the whole
     *  sentence is picked (v2.7.32). Suffix empty = sentence done,
     *  held text commits at once. */
    private void pickSyllableSpan(int start,int end,String text){
        String comp=composing.toString();
        if(start<0||end<start||end>comp.length()){refreshCandidates();return;}
        String code=comp.substring(start,end);
        String prefix=comp.substring(0,start);
        String suffix=comp.substring(end);
        if(suffix.startsWith("'"))suffix=suffix.substring(1);
        composing.setLength(0);composing.append(prefix);
        forcedSyl.clear();clearSelAndEdit();leftTargetStart=0;
        if(prefix.length()>0){
            holdFinal=true;
            try{commitAllComposing();}finally{holdFinal=false;}
        }
        recordSeg(text,code,nine&&inputKind==0,inputKind);
        // session learning counts the span pick like a bar pick
        String core=Engine.stripSentencePunct(text);
        String[] syls=engine.syllablesOf(core);
        int sylN=0;
        if(syls!=null&&syls.length==core.length()){
            sessionPickText.append(core);
            sessionPickSyl.addAll(Arrays.asList(syls));
            sylN=syls.length;
            feedPhrase(core,syls);
        }
        pickedSegs.push(text,code,sylN);syncPicked();
        composing.setLength(0);composing.append(suffix);
        expandFilter=null;expandSylIdx=0;
        if(suffix.length()>0){
            sendComposing(""); // held sentence stays out of the box
            setComp(composingDisplay());
        }else{
            // whole sentence picked: commit held text at once
            String held=pickedSegs.allText();clearPicked();
            forcedSyl.clear();leftTargetStart=0;
            commit(held);
            setComp("");
            if(sessionPickText.length()>=2
               &&sessionPickSyl.size()==sessionPickText.length()){
                String w=sessionPickText.toString();
                engine.addUserWord(w,sessionPickSyl.toArray(new String[0]));
                engine.learn(w);saveUser();
            }
            clearSessionPick();
        }
        refreshCandidates();
    }

    /** In-IME settings hub (v2.7.20), reached via ⚙ on the candidate
     *  bar or 皮肤与设置 in the layout dropdown. Skins, fixed keyboard
     *  height, and the common toggles in one place; everything
     *  persists with commit() and applies immediately. */
    private void panelSettings(){
        final SharedPreferences sp=Prefs.sp(this);
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(panelTitle("设置中心（长按回车键或点候选栏 ⚙ 打开）"));
        content.addView(panelTitle("键盘皮肤（点选立即生效，重启不丢）"));
        // skin chips, 4 per row, chip bg = skin key color
        LinearLayout row=null;
        for(int i=0;i<Skin.NAMES.length;i++){
            if(i%4==0){row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);content.addView(row);}
            final int id=i;
            Skin pal=i==0?Skin.LIGHT:Skin.SKINS[i-1];
            TextView tv=sans(new TextView(this));
            tv.setText((Prefs.skinId(this)==i?"✓ ":"")+Skin.NAMES[i].replace("（深/浅色）",""));
            tv.setTextSize(13);tv.setSingleLine(true);tv.setGravity(Gravity.CENTER);
            tv.setTextColor(pal.fg);
            android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
            bg.setColor(Prefs.skinId(this)==i?pal.accentSoft:pal.key);
            bg.setCornerRadius(dp(8));bg.setStroke(dp(Prefs.skinId(this)==i?2:1),
                Prefs.skinId(this)==i?pal.accent:pal.divider);
            tv.setBackground(bg);
            tv.setOnClickListener(v->{
                Prefs.setSkinId(this,id);
                if(kb!=null){kb.skin=pal();kb.dark=kb.skin.dark;kb.invalidate();}
                if(hw!=null){hw.skin=pal();hw.dark=hw.skin.dark;}
                if(root!=null)root.setBackgroundColor(pal().bg);
                openPanel="";showPanel("SETTINGS");
            });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(38),1);
            lp.setMargins(dp(3),dp(3),dp(3),dp(3));row.addView(tv,lp);
        }
        // height: fixed height, slider + presets (stable after change)
        content.addView(panelTitle("键盘高度（固定高度，调好后不再跳变）"));
        final TextView hLabel=panelTitle("当前高度："+sp.getInt("kbHeight",100)+"%");
        content.addView(hLabel);
        SeekBar bar=new SeekBar(this);bar.setMax(55);
        bar.setProgress(Math.max(0,Math.min(55,sp.getInt("kbHeight",100)-85)));
        bar.setPadding(dp(8),0,dp(8),0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                int pct=85+prog;
                sp.edit().putInt("kbHeight",pct).commit();
                hLabel.setText("当前高度："+pct+"%");
                if(kb!=null){kb.heightScale=pct/100f;kb.requestLayout();kb.invalidate();}
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        content.addView(bar,new LinearLayout.LayoutParams(-1,dp(28)));
        // toggles
        content.addView(panelTitle("常用开关（点按切换，立即生效）"));
        addToggle(content,"深/浅色（跟随系统皮肤时）",
            new String[]{"跟随系统","浅色","深色"}[sp.getInt("theme",0)],v->{
                sp.edit().putInt("theme",(sp.getInt("theme",0)+1)%3).commit();
                if(kb!=null){kb.skin=pal();kb.dark=kb.skin.dark;kb.invalidate();}
                if(root!=null)root.setBackgroundColor(pal().bg);
                openPanel="";showPanel("SETTINGS");});
        addToggle(content,"按键震动",sp.getInt("vib",40)>0?"开":"关",v->{
            sp.edit().putInt("vib",sp.getInt("vib",40)>0?0:40).commit();
            openPanel="";showPanel("SETTINGS");});
        addToggle(content,"按键音效",sp.getBoolean("sound",false)?"开":"关",v->{
            sp.edit().putBoolean("sound",!sp.getBoolean("sound",false)).commit();
            openPanel="";showPanel("SETTINGS");});
        addToggle(content,"abc 英文联想",Prefs.englishAssoc(this)?"开":"关",v->{
            Prefs.setEnglishAssoc(this,!Prefs.englishAssoc(this));
            if(kb!=null){kb.englishAssoc=Prefs.englishAssoc(this);kb.invalidate();}
            openPanel="";showPanel("SETTINGS");});
        addToggle(content,"智能联想",assocOn?"开":"关",v->{onTool("ASSOC");
            openPanel="";showPanel("SETTINGS");});
        addToggle(content,"整句自动标点",sp.getBoolean("autoPunct",true)?"开":"关",v->{
            sp.edit().putBoolean("autoPunct",!sp.getBoolean("autoPunct",true)).commit();
            openPanel="";showPanel("SETTINGS");});
        String[][] fuzzies={{"fuzzyZCS","模糊音 平翘舌"},{"fuzzyNL","模糊音 n/l"},
            {"fuzzyNasal","模糊音 前后鼻音"},{"fuzzyFH","模糊音 f/h"}};
        boolean[] fdef={true,false,true,false};
        for(int i=0;i<fuzzies.length;i++){
            final String k=fuzzies[i][0];final boolean d=fdef[i];
            addToggle(content,fuzzies[i][1],sp.getBoolean(k,d)?"开":"关",v->{
                sp.edit().putBoolean(k,!sp.getBoolean(k,d)).commit();applyFuzzy();
                openPanel="";showPanel("SETTINGS");});
        }
        // lexicon / model update toggles + manual check (download only)
        content.addView(panelTitle("词库与模型更新（只下载，绝不上传输入内容）"));
        addToggle(content,"词库更新（检查时下载词库文件）",Prefs.lexUpdate(this)?"开":"关",v->{
            sp.edit().putBoolean("lexUpdate",!Prefs.lexUpdate(this)).commit();
            openPanel="";showPanel("SETTINGS");});
        addToggle(content,"模型升级（语音模型随版本更新）",Prefs.modelUpdate(this)?"开":"关",v->{
            sp.edit().putBoolean("modelUpdate",!Prefs.modelUpdate(this)).commit();
            openPanel="";showPanel("SETTINGS");});
        addToggle(content,"联网更新总开关",Prefs.netEnabled(this)?"开":"关",v->{
            sp.edit().putBoolean("net",!Prefs.netEnabled(this)).commit();
            openPanel="";showPanel("SETTINGS");});
        final TextView updStatus=panelTitle("当前版本："+sp.getString("modelVersion",Updater.MODEL_VERSION));
        content.addView(updStatus);
        TextView check=chip("检查词库/模型更新",Prefs.dark(this));
        check.setOnClickListener(v->{
            updStatus.setText("检查中…");
            Updater.check(this,st->ui.post(()->updStatus.setText(
                st+(Prefs.modelUpdate(this)?"":"（模型升级开关关）"))));
        });
        LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-1,dp(38));
        clp.setMargins(dp(6),dp(4),dp(6),dp(8));content.addView(check,clp);
        panelBox.addView(panelScroll(content));
        addCloseBtn();
    }
    private void addToggle(LinearLayout parent,String name,String state,View.OnClickListener fn){
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        TextView tv=sans(new TextView(this));tv.setText(name);tv.setTextSize(15);
        tv.setTextColor(pal().fg);tv.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(tv,new LinearLayout.LayoutParams(0,dp(40),1));
        TextView st=chip(state,Prefs.dark(this));
        st.setOnClickListener(fn);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(96),dp(34));
        lp.setMargins(dp(4),dp(3),dp(8),dp(3));row.addView(st,lp);
        parent.addView(row);
    }
    /** Keyboard height, adjustable right from the toolbar (live). */
    private void panelHeight(){
        panelBox.addView(panelTitle("键盘高度（拖动即时生效，9键/26键都适用）"));
        final TextView label=panelTitle("");
        final int cur=Prefs.sp(this).getInt("kbHeight",100);
        label.setText("当前高度："+cur+"%");
        panelBox.addView(label);
        SeekBar bar=new SeekBar(this);bar.setMax(70);bar.setProgress(cur-70);
        bar.setPadding(dp(8),0,dp(8),0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                int pct=70+prog;
                Prefs.sp(ImeService.this).edit().putInt("kbHeight",pct).commit();
                label.setText("当前高度："+pct+"%");
                if(kb!=null){kb.heightScale=pct/100f;kb.requestLayout();kb.invalidate();}
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        panelBox.addView(bar,new LinearLayout.LayoutParams(-1,dp(28)));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        for(final int pct:new int[]{80,90,100,110,120,130}){
            TextView btn=chip(pct+"%",Prefs.dark(this));
            btn.setOnClickListener(v->{
                Prefs.sp(this).edit().putInt("kbHeight",pct).commit();
                label.setText("当前高度："+pct+"%");bar.setProgress(pct-70);
                if(kb!=null){kb.heightScale=pct/100f;kb.requestLayout();kb.invalidate();}
            });
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(0,dp(30),1);
            blp.setMargins(dp(2),0,dp(2),0);row.addView(btn,blp);
        }
        panelBox.addView(row);
        addCloseBtn();
    }
    private LinearLayout wrap(View v){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);l.addView(v);return l;}
    private void addCloseBtn(){
        Button b=new Button(this);b.setTypeface(Fonts.peek(this));b.setText("返回键盘");
        b.setOnClickListener(v->hidePanel());
        panelBox.addView(b);
    }
    private List<String> clipHistory(){
        String s=Prefs.sp(this).getString("clipHistory","");
        List<String> out=new ArrayList<>();
        for(String p:s.split("\u0002"))if(!p.isEmpty())out.add(p);
        return out;
    }
    private void saveClipHistory(List<String> list){
        Prefs.sp(this).edit().putString("clipHistory",String.join("\u0002",list)).apply();
    }
    private void addClipHistory(String t){
        List<String> list=clipHistory();
        list.remove(t);list.add(0,t);
        while(list.size()>30)list.remove(list.size()-1);
        saveClipHistory(list);
    }
    private void panelClip(){
        panelBox.addView(panelTitle("剪贴板历史（本地保存，长按删除）"));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        List<String> hist=clipHistory();
        if(hist.isEmpty())list.addView(panelTitle("暂无记录，复制文字后会出现在这里"));
        for(String t:hist){
            TextView tv=sans(new TextView(this));tv.setText(t.replace("\n"," "));tv.setTextSize(15);
            tv.setPadding(dp(12),dp(10),dp(12),dp(10));tv.setMaxLines(2);
            tv.setTextColor(pal().fg);
            tv.setOnClickListener(v->{hidePanel();if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();commit(t);});
            tv.setOnLongClickListener(v->{List<String> l=clipHistory();l.remove(t);saveClipHistory(l);openPanel="";showPanel("CLIP");return true;});
            list.addView(tv);
        }
        panelBox.addView(panelScroll(list));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        Button clear=new Button(this);clear.setTypeface(Fonts.peek(this));clear.setText("清空全部");
        clear.setOnClickListener(v->{saveClipHistory(new ArrayList<>());openPanel="";showPanel("CLIP");});
        row.addView(clear,new LinearLayout.LayoutParams(0,dp(44),1));
        Button close=new Button(this);close.setTypeface(Fonts.peek(this));close.setText("返回键盘");
        close.setOnClickListener(v->hidePanel());
        row.addView(close,new LinearLayout.LayoutParams(0,dp(44),1));
        panelBox.addView(row);
    }
    private List<String> phrases(){
        String s=Prefs.sp(this).getString("phrases","");
        List<String> out=new ArrayList<>();
        for(String p:s.split("\u0002"))if(!p.isEmpty())out.add(p);
        if(out.isEmpty()){
            out.addAll(Arrays.asList("好的，收到","稍等一下","我马上到","谢谢","没问题","在吗？","打团了，快来","集合！","撤退","救我一下"));
        }
        return out;
    }
    private void savePhrases(List<String> list){Prefs.sp(this).edit().putString("phrases",String.join("\u0002",list)).apply();}
    private void panelPhrase(){
        panelBox.addView(panelTitle("快捷短语（点选上屏，长按删除）"));
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        for(String t:phrases()){
            TextView tv=sans(new TextView(this));tv.setText(t);tv.setTextSize(16);
            tv.setPadding(dp(12),dp(10),dp(12),dp(10));
            tv.setTextColor(pal().fg);
            tv.setOnClickListener(v->{hidePanel();if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();commit(t);});
            tv.setOnLongClickListener(v->{List<String> l=phrases();l.remove(t);savePhrases(l);openPanel="";showPanel("PHRASE");return true;});
            list.addView(tv);
        }
        panelBox.addView(panelScroll(list));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        Button add=new Button(this);add.setTypeface(Fonts.peek(this));add.setText("＋ 添加短语");
        add.setOnClickListener(v->{
            EditText et=new EditText(this);et.setHint("输入常用语");
            new AlertDialog.Builder(this).setTitle("添加快捷短语").setView(et)
                .setPositiveButton("添加",(d,w)->{
                    String t=et.getText().toString().trim();
                    if(!t.isEmpty()){List<String> l=phrases();l.add(t);savePhrases(l);openPanel="";showPanel("PHRASE");}
                }).setNegativeButton("取消",null).show();
        });
        row.addView(add,new LinearLayout.LayoutParams(0,dp(44),1));
        Button close=new Button(this);close.setTypeface(Fonts.peek(this));close.setText("返回键盘");
        close.setOnClickListener(v->hidePanel());
        row.addView(close,new LinearLayout.LayoutParams(0,dp(44),1));
        panelBox.addView(row);
    }
    private void panelEmoji(){
        panelBox.addView(panelTitle("表情"));
        String[] emojis="😀 😁 😂 🤣 😊 😍 😘 😎 🤔 😅 😭 😡 👍 👎 👏 🙏 💪 🔥 ❤️ 💔 🎉 🎂 🍺 ☕ 🍚 🐶 🐱 🐢 🌹 🌙 ⭐ ☀️ 🌧️ ⚡ 🚗 ✈️ 🏠 💰 📱 💻 🎮 🏆 ⚽ 🏀 🎵 📷 ✅ ❌ ⚠️ 💯 🙈 🙉 🙊 😴 🤒 🤧 🥳 😇 🤗 🤫 🤐 🙄 😏 😌 😋 🤤 😜 🤪 😳 🥺 😢 😤 🤯 🥶 🥵".split(" ");
        GridLayout grid=new GridLayout(this);grid.setColumnCount(8);
        for(String e:emojis){
            TextView tv=new TextView(this);tv.setText(e);tv.setTextSize(24);
            tv.setPadding(dp(8),dp(8),dp(8),dp(8));
            tv.setOnClickListener(v->{feedback();if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();commit(e);});
            grid.addView(tv);
        }
        panelBox.addView(panelScroll(wrap(grid)));
        addCloseBtn();
    }
    private void onTool(String act){
        switch(act){
            case "HIDE":
                if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
                requestHideSelf(0);return;
            case "CLEAR_ASSOC": assocCleared=true;showCandidates(Collections.emptyList(),false);return;
            case "HAND": setHandMode(true);return;
            case "ASSOC":
                // 智能联想 toggle: state visible on the key （开/关 +
                // highlight); turning on immediately triggers
                // association candidates for the committed text
                assocOn=!assocOn;
                Prefs.sp(this).edit().putBoolean("assoc",assocOn).apply();
                if(kb!=null){kb.assocOn=assocOn;kb.invalidate();}
                refreshCandidates();return;
            case "VOICE": toggleVoice();return;
            case "ABCASSOC":
                if(kb!=null&&!kb.englishAssoc&&english&&composing.length()>0){
                    String t=composing.toString();composing.setLength(0);
                    clearSelAndEdit();commit(t);setComp("");
                }
                refreshCandidates();return;
            case "VOICE_START": startVoice();return;
            case "VOICE_END": stopVoice();return;
            case "LAYOUT": toggleLayoutDropdown();return;
            case "HEIGHT": showHeightOverlay();return;
            case "EXPAND":
                if(!openPanel.equals("EXPAND")){expandTab=0;expandSylIdx=0;expandFilter=null;expandSingle=false;expandKind=0;}
                showPanel(act);return;
            case "CLIP": case "PHRASE": case "EMOJI": case "SETTINGS": showPanel(act);return;
            case "NUM": hidePanel();kb.mode=kb.mode==2?0:2;kb.requestLayout();kb.invalidate();return;
            case "CALC": hidePanel();if(kb.mode!=3&&(composing.length()>0||!pickedSegs.isEmpty()))commitAllComposing();kb.mode=kb.mode==3?0:3;calcExpr.setLength(0);setComp("计算器：输入算式，= 出结果上屏");kb.requestLayout();kb.invalidate();return;
            case "GAME":
                hidePanel();if(!gameMode&&(composing.length()>0||!pickedSegs.isEmpty()))commitAllComposing();gameMode=!gameMode;kb.mode=gameMode?4:0;
                setComp(gameMode?"游戏键盘：紧凑模式":"");
                kb.requestLayout();kb.invalidate();return;
            case "VAULT":
                VaultActivity.fillCallback=text->ui.post(()->{if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();commit(text);});
                Intent i=new Intent(this,VaultActivity.class);
                i.putExtra("pick",true);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);return;
        }
    }
    // ---------- keys ----------
    private void onKey(String code){
        emailSuffixMode=false; // any key ends suffix offering ("@" re-sets it in commit)
        if(!code.equals("DEL_LONG")&&!code.equals("DEL_LONG_END")){
            longDelRemaining=-1; // stale session safety (missed finger-up)
            deleteSession.end();
        }
        if(code.startsWith("CALC:")){calcKey(code.substring(5));return;}
        switch(code){
            case "DEL":
                if(kb.mode==3&&calcExpr.length()>0){calcExpr.deleteCharAt(calcExpr.length()-1);setComp("计算："+calcExpr);return;}
                deleteOne();return;
            case "DEL_LONG":
                if(kb.mode==3&&calcExpr.length()>0){calcExpr.deleteCharAt(calcExpr.length()-1);setComp("计算："+calcExpr);return;}
                deleteLongStep();return;
            case "DEL_LONG_END":
                longDelRemaining=-1;deleteSession.end();stampDelete();
                refreshCandidates();return; // settle association row once
            case "CLEAR": stampDelete(composing.length());composing.setLength(0);forcedSyl.clear();clearSelAndEdit();leftTargetStart=0;clearPicked();clearSessionPick();refreshCandidates();return;
            case "ENTER": enter();return;
            case "PERIOD": // tap = . ; long-press popup slide picks ,
                if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
                commit(".");refreshCandidates();return;
            case "SPACE": if(voice.isRecording()){stopVoice();return;}
                if(reselectSeg!=null&&composing.length()==0){cancelReselect(true);return;}
                if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing(true);
                else commit(" ");return;
            case "SEP":
                // manual syllable separator ': xi'an (西安) vs xian (先).
                // Inserts a forced boundary into the composing string;
                // the engine re-segments the whole string each key and
                // never merges across it.
                if(english||passwordField){commit("'");refreshCandidates();return;}
                if(inputKind==0&&composing.length()>0
                   &&composing.charAt(composing.length()-1)!='\''){
                    insertComposingChar('\'');
                    clearSel();leftTargetStart=composing.length();
                    refreshCandidates();
                }
                return;
            case "SHIFT": kb.tapShift();return;
            case "SYM": kb.mode=1;kb.invalidate();return;
            case "123": kb.mode=2;kb.requestLayout();kb.invalidate();return;
            case "ABC": kb.mode=0;kb.requestLayout();kb.invalidate();return;
            case "LAYOUT": {
                // 26<->9 switch must never crash: clear transient state,
                // leave symbol/number/calc/game/panel modes, rebuild layout
                try{
                    boolean toNine=!(kb!=null?kb.nine:nine);
                    clearHostComposing();lastComposingSent=null;
                    // convert the composing string across layouts
                    // (letters <-> digit code) instead of discarding it
                    if(composing.length()>0&&!english&&!passwordField){
                        String conv=toNine?Engine.digitCode(composing.toString())
                            :engine.bestPy9(composing.toString(),lastCommitted,forcedSnapshot()).replace("'","");
                        composing.setLength(0);composing.append(conv);
                    }
                    nine=toNine;
                    forcedSyl.clear();leftTargetStart=0;
                    pendingKey="";pendingIdx=-1;clearSelAndEdit();
                    gameMode=false;
                    if(kb!=null){kb.nine=nine;kb.mode=0;kb.resetTouchState();}
                    hidePanel();
                    Prefs.sp(this).edit().putBoolean("nine",nine).apply();
                    if(kb!=null){kb.requestLayout();kb.invalidate();}
                    refreshCandidates();
                }catch(Throwable t){logError("LAYOUT switch nine="+nine,t);
                    if(kb!=null){kb.nine=nine;kb.invalidate();}}
                return;
            }
            case "HAND": setHandMode(true);return;
            case "LANG":
                // English typed, no candidate tapped, switch back to
                // Chinese 9-key: first English candidate commits
                // directly, no trailing space, keep typing Chinese
                if(english&&composing.length()>0&&!passwordField){
                    String typed=composing.toString();
                    String first=null;
                    if(typed.equals(candForComposing)&&!currentCandObjs.isEmpty())
                        first=currentCandObjs.get(0).text;
                    else if(kb!=null&&kb.englishAssoc){
                        try{
                            List<Engine.Cand> c=freshCands(1);
                            if(!c.isEmpty())first=c.get(0).text;
                        }catch(Throwable t){logError("LANG english first",t);}
                    }
                    composing.setLength(0);forcedSyl.clear();leftTargetStart=0;
                    String heldLang=pickedSegs.allText();clearPicked();
                    commit(heldLang+CommitPolicy.switchEnglishText(first,typed));
                    setComp("");
                }else if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
                english=!english;pendingKey="";pendingIdx=-1;clearSelAndEdit();
                // 9-key Chinese -> English shows 26-key English;
                // back to Chinese restores 9-key (kb.effectiveNine)
                if(kb!=null){kb.english=english;kb.mode=0;kb.resetTouchState();kb.requestLayout();kb.invalidate();}
                refreshCandidates();return;
            case "ASSOC":
                // 智能联想 toggle: state visible on the key （开/关 +
                // highlight); turning on immediately triggers
                // association candidates for the committed text
                assocOn=!assocOn;
                Prefs.sp(this).edit().putBoolean("assoc",assocOn).apply();
                if(kb!=null){kb.assocOn=assocOn;kb.invalidate();}
                refreshCandidates();return;
            case "VOICE": toggleVoice();return;
            case "VOICE_START": startVoice();return;
            case "VOICE_END": stopVoice();return;
            case "GAME_EXIT": gameMode=false;kb.mode=0;setComp("");kb.requestLayout();kb.invalidate();return;
        }
        if(code.equals("POPUP:'")){
            // ' picked from a long-press popup (9-key @# / 26-key . key):
            // syllable separator, not a committed apostrophe (English
            // mode still commits it via the SEP case)
            onKey("SEP");return;
        }
        if(code.startsWith("DIGIT:")||code.startsWith("POPUP:")){
            // long-press popup pick (digit/symbol/toned pinyin): settle any
            // composing pinyin first, then commit the picked character
            if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
            commit(code.substring(code.indexOf(':')+1));refreshCandidates();return;
        }
        if(code.startsWith("SYMTOK:")){
            if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
            commit(code.substring(7));refreshCandidates();return;
        }
        if(code.startsWith("LEFTSYM:")){String rest=code.substring(8);int c=rest.indexOf(':');onKey(c>=0?rest.substring(c+1):rest);return;}
        if(code.startsWith("SYLOPT:")){String rest=code.substring(7);int c=rest.indexOf(':');kb.listener.onSyllableOption(c>=0?rest.substring(c+1):rest);return;}
        if(code.equals("SYLOPT_EMPTY"))return;
        if(code.startsWith("STROKE:")){insertComposingChar(code.charAt(7));refreshCandidates();return;}
        if(code.startsWith("9:")){nineKey(code.charAt(2));return;}
        if(code.length()==1){
            char ch=code.charAt(0);
            if(inputKind==1&&!english&&!passwordField&&Character.isLetter(ch)){
                insertComposingChar(Character.toLowerCase(ch));
                if(composing.length()>4){ // wubi max 4 codes: commit first candidate, keep 5th letter
                    String code4=composing.substring(0,4);
                    List<String> w=engine.wubiCandidates(code4,1);
                    composing.setLength(0);composing.append(ch);
                    if(!w.isEmpty()){recordSeg(w.get(0),code4,false,1);commit(w.get(0));}
                }
                refreshCandidates();
            }else if(english&&!passwordField&&Character.isLetter(ch)&&kb!=null&&kb.englishAssoc){
                // abc association ON: letters compose into a word and
                // the candidate row shows associated words (previously
                // every letter committed immediately, so the composing
                // string was always empty and no word ever appeared)
                insertComposingChar(kb.shift?Character.toUpperCase(ch):ch);
                kb.letterCommitted();
                refreshCandidates();
            }else if(passwordField||english&&Character.isLetter(ch)){
                if(Character.isLetter(ch)){
                    commit(kb.shift?(""+ch).toUpperCase():""+ch);
                    kb.letterCommitted(); // temp caps reverts, lock stays
                }else commit(code);
            }else if(Character.isLetter(ch)){
                insertComposingChar(ch);
                refreshCandidates();
            }else{
                if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();
                commit(code);
                refreshCandidates();
            }
        }
    }
    /** Type one pinyin letter / 9-key digit. With a syllable selected
     *  (or after deleting letters from it) the character is INSERTED
     *  at editPos inside the composing string and the selection grows
     *  to cover the retyped syllable; otherwise it appends at the end. */
    private void insertComposingChar(char ch){
        if(reselectSeg!=null)cancelReselect(false);
        if(pyEdit){
            // insert at the pinyin-line cursor; no syllable
            // selection is created, cursor advances one letter
            editPos=PinyinEdit.clampPos(editPos<0?composing.length():editPos,composing.length());
            adjustForced(editPos,editPos,1);
            editPos=PinyinEdit.insert(composing,editPos,ch);
            leftTargetStart=PinyinEdit.syllableStart(compText,editPos);
            if(kb!=null)kb.setPinyinEdit(true,editPos);
        }else if(editPos>=0&&editPos<=composing.length()){
            adjustForced(editPos,editPos,1);
            composing.insert(editPos,ch);
            if(selStart>=0&&editPos>=selStart&&editPos<=selEnd)selEnd++;
            else if(selStart<0){selStart=editPos;selEnd=editPos+1;}
            leftTargetStart=selStart>=0?selStart:editPos;
            editPos++;
            if(editPos>=composing.length()&&selStart<0)editPos=-1;
        }else{
            composing.append(ch);
        }
    }
    private static final String[] NINE_LETTERS={"","","abc","def","ghi","jkl","mno","pqrs","tuv","wxyz"};
    private void nineKey(char digit){
        if(!english&&!passwordField){
            insertComposingChar(digit);
            refreshCandidates();return;
        }
        // English / password 9-key: multi-tap cycles letters, never shows digits
        String letters=NINE_LETTERS[digit-'0'];
        if(letters.isEmpty())return;
        long now=System.currentTimeMillis();
        if((""+digit).equals(pendingKey)&&now-pendingTime<900&&composing.length()>0){
            pendingIdx=(pendingIdx+1)%letters.length();
            composing.setCharAt(composing.length()-1,letters.charAt(pendingIdx));
        }else{
            pendingKey=""+digit;pendingIdx=0;
            composing.append(letters.charAt(0));
        }
        pendingTime=now;
        if(passwordField){
            // show pending char as composing, commit it after a pause / next key
            sendComposing(composing.toString());
            ui.removeCallbacksAndMessages("pw");
            ui.postAtTime(()->{
                String t=composing.toString();composing.setLength(0);pendingKey="";pendingIdx=-1;
                if(!t.isEmpty())commit(t);
            },"pw",SystemClock.uptimeMillis()+900);
        }else refreshCandidates();
    }
    private void calcKey(String k){
        if(k.equals("C")){calcExpr.setLength(0);setComp("计算器：输入算式，= 出结果上屏");return;}
        if(k.equals("=")){
            try{
                double r=eval(calcExpr.toString());
                String out=(r==Math.floor(r)&&!Double.isInfinite(r))?String.valueOf((long)r):String.valueOf(r);
                setComp(calcExpr+" = "+out+"（已上屏）");
                commit(out);
                calcExpr.setLength(0);
            }catch(Exception e){setComp("算式有误："+calcExpr);}
            return;
        }
        calcExpr.append(k);
        setComp("计算："+calcExpr);
    }
    private double eval(String expr){
        String s=expr.replace("×","*").replace("÷","/");
        return new Object(){
            int pos=-1,ch;
            void next(){ch=++pos<s.length()?s.charAt(pos):-1;}
            boolean eat(int c){while(ch==' ')next();if(ch==c){next();return true;}return false;}
            double parse(){next();double v=expr2();if(pos<s.length())throw new RuntimeException();return v;}
            double expr2(){double v=term();for(;;){if(eat('+'))v+=term();else if(eat('-'))v-=term();else return v;}}
            double term(){double v=factor();for(;;){if(eat('*'))v*=factor();else if(eat('/'))v/=factor();else return v;}}
            double factor(){
                if(eat('+'))return factor();
                if(eat('-'))return -factor();
                double v;int start=pos;
                if(eat('(')){v=expr2();eat(')');}
                else{while(ch>='0'&&ch<='9'||ch=='.')next();v=Double.parseDouble(s.substring(start,pos));}
                return v;
            }
        }.parse();
    }
    private void toggleVoice(){
        if(voice.isRecording()){stopVoice();return;}
        startVoice();
    }
    private void stopVoice(){
        if(voice.isRecording()){voice.stop();setComp("识别中…");}
    }
    private void startVoice(){
        if(passwordField){setComp("密码框不支持语音");return;}
        if(voice.isRecording())return;
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            setComp("未授予录音权限：已打开设置，点「授予录音权限」后回来长按空格");
            Intent i=new Intent(this,SettingsActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);
            return;
        }
        setComp("正在听…松开空格或再点一下结束");
        voice.start(new Voice.Callback(){
            public void onText(String t){ui.post(()->{setComp("");String c=VoiceAudio.personalCorrect(t,engine.userWordPinyin(),engine::pinyinOf);if(!c.isEmpty()){if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();commitAuto(c);}refreshCandidates();});}
            public void onError(String e){ui.post(()->setComp(e));}
        });
    }
    /** Input is finishing (field switch / keyboard dismissed by the
     *  system): settle the sentence into the OLD field now, while
     *  the connection still points at it. Leaving composing behind
     *  lets the editor solidify the pinyin display as real text
     *  (v2.7.34). Same-field restart churn passes finishingInput=
     *  false and keeps the pinyin, as before. Idempotent: after
     *  settling, composing/held are empty, later calls no-op. */
    public void onFinishInputView(boolean finishingInput){
        try{
            if(finishingInput&&(composing.length()>0||!pickedSegs.isEmpty()))
                commitAllComposing();
        }catch(Throwable t){logError("onFinishInputView",t);}
        super.onFinishInputView(finishingInput);
    }
    public void onStartInputView(EditorInfo info,boolean restarting){
        super.onStartInputView(info,restarting);
        try{
            if(inputFrame==null)buildInputView();
            // Fresh show (tap on input box): transient modes left
            // over from last time (handwriting/panel/symbol/number/
            // calc/game) hid the normal keyboard and looked like
            // "tap does not summon the IME / pinyin never appears".
            // Always reopen on the plain keyboard; restart of the
            // same field keeps the current mode.
            if(!restarting){
                if(handMode)setHandMode(false);
                hidePanel();hideLayoutDropdown();
                gameMode=false;
                if(kb!=null&&kb.mode!=0){kb.mode=0;kb.requestLayout();}
            }
            if(inputFrame!=null)inputFrame.setVisibility(View.VISIBLE);
            if(kb!=null){kb.resetTouchState();kb.setVisibility(handMode?View.GONE:View.VISIBLE);kb.requestLayout();kb.invalidate();}
            if(root!=null){root.setVisibility(View.VISIBLE);root.requestLayout();}
            refreshCandidates();
        }catch(Throwable t){logError("onStartInputView",t);
            try{inputFrame=null;setInputView(buildInputView());}catch(Throwable t2){logError("rebuildInputView",t2);}}
    }
    public void onStartInput(EditorInfo info,boolean restarting){
        super.onStartInput(info,restarting);
        long t0=System.currentTimeMillis();
        String editorKey=info.packageName+"|"+info.fieldId+"|"+info.inputType;
        // Host restartInput on the SAME field (WebView/RN hosts fire
        // this on resize/focus churn): preserving composing is vital,
        // clearing it ate typed pinyin and looked like lag. Only a
        // genuinely new field resets state.
        // Same field re-tapped / re-focused (restarting may be
        // false when the user taps the box again): preserve typed
        // pinyin instead of clearing it (field: pinyin vanishes /
        // never appears after tapping the input box).
        boolean sameField=editorKey.equals(lastEditorKey);
        String pkg=info.packageName==null?"":info.packageName.toLowerCase();
        webEditor=pkg.contains("browser")||pkg.contains("chrome")||pkg.contains("emmx")
            ||pkg.contains("firefox")||pkg.contains("opera")||pkg.contains("samsung")
            ||pkg.contains("webview")||pkg.contains("edge");
        lastEditorKey=editorKey;
        // sensitive-field detection BEFORE the same-field early
        // return (v2.7.36): a re-focused password/number field must
        // never inherit a stale non-sensitive state
        {
            int variation0=info.inputType&InputType.TYPE_MASK_VARIATION;
            int cls0=info.inputType&InputType.TYPE_MASK_CLASS;
            passwordField=(cls0==InputType.TYPE_CLASS_TEXT
                &&(variation0==InputType.TYPE_TEXT_VARIATION_PASSWORD
                   ||variation0==InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                   ||variation0==InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
                ||(cls0==InputType.TYPE_CLASS_NUMBER
                   &&variation0==InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            sensitiveField=passwordField
                ||cls0==InputType.TYPE_CLASS_NUMBER
                ||cls0==InputType.TYPE_CLASS_PHONE
                ||cls0==InputType.TYPE_CLASS_DATETIME
                ||(info.imeOptions&EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0
                ||(cls0==InputType.TYPE_CLASS_TEXT
                   &&(info.inputType&InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)!=0);
            if(passwordField){english=true;
                if(kb!=null){kb.english=true;kb.mode=0;kb.invalidate();}}
        }
        fbVib=Prefs.sp(this).getInt("vib",40);
        fbSound=Prefs.sp(this).getBoolean("sound",false);
        if(sameField&&composing.length()>0){
            android.util.Log.i("OfflineIME","onStartInput restart same-field, composing kept");
            return;
        }
        breakPhrase(); // switching app/field ends the sentence run
        cancelHwAuto();
        composing.setLength(0);forcedSyl.clear();leftTargetStart=0;longDelRemaining=-1;deleteSession.end();
        clearPicked();clearSessionPick(); // held sentence belongs to the old field
        lastComposingSent=null;composingShown=false;
        cancelReselect(false); // recentSegs kept: reselect must survive editor restarts
        hideLayoutDropdown();
        imeAction=(info.imeOptions&EditorInfo.IME_FLAG_NO_ENTER_ACTION)!=0
            ?EditorInfo.IME_ACTION_NONE:(info.imeOptions&EditorInfo.IME_MASK_ACTION);
        if(kb!=null){kb.imeAction=imeAction;kb.invalidate();}
        if(!passwordField&&!sensitiveField){
            // getTextBeforeCursor is a binder IPC into the host app;
            // slow hosts (WebView) blocked keyboard show on it.
            // Defer past first frame; context only feeds association.
            final String key=editorKey;
            ui.post(()->{
                if(!key.equals(lastEditorKey)||ic()==null||passwordField)return;
                try{
                    CharSequence before=ic().getTextBeforeCursor(20,0);
                    lastCommitted=before==null?"":before.toString();
                    if(composing.length()==0)refreshCandidates();
                }catch(Throwable ignored){}
            });
        }
        nine=Prefs.sp(this).getBoolean("nine",nine);
        if(kb!=null){
            kb.nine=nine;kb.english=english;
            assocOn=Prefs.sp(this).getBoolean("assoc",assocOn);kb.assocOn=assocOn;kb.invalidate();
            // pick up keyboard-height changes made in settings
            float hs=Prefs.sp(this).getInt("kbHeight",100)/100f;
            if(Math.abs(hs-kb.heightScale)>0.001f){kb.heightScale=hs;kb.requestLayout();}
            kb.resetPunctScroll();
            Fonts.reloadIfChanged(this); // font choice change only; never re-parse per show
            kb.fontScale=Prefs.sp(this).getInt("fontScale",100)/100f;
            clearSelAndEdit();
            refreshCandidates();
            // Tools that used to be on the keyboard toolbar now live
            // in Settings; tapping one there queues it here and it
            // runs when the keyboard next opens on an input box.
            String pending=Prefs.sp(this).getString("pendingTool","");
            if(pending!=null&&!pending.isEmpty()){
                Prefs.sp(this).edit().remove("pendingTool").apply();
                ui.postDelayed(()->{try{onTool(pending);}catch(Throwable t){logError("pendingTool",t);}},350);
            }
        }
        // acceptance timing: tap input -> keyboard show path cost
        android.util.Log.i("OfflineIME","onStartInput "+(System.currentTimeMillis()-t0)
            +"ms restarting="+restarting+" sameField="+sameField);
        if(kb!=null)kb.post(()->android.util.Log.i("OfflineIME",
            "firstFrame after onStartInput "+(System.currentTimeMillis()-t0)+"ms h="+kb.getHeight()));
    }
}
