// Java side of the Rust-vs-Java engine experiment. Same protocol/output
// as rust-engine/src/main.rs. Compile from repo root:
//   javac -encoding UTF-8 -d /tmp/rtest src/com/zwx/ime/Engine.java rust-engine/bench/Bench.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/rtest Bench app/assets/lexicon.tsv.gz app/assets/bigram.tsv.gz rust-engine/bench/cases.tsv 30
import com.zwx.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class Bench{
  static double rssMb(){
    try{for(String l:Files.readAllLines(Path.of("/proc/self/status")))
      if(l.startsWith("VmRSS:"))return Double.parseDouble(l.split("\\s+")[1])/1024.0;
    }catch(Exception ignored){}
    return -1;
  }
  public static void main(String[] a)throws Exception{
    int rounds=a.length>3?Integer.parseInt(a[3]):30;
    List<String[]> cases=new ArrayList<>();
    for(String l:Files.readAllLines(Path.of(a[2])))
      if(!l.isEmpty()){String[] p=l.split("\t",-1);cases.add(p);}
    Engine e=new Engine();
    long t0=System.nanoTime();
    e.load(new FileInputStream(a[0]));
    double loadMs=(System.nanoTime()-t0)/1e6;
    long t1=System.nanoTime();
    e.loadBigram(new FileInputStream(a[1]));
    double bigramMs=(System.nanoTime()-t1)/1e6;
    long t2=System.nanoTime();
    e.warmUp();
    double warmMs=(System.nanoTime()-t2)/1e6;
    System.out.printf("LOAD_MS %.1f%nBIGRAM_MS %.1f%nWARM_MS %.1f%nSIZE %d%n",
      loadMs,bigramMs,warmMs,e.size());
    for(String[] c:cases){
      List<String> got=c[0].equals("9")?e.candidates9(c[1],c[2],30):e.candidates(c[1],c[2],30);
      System.out.println("CAND\t"+c[0]+"\t"+c[1]+"\t"+c[2]+"\t"+c[3]+"\t"
        +String.join("|",got.subList(0,Math.min(30,got.size()))));
    }
    System.gc();Thread.sleep(50);
    double heap=(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576.0;
    System.out.printf("HEAP_MB %.1f%nRSS_MB %.1f%n",heap,rssMb());
    for(int r=0;r<3;r++)for(String[] c:cases)
      if(c[0].equals("9"))e.candidates9(c[1],c[2],30);else e.candidates(c[1],c[2],30);
    List<Double> times=new ArrayList<>();
    for(int r=0;r<rounds;r++)for(String[] c:cases){
      long s=System.nanoTime();
      if(c[0].equals("9"))e.candidates9(c[1],c[2],30);else e.candidates(c[1],c[2],30);
      times.add((System.nanoTime()-s)/1e3);
    }
    Collections.sort(times);
    double avg=times.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    System.out.printf("QUERY n=%d avg_us=%.1f median_us=%.1f p95_us=%.1f max_us=%.1f%n",
      times.size(),avg,times.get(times.size()/2),
      times.get((int)(times.size()*0.95)),times.get(times.size()-1));
    Set<String> seen=new HashSet<>(); List<String[]> prefixes=new ArrayList<>();
    for(String[] c:cases)for(int len=2;len<=c[1].length();len++){
      String pre=c[1].substring(0,len);
      if(seen.add(c[0]+":"+pre))prefixes.add(new String[]{c[0],pre});
    }
    List<Double> ptimes=new ArrayList<>();
    for(String[] c:prefixes){
      long s=System.nanoTime();
      if(c[0].equals("9"))e.candidates9(c[1],"",30);else e.candidates(c[1],"",30);
      ptimes.add((System.nanoTime()-s)/1e3);
    }
    Collections.sort(ptimes);
    double pavg=ptimes.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    System.out.printf("PREFIX n=%d avg_us=%.1f median_us=%.1f p95_us=%.1f max_us=%.1f%n",
      ptimes.size(),pavg,ptimes.get(ptimes.size()/2),
      ptimes.get((int)(ptimes.size()*0.95)),ptimes.get(ptimes.size()-1));
    System.out.printf("RSS_MB_FINAL %.1f%n",rssMb());
  }
}
