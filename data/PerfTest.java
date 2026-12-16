// Fast-typing performance bench (v2.7.16): per-keystroke candidate
// latency simulating 50ms/key bursts, incl. personal-phrase scan.
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/Engine.java data/PerfTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest PerfTest app/assets/lexicon.tsv.gz
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class PerfTest{
  public static void main(String[] a)throws Exception{
    Engine e=new Engine();
    long t0=System.nanoTime();
    e.load(new FileInputStream(a[0]));
    System.out.printf("lexicon load %.0fms heap %.0fMB%n",
      (System.nanoTime()-t0)/1e6,
      (Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576.0);
    // seed 500 personal phrases (heavy user) + warm indexes like the app
    Map<String,Integer> pc=new HashMap<>(); Map<String,String> pp=new HashMap<>();
    String[][] seed={{"我到家了","wo'dao'jia'le"},{"明天见面聊","ming'tian'jian'mian'liao"},
      {"谢谢你的帮助","xie'xie'ni'de'bang'zhu"},{"我现在在路上","wo'xian'zai'zai'lu'shang"}};
    for(int i=0;i<500;i++){String[] sd=seed[i%seed.length];
      pc.put(sd[0]+i%7,3+i%20); pp.put(sd[0]+i%7,sd[1]);}
    // note: keys above may collide/dedupe; count is what matters for scan cost
    e.setPhrases(pc,pp);
    long w0=System.nanoTime(); e.warmUp();
    System.out.printf("warmUp %.0fms phrases=%d%n",(System.nanoTime()-w0)/1e6,pc.size());
    String[] seqs={
      "964266426946264",          // wo jin tian ... 9-key growing
      "64426694269426464426",
      "996996996996",
      "wojin", "wojin tian".replace(" ",""),
    };
    // warmup (builds initials indexes)
    e.candidates9C("64426","",30); e.candidatesC("nihao","",30);
    for(String seq:seqs){
      boolean nine=Character.isDigit(seq.charAt(0));
      long worst=0,total=0; int n=0;
      StringBuilder comp=new StringBuilder();
      for(char ch:seq.toCharArray()){
        comp.append(ch);
        long s=System.nanoTime();
        if(nine){e.bestPy9(comp.toString(),"",null);e.candidates9C(comp.toString(),"",30);}
        else e.candidatesC(comp.toString(),"",30);
        long d=System.nanoTime()-s; worst=Math.max(worst,d); total+=d; n++;
      }
      System.out.printf("seq %s keys=%d avg %.2fms worst %.2fms total %.1fms%n",
        seq,n,total/1e6/n,worst/1e6,total/1e6);
      // second pass, steady state, per-key detail
      comp.setLength(0);
      for(char ch:seq.toCharArray()){comp.append(ch);
        long s2=System.nanoTime();
        if(nine){e.bestPy9(comp.toString(),"",null);e.candidates9C(comp.toString(),"",30);}
        else e.candidatesC(comp.toString(),"",30);
        System.out.printf("  %s %.1fms%n",comp,(System.nanoTime()-s2)/1e6);}
    }
    // burst: 20 keys at 50ms budget each = 1000ms; compute must fit
    String burst="64426694269426464426996";
    long s=System.nanoTime(); StringBuilder comp=new StringBuilder();
    for(char ch:burst.toCharArray()){comp.append(ch);
      e.bestPy9(comp.toString(),"",null);e.candidates9C(comp.toString(),"",30);}
    System.out.printf("burst %d keys compute total %.1fms (budget %dms at 50ms/key)%n",
      burst.length(),(System.nanoTime()-s)/1e6,burst.length()*50);
  }
}
