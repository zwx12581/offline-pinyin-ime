// Delete-echo guard state machine test (v2.7.11): delete -> editor
// selection echo must never open pick-again; genuine tap must.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/DeleteEchoGuard.java src/com/zwx/ime/DeleteSession.java data/DeleteEchoTest.java
//   java -cp /tmp/ptest DeleteEchoTest
import com.zwx.ime.*;
public class DeleteEchoTest{
  static int fail=0;
  static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}
  public static void main(String[] a){
    // synchronous echo during deleteSurroundingText (stamp was BEFORE)
    DeleteEchoGuard g=new DeleteEchoGuard();
    g.stampDelete(10,1,1000); // cursor 10, delete 1 -> lands 9
    check(g.shouldSuppress(10,10,9,9,1000),"sync echo suppressed");
    // late echo after 1.5s window, exact landing spot
    check(g.shouldSuppress(10,10,9,9,4000),"late echo (3s) suppressed by state");
    // selection echo (editor reports previous char selected) in window
    check(g.shouldSuppress(10,10,8,9,1200),"selection echo in window suppressed");
    // genuine tap later, cursor does not move (tap char ending at cursor)
    check(!g.shouldSuppress(9,9,9,9,4000),"genuine no-move tap NOT suppressed");
    // genuine tap moving elsewhere after window
    check(!g.shouldSuppress(9,9,5,5,4000),"genuine tap elsewhere NOT suppressed");
    // long-press hold: repeated stamps, each landing suppressed
    DeleteEchoGuard h=new DeleteEchoGuard();
    boolean all=true;
    for(int i=0;i<10;i++){h.stampDelete(20-i,1,1000+i*90);
      if(!h.shouldSuppress(20-i,20-i,19-i,19-i,1000+i*90))all=false;}
    check(all,"long-press delete echoes all suppressed");
    // delete to empty: landing 0
    DeleteEchoGuard e=new DeleteEchoGuard();
    e.stampDelete(1,1,1000);
    check(e.shouldSuppress(1,1,0,0,3000),"delete-to-empty echo suppressed");
    // unknown prePos: window still protects
    DeleteEchoGuard u=new DeleteEchoGuard();
    u.stampDelete(-1,1,1000);
    check(u.shouldSuppress(5,5,4,4,1100),"unknown pos: window suppresses");
    check(!u.shouldSuppress(4,4,3,3,4000),"unknown pos: later tap free");
    // no delete at all: tap opens reselect
    DeleteEchoGuard n=new DeleteEchoGuard();
    check(!n.shouldSuppress(10,10,9,9,1000),"no delete: tap not suppressed");
    // tap = cursor landing only, never reselect; selection = reselect
    check(!DeleteEchoGuard.opensReselect(5,5,false),"tap landing: no reselect");
    check(DeleteEchoGuard.opensReselect(5,6,false),"long-press selection: reselect");
    check(!DeleteEchoGuard.opensReselect(5,6,true),"suppressed selection echo: no reselect");
    // delete boundary (v2.7.14): composing present -> pinyin only
    DeleteSession ds=new DeleteSession();
    check(ds.longStep(5)==DeleteSession.COMPOSING,"hold w/ composing: composing");
    check(ds.longStep(1)==DeleteSession.COMPOSING,"hold last letter: composing");
    check(ds.longStep(0)==DeleteSession.NONE,"hold pinyin out: STOP, prior text safe");
    check(ds.longStep(0)==DeleteSession.NONE,"hold continues: still stop");
    ds.end();
    check(ds.longStep(0)==DeleteSession.EDITOR,"fresh press no composing: editor");
    check(ds.longStep(0)==DeleteSession.EDITOR,"hold no composing: crosses sentences");
    ds.end();
    check(DeleteSession.tap(1)==DeleteSession.COMPOSING,"tap 1 letter left: composing only");
    check(DeleteSession.tap(0)==DeleteSession.EDITOR,"tap no composing: editor");
    // hold-to-delete full sequence (2026-12-17): sentence pinyin
    // empties WITHOUT releasing; final letter deletes on a repeat
    // step, not on finger-up; boundary then stops the hold.
    DeleteSession hold=new DeleteSession();
    StringBuilder comp=new StringBuilder("woxiangni");
    int steps=0;
    while(comp.length()>0&&steps<50){
      int act=hold.longStep(comp.length());steps++;
      check(act==DeleteSession.COMPOSING,"hold step composing len="+comp.length());
      comp.deleteCharAt(comp.length()-1);
    }
    check(comp.length()==0&&steps==9,"hold empties pinyin incl. final letter, no release");
    check(hold.isHolding(),"still holding after final letter");
    check(hold.longStep(0)==DeleteSession.NONE,"hold past empty: boundary stop");
    check(hold.longStep(0)==DeleteSession.NONE,"hold past empty: no runaway");
    hold.end();
    check(!hold.isHolding(),"release ends session");
    check(hold.longStep(0)==DeleteSession.EDITOR,"fresh hold after release: editor");
    hold.end();
    // tap deletes exactly one
    StringBuilder tapBuf=new StringBuilder("nihao");
    if(DeleteSession.tap(tapBuf.length())==DeleteSession.COMPOSING)
      tapBuf.deleteCharAt(tapBuf.length()-1);
    check(tapBuf.toString().equals("niha"),"tap deletes one letter only");
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
