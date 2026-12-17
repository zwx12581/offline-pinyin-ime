// Cold-start timing (2026-12-17 lag fix): lexicon load, warmUp, first
// 9-key sentence decode, quickPy9 display cost.
//   javac -encoding UTF-8 -d /tmp/ctest src/com/zwx/ime/Engine.java data/ColdStartTest.java
//   java -cp /tmp/ctest ColdStartTest app/assets/lexicon.tsv.gz
import com.zwx.ime.*;
import java.io.*;
public class ColdStartTest{
  public static void main(String[] a)throws Exception{
    long t0=System.nanoTime();
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    long t1=System.nanoTime();
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    long t2=System.nanoTime();
    e.warmUp();
    long t3=System.nanoTime();
    System.out.printf("load=%.0fms bigram=%.0fms warmUp=%.0fms size=%d%n",
      (t1-t0)/1e6,(t2-t1)/1e6,(t3-t2)/1e6,e.size());
    String[] codes={"9","96","969","9692","96926","969264","9692646","96926464","9692646426","96926464264"};
    for(String c:codes){
      long s=System.nanoTime();
      String q=Engine.quickPy9(c);
      long m=System.nanoTime();
      java.util.List<Engine.Cand> r=e.candidates9C(c,"",30,null);
      long en=System.nanoTime();
      System.out.printf("code=%s quick=%s(%.3fms) decode=%.1fms top=%s%n",
        c,q,(m-s)/1e6,(en-m)/1e6,r.isEmpty()?"<none>":r.get(0).text);
    }
    // no-warmUp first decode (old cold path)
    Engine e2=new Engine();e2.load(new FileInputStream(a[0]));
    e2.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    long s=System.nanoTime();
    e2.candidates9C("96926464","",30,null);
    System.out.printf("first decode WITHOUT warmUp=%.1fms%n",(System.nanoTime()-s)/1e6);
  }
}
