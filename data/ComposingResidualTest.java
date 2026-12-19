// Composing-residual regression test (v2.7.34, X/Twitter search
// field bug): typed a sentence, pressed space / switched 中英，
// the pinyin display stayed in the box and the hanzi was appended
// after it ("an'j'4ri'ben'quan'jia'6日本软件"). Root cause class:
// commit relied on the editor replacing the composing region and
// on empty commitText("") clearing it; RN-style editors do
// neither. Fix: verified clear (finish + delete exactly the sent
// display) before every commit, space settles the whole sentence,
// every ending path settles through commitAllComposing.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/CommitPolicy.java data/ComposingResidualTest.java
//   java -cp /tmp/ptest ComposingResidualTest   (run from repo root)
import com.zwx.ime.*;
import java.nio.file.*;
public class ComposingResidualTest{
  static int fail=0;
  static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}

  // Fake editor: text + composing region [cs,ce). Two flavours:
  // compliant (commit replaces region) and RN-like (commit
  // appends, empty commit ignored).
  static class Editor{
    StringBuilder text=new StringBuilder();
    int cs=-1,ce=-1; boolean rn;
    Editor(boolean rn){this.rn=rn;}
    void setComposing(String s){
      if(cs>=0){text.replace(cs,ce,s);ce=cs+s.length();}
      else{cs=text.length();text.append(s);ce=text.length();}
    }
    void commit(String s){
      if(rn){ if(s.isEmpty())return; text.append(s); cs=ce=-1; }
      else if(cs>=0){text.replace(cs,ce,s);cs=ce=-1;}
      else text.append(s);
    }
    void finish(){cs=ce=-1;}
    void deleteBefore(int n){text.delete(text.length()-n,text.length());}
    String beforeCursor(int n){
      return text.substring(Math.max(0,text.length()-n));}
  }
  // Mirror of ImeService.clearHostComposing()+commit() sequence.
  static void clearThenCommit(Editor e,boolean shown,String sent,String hanzi){
    int plan=CommitPolicy.planClear(shown,sent,
        sent==null?null:e.beforeCursor(sent.length()));
    if(plan==CommitPolicy.CLEAR_DELETE_SENT){e.finish();e.deleteBefore(sent.length());}
    else if(plan==CommitPolicy.CLEAR_COMMIT_EMPTY)e.commit("");
    e.commit(hanzi);
  }
  public static void main(String[] a)throws Exception{
    String disp="an'j'4ri'ben'quan'jia'6", hanzi="日本软件";
    // RN-like editor, space/full pick: no pinyin residual, hanzi once
    Editor rn=new Editor(true); rn.setComposing(disp);
    clearThenCommit(rn,true,disp,hanzi);
    check(rn.text.toString().equals(hanzi),
          "RN editor space commit: only hanzi, got "+rn.text);
    // RN-like, held pick clear only (sendComposing(""))
    Editor rn2=new Editor(true); rn2.setComposing(disp);
    clearThenCommit(rn2,true,disp,"");
    check(rn2.text.length()==0,"RN editor held clear: box empty, got "+rn2.text);
    // compliant editor still exact, no double delete
    Editor ok=new Editor(false); ok.text.append("前"); ok.setComposing(disp);
    clearThenCommit(ok,true,disp,hanzi);
    check(ok.text.toString().equals("前"+hanzi),
          "compliant editor: prefix kept + hanzi once, got "+ok.text);
    // unverified text is never deleted: cursor moved / text changed
    Editor moved=new Editor(true); moved.text.append("别的文字");
    check(CommitPolicy.planClear(true,disp,moved.beforeCursor(disp.length()))
          ==CommitPolicy.CLEAR_COMMIT_EMPTY,
          "unverified before-cursor: no delete plan");
    check(CommitPolicy.planClear(false,disp,disp)==CommitPolicy.CLEAR_NONE,
          "nothing shown: no clear");
    check(CommitPolicy.planClear(true,"","")==CommitPolicy.CLEAR_COMMIT_EMPTY,
          "empty sent: fallback only");
    check(CommitPolicy.planClear(true,disp,"x"+disp)==CommitPolicy.CLEAR_DELETE_SENT,
          "verified suffix: delete sent display");
    // wiring: every ending path settles, space settles whole sentence
    String src=Files.readString(Path.of("src/com/zwx/ime/ImeService.java"));
    check(src.contains("commitAllComposing(true);"),
          "space settles whole sentence (held-only included)");
    check(src.contains("boolean hadComposing=composing.length()>0||!pickedSegs.isEmpty();"),
          "enter settles held-only sentence");
    check(src.contains("case \"HIDE\":\n                if(composing.length()>0||!pickedSegs.isEmpty())commitAllComposing();"),
          "hide key settles before hiding");
    check(src.contains("public void onFinishInputView(boolean finishingInput)"),
          "finish-input settles into old field");
    check(src.contains("if(composingShown&&reselectSeg==null)clearHostComposing();"),
          "commit clears verified composing first");
    check(src.contains("clearHostComposing();lastComposingSent=null;"),
          "9/26 layout switch clears host display before re-send");
    check(src.contains("String heldLang=pickedSegs.allText();"),
          "LANG switch never discards held segments");
    check(!src.contains("if(composing.length()>0)pickFirst();else commit(\" \");"),
          "old space pick-first-only path gone");
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
