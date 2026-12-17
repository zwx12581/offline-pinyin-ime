// Touch state-machine test (v2.7.16): missed-tap diagnosis fixes.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/TouchLogic.java data/TouchTest.java
//   java -cp /tmp/ptest TouchTest
import com.zwx.ime.*;
import java.util.*;
public class TouchTest{
  static int fail=0;
  static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}

  // Simulate KeyboardView dispatch: returns committed codes in order.
  // Events: {pid, act(0=down,1=up), region, codeIdx}
  static List<String> simulate(String[] codes,int[][] ev){
    TouchLogic.Tracker tr=new TouchLogic.Tracker();
    List<String> out=new ArrayList<>();
    int curKey=-1;
    for(int[] e:ev){
      int pid=e[0],act=e[1],region=e[2],ci=e[3];
      if(act==0){
        int v=tr.onDown(pid,region);
        if(v==TouchLogic.IGNORE)continue;
        if(v==TouchLogic.ROLLOVER){if(curKey>=0)out.add(codes[curKey]);}
        if(region==TouchLogic.R_KEY)curKey=ci;
        else out.add("REGION"+region);
      }else{
        int r=tr.onUp(pid);
        if(r==TouchLogic.R_KEY){if(curKey>=0)out.add(codes[curKey]);curKey=-1;}
      }
    }
    return out;
  }

  public static void main(String[] a){
    float dens=3f; // typical phone
    // --- gesture thresholds: normal tap drift must not become a gesture
    check(!TouchLogic.dragged(14*dens,0,TouchLogic.SPACE_SLIDE_DP,dens),
      "space tap sliding 14dp stays a tap (was cursor-slide, space lost)");
    check(TouchLogic.dragged(30*dens,0,TouchLogic.SPACE_SLIDE_DP,dens),
      "space slide 30dp still cursor-slides");
    check(!TouchLogic.dragged(16*dens,0,TouchLogic.CAND_DRAG_DP,dens),
      "candidate tap dragging 16dp still selects (was scroll, tap lost)");
    check(!TouchLogic.dragged(0,12*dens,TouchLogic.LIST_DRAG_DP,dens),
      "left-column tap drifting 12dp still selects");
    check(!TouchLogic.dragged(46*dens,0,TouchLogic.SWIPE_DP,dens),
      "26-key drag 46dp stays a tap (was swipe-typing)");
    check(TouchLogic.dragged(80*dens,0,TouchLogic.SWIPE_DP,dens),
      "26-key drag 80dp still swipe-types");

    // --- gap tolerance: 6dp gaps between keys are not dead zones
    float[][] keys={{0,0,100,100},{118,0,218,100},{236,0,336,100}}; // 18px gaps @3x
    check(TouchLogic.hitIndex(keys,109,50,4*dens)==0||TouchLogic.hitIndex(keys,109,50,4*dens)==1,
      "tap in key gap lands on a neighbour, not nothing");
    check(TouchLogic.hitIndex(keys,50,50,4*dens)==0,"exact hit unchanged");
    check(TouchLogic.hitIndex(keys,500,50,4*dens)==-1,"far outside still misses");

    String[] codes={"A","B","SPACE","DEL"};
    int K=TouchLogic.R_KEY,T=TouchLogic.R_TOP,L=TouchLogic.R_LEFT;
    // --- two-thumb rollover: B lands before A lifts, B lifts first
    List<String> r=simulate(codes,new int[][]{
      {0,0,K,0},{1,0,K,1},{1,1,K,-1},{0,1,K,-1}});
    check(r.equals(Arrays.asList("A","B")),"rollover A->B both commit, order kept: "+r);
    // --- rollover, first finger lifts first
    r=simulate(codes,new int[][]{{0,0,K,0},{1,0,K,1},{0,1,K,-1},{1,1,K,-1}});
    check(r.equals(Arrays.asList("A","B")),"rollover A lifts first: "+r);
    // --- SPACE first finger, letter second: space must not vanish
    r=simulate(codes,new int[][]{{0,0,K,2},{1,0,K,0},{1,1,K,-1},{0,1,K,-1}});
    check(r.equals(Arrays.asList("SPACE","A")),"space+letter rollover keeps space: "+r);
    // --- DEL first finger, letter second
    r=simulate(codes,new int[][]{{0,0,K,3},{1,0,K,0},{0,1,K,-1},{1,1,K,-1}});
    check(r.equals(Arrays.asList("DEL","A")),"del+letter rollover keeps del: "+r);
    // --- candidate finger held, key finger taps: key not blocked
    r=simulate(codes,new int[][]{{0,0,T,-1},{1,0,K,0},{1,1,K,-1},{0,1,T,-1}});
    check(r.contains("A"),"key tap while candidate finger down commits: "+r);
    // --- key finger held, candidate finger taps
    r=simulate(codes,new int[][]{{0,0,K,0},{1,0,T,-1},{1,1,T,-1},{0,1,K,-1}});
    check(r.contains("A")&&r.contains("REGION"+T),"candidate tap while key held works: "+r);
    // --- left column + key concurrent
    r=simulate(codes,new int[][]{{0,0,L,-1},{1,0,K,1},{1,1,K,-1},{0,1,L,-1}});
    check(r.contains("B"),"key tap while left-column finger down commits: "+r);
    // --- rapid same-key repeats, alternating fingers
    r=simulate(codes,new int[][]{
      {0,0,K,0},{1,0,K,0},{0,1,K,-1},{0,0,K,0},{1,1,K,-1},{0,1,K,-1}});
    check(r.equals(Arrays.asList("A","A","A")),"rapid same-key x3 none lost: "+r);
    // --- three-finger rollover chain
    r=simulate(codes,new int[][]{
      {0,0,K,0},{1,0,K,1},{2,0,K,0},{2,1,K,-1},{1,1,K,-1},{0,1,K,-1}});
    check(r.equals(Arrays.asList("A","B","A")),"three-finger chain: "+r);
    // --- plain single tap still works
    r=simulate(codes,new int[][]{{0,0,K,1},{0,1,K,-1}});
    check(r.equals(Arrays.asList("B")),"single tap: "+r);

    // --- long-press Enter = settings (v2.7.21), anti-mistouch
    TouchLogic.EnterHold eh=new TouchLogic.EnterHold();
    eh.down(1000);
    check(!eh.shouldFire(1500)&&eh.progress(1400)>0.4f&&eh.progress(1400)<0.6f,
          "enter hold 400ms: progress ~half, not fired");
    check(eh.releaseIsEnter(),"release before 800ms = normal enter");
    eh.down(2000);
    check(eh.shouldFire(2800),"enter hold 800ms fires settings");
    eh.markFired();
    check(!eh.releaseIsEnter(),"settings fired: release does NOT also enter/send");
    eh.down(3000);eh.move(30,0,2f); // 15dp at density2... 30px=15dp no cancel
    check(!eh.cancelled(),"small drift does not cancel");
    eh.move(60,0,2f); // 30dp slide-off
    check(eh.cancelled()&&!eh.shouldFire(4000)&&!eh.releaseIsEnter(),
          "slide off cancels: no settings, no enter");
    eh.down(5000);
    check(eh.progress(9000)==1f,"progress caps at 1");

    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
