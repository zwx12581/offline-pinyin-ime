// Lexicon audit (2026-12-16): every single char x every reading ->
// 26-key candidates + 9-key forced-syllable candidates must contain
// the char; jieba top-N common words hit-rate; load time / heap.
// Run: javac -d /tmp/audit src/com/zwx/ime/Engine.java data/LexiconAudit.java
//      java -cp /tmp/audit Audit app/assets/lexicon.tsv.gz data/lexicon2.tsv
import com.zwx.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class Audit{
  public static void main(String[] a)throws Exception{
    String lexGz=a[0], lexTsv=a[1];
    long t0=System.nanoTime();
    Engine e=new Engine();
    e.load(new FileInputStream(lexGz));
    e.loadBigram(new FileInputStream("/home/hatch/workspace/android-ime/app/assets/bigram.tsv.gz"));
    long loadMs=(System.nanoTime()-t0)/1000000;
    System.gc(); Thread.sleep(200);
    long heap=(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576;
    System.out.println("size="+e.size()+" loadMs="+loadMs+" heapMB="+heap);
    // parse singles + word->py
    Map<String,List<String>> singles=new LinkedHashMap<>();
    Map<String,String> wordPy=new HashMap<>();
    for(String line:Files.readAllLines(Paths.get(lexTsv))){
      String[] p=line.split("\t"); if(p.length<2)continue;
      wordPy.putIfAbsent(p[0],p[1].replace(" ",""));
      if(p[0].length()==1) singles.computeIfAbsent(p[0],k->new ArrayList<>()).add(p[1]);
    }
    System.out.println("singleChars="+singles.size());
    // 1) every char, every reading -> 26key + 9key candidates
    int tot=0, miss26=0, miss9=0; List<String> ex26=new ArrayList<>(), ex9=new ArrayList<>();
    long q0=System.nanoTime();
    for(Map.Entry<String,List<String>> en:singles.entrySet()){
      for(String r:en.getValue()){
        tot++;
        if(!e.candidates(r,"",30).contains(en.getKey())){miss26++; if(ex26.size()<15)ex26.add(en.getKey()+"/"+r);}
        // 9-key real path: user taps the syllable in the left column (forced)
        Map<Integer,String> forced=new HashMap<>(); forced.put(0,r);
        boolean ok9=false;
        for(Engine.Cand c:e.candidates9C(Engine.digitCode(r),"",30,forced)) if(c.text.equals(en.getKey())){ok9=true;break;}
        if(!ok9){miss9++; if(ex9.size()<15)ex9.add(en.getKey()+"/"+r);}
      }
    }
    System.out.println("readings="+tot+" miss26="+miss26+" "+ex26+" miss9="+miss9+" "+ex9
      +" auditMs="+(System.nanoTime()-q0)/1000000);
    // 2) common words: jieba top multi-char, check in top30 by joined pinyin
    List<String[]> rows=new ArrayList<>();
    for(String line:Files.readAllLines(Paths.get("/home/hatch/workspace/android-ime/data/jieba_dict.txt"))){
      String[] p=line.split("\\s+"); if(p.length>=2&&p[0].length()>=2&&p[0].matches("[\\u4e00-\\u9fff]+"))
        rows.add(new String[]{p[0],p[1]});
    }
    rows.sort((x,y)->Integer.compare(Integer.parseInt(y[1]),Integer.parseInt(x[1])));
    for(int N:new int[]{5000,20000,50000}){
      int inLex=0,hit=0,first=0; List<String> missEx=new ArrayList<>();
      for(int i=0;i<N;i++){
        String w=rows.get(i)[0]; String py=wordPy.get(w);
        if(py==null){ if(missEx.size()<10)missEx.add(w+"(notinlex)"); continue; }
        inLex++;
        List<String> c=e.candidates(py,"",30);
        if(c.contains(w))hit++; else if(missEx.size()<10)missEx.add(w+"/"+py);
        if(!c.isEmpty()&&c.get(0).equals(w))first++;
      }
      System.out.println("top"+N+" inLex="+inLex+" hitTop30="+hit+" first="+first+" missEx="+missEx);
    }
    // spot regressions
    for(String py:new String[]{"tan","zuci","tanchulai","daodan","nihao","wojintianquchaoshi","yinhang","hangzhou","xuexi","changda","sange"})
      System.out.println(py+" -> "+e.candidates(py,"",10));
    // latency: 1000 mixed queries
    String[] qs={"nihao","wojintianquchaoshi","xuexi","zhongguo","pengyou","shouji","diannao","gongzuo","xiexie","mingtian"};
    long l0=System.nanoTime();
    for(int i=0;i<100;i++)for(String q:qs)e.candidates(q,"",30);
    System.out.println("1000 queries ms="+(System.nanoTime()-l0)/1000000);
  }
}
