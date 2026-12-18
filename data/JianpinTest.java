// Jianpin （简拼/首字母） test (v2.7.10, 2026-12-16): 9-key initials
// (996 -> 谢谢你） + 26-key initials (xxn -> 谢谢你） must work for the
// whole lexicon, not just common phrases, without breaking full
// pinyin. Run from repo root:
//   javac -encoding UTF-8 -d /tmp/jptest src/com/zwx/ime/Engine.java data/JianpinTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/jptest JianpinTest app/assets/lexicon.tsv.gz data/lexicon2.tsv std
//   java -Dfile.encoding=UTF-8 -cp /tmp/jptest JianpinTest /tmp/lex-rimeice.gz data/lexicon-rimeice.tsv rimeice
// (rimeice lexicon.gz: git show rimeice:app/assets/lexicon.tsv.gz)
import com.zwx.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class JianpinTest{
  static int fail=0;
  static void check(boolean ok,String msg){
    System.out.println((ok?"PASS ":"FAIL ")+msg);
    if(!ok)fail++;
  }
  static int rank(List<String> l,String w){int i=l.indexOf(w);return i<0?-1:i+1;}
  static String code9(String py){StringBuilder sb=new StringBuilder();
    for(String s:py.split(" "))sb.append(Engine.digitCode(s.substring(0,1)));return sb.toString();}
  static String ini(String py){StringBuilder sb=new StringBuilder();
    for(String s:py.split(" "))sb.append(s.charAt(0));return sb.toString();}
  public static void main(String[] a)throws Exception{
    String lexGz=a[0],lexTsv=a[1],label=a.length>2?a[2]:"";
    Engine e=new Engine(); long t0=System.nanoTime();
    e.load(new FileInputStream(lexGz));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    long loadMs=(System.nanoTime()-t0)/1000000;
    System.gc();Thread.sleep(200);
    long heap0=(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576;
    t0=System.nanoTime(); e.candidates9("996","",30);
    long first9Ms=(System.nanoTime()-t0)/1000000;
    System.gc();Thread.sleep(200);
    long heap1=(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576;
    System.out.println("== "+label+" size="+e.size()+" loadMs="+loadMs
      +" heapMB="+heap0+"->"+heap1+" (9key indexes incl. jianpin) first9Ms="+first9Ms);

    // 1) common words by initials: rank <=3 on both keyboards
    String[][] words={{"谢谢你","xie xie ni"},{"你好","ni hao"},{"我们","wo men"},
      {"中国人","zhong guo ren"},{"中国","zhong guo"},{"谢谢","xie xie"},
      {"朋友","peng you"},{"明天","ming tian"},{"今天","jin tian"},{"知道","zhi dao"},
      {"可以","ke yi"},{"没有","mei you"},{"什么","shen me"},{"怎么","zen me"},
      {"现在","xian zai"},{"时间","shi jian"},{"工作","gong zuo"},{"学习","xue xi"},
      {"手机","shou ji"},{"他们","ta men"}};
    for(String[] w:words){
      String c=code9(w[1]);
      List<String> l9=e.candidates9(c,"",80);
      List<String> l26=e.candidates(ini(w[1]),"",80);
      int r9=rank(l9,w[0]),r26=rank(l26,w[0]);
      System.out.println(w[0]+" 9key "+c+" rank="+r9+" top3="+l9.subList(0,Math.min(3,l9.size()))
        +" | 26 "+ini(w[1])+" rank="+r26);
      check(r9>=1&&r9<=3&&r26>=1&&r26<=3,w[0]+" jianpin top3 both keyboards");
    }
    // consumed = whole code (no residual composing after picking)
    boolean consumedOk=false;
    for(Engine.Cand c:e.candidates9C("996","",30))if(c.text.equals("谢谢你"))consumedOk=(c.consumed==3);
    check(consumedOk,"996 谢谢你 consumed=3");
    check(e.bestPy9("996","").equals("x'x'n"),"996 bubble x'x'n got "+e.bestPy9("996",""));

    // 2) full pinyin must not regress
    check(rank(e.candidates9("64426","",30),"你好")==1,"64426 你好 #1");
    List<String> xiang=e.candidates9("94264","",30);
    check(rank(xiang,"想")>=1&&rank(xiang,"想")<=3&&rank(xiang,"向")>=1&&rank(xiang,"向")<=3,"94264 想/向 front "+xiang.subList(0,5));
    List<String> tan=e.candidates9("826","",30);
    check(rank(tan,"谈")>=1&&rank(tan,"谈")<=3&&rank(tan,"弹")>=1&&rank(tan,"弹")<=8,"826 谈/弹 front "+tan.subList(0,8));
    check(rank(e.candidates9("748","",30),"书")>=1&&rank(e.candidates9("748","",30),"书")<=5,"748 书 front");
    check(rank(e.candidates("xiexieni","",30),"谢谢你")==1,"xiexieni 谢谢你 #1");
    check(rank(e.candidates("nihao","",30),"你好")==1,"nihao 你好 #1");
    String[][] sentences={{"wojintianquxuexiao","我今天去学校"},
      {"mingtianzaoshangjian","明天早上见"},{"woxiangchifan","我想吃饭"},
      {"tashuodehenyoudaoli","他说*很有道理"},{"womenyiqikandianying","我们一起看电影"},
      {"xiexienidebangzhu","谢谢你的帮助"}};
    for(String[] s:sentences){
      List<String> l=e.candidates(s[0],"",30);
      System.out.println(s[0]+" -> "+l.subList(0,Math.min(3,l.size())));
      // v2.7.31: whole sentence demoted behind front chunk
      boolean ok=rank(l,s[1])>=1&&rank(l,s[1])<=12
        &&s[1].startsWith(l.get(0));
      if(s[1].contains("*")){ok=l.get(0).startsWith("他说");boolean whole=false;
        for(int i=0;i<Math.min(12,l.size());i++)
          if(l.get(i).startsWith("他说")&&l.get(i).endsWith("很有道理"))whole=true;
        ok=ok&&whole;}
      check(ok,"sentence "+s[1]+" front chunk + whole top12");
    }
    // every legal syllable displays as itself (no split regression)
    int sylBad=0;
    for(String sy:new String[]{"zhang","xiang","shuang","ming","tan","xie","ni","hao","zhong","guo"})
      if(!e.segmentDisplay(sy).equals(sy))sylBad++;
    check(sylBad==0,"single syllables display whole");

    // 3) personal learning + user words reachable by jianpin
    e.learn("谢谢你");e.learn("谢谢你");e.learn("谢谢你");
    check(rank(e.candidates9("996","",30),"谢谢你")==1,"learned 谢谢你 still 996 #1");
    e.addUserWord("张文翔",new String[]{"zhang","wen","xiang"});
    List<String> zwx=e.candidates9("999","",80);
    System.out.println("user word 张文翔 999 rank="+rank(zwx,"张文翔")+" top5="+zwx.subList(0,Math.min(5,zwx.size())));
    check(rank(zwx,"张文翔")>=1,"user word by 9key jianpin");
    check(rank(e.candidates("zwx","",80),"张文翔")>=1,"user word by 26key jianpin");
    check("xiexieni".equals(e.pinyinOf("谢谢你")),"pinyinOf 谢谢你 (reselect)");

    // 4) coverage: jieba top-5000 multi-char words by initials
    Map<String,String> wordPy=new HashMap<>();
    for(String line:Files.readAllLines(Paths.get(lexTsv))){
      String[] p=line.split("\t");if(p.length>=2)wordPy.putIfAbsent(p[0],p[1]);
    }
    List<String[]> rows=new ArrayList<>();
    for(String line:Files.readAllLines(Paths.get("data/jieba_dict.txt"))){
      String[] p=line.split("\\s+");
      if(p.length>=2&&p[0].length()>=2&&p[0].matches("[\\u4e00-\\u9fff]+"))
        rows.add(new String[]{p[0],p[1]});
    }
    rows.sort((x,y)->Integer.compare(Integer.parseInt(y[1]),Integer.parseInt(x[1])));
    int n=0,inLex=0,hit10=0,hit30=0,hit80=0,hit10_26=0,hit30_26=0;
    int n2=0,h30_2=0,n3=0,h30_3=0,h10_3=0;
    List<String> fails=new ArrayList<>();
    long q0=System.nanoTime();
    for(int i=0;i<rows.size()&&n<5000;i++){
      String w=rows.get(i)[0];String py=wordPy.get(w);
      if(py==null)continue;
      if(py.split(" ").length!=w.length())continue;
      n++;inLex++;
      int r9=rank(e.candidates9(code9(py),"",80),w);
      int r26=rank(e.candidates(ini(py),"",80),w);
      if(r9>=1&&r9<=10)hit10++; if(r9>=1&&r9<=30)hit30++; if(r9>=1&&r9<=80)hit80++;
      if(w.length()==2){n2++;if(r9>=1&&r9<=30)h30_2++;}
      else{n3++;if(r9>=1&&r9<=30)h30_3++;if(r9>=1&&r9<=10)h10_3++;}
      if(r26>=1&&r26<=10)hit10_26++; if(r26>=1&&r26<=30)hit30_26++;
      if((r9<1||r9>30)&&fails.size()<15)fails.add(w+"/"+code9(py)+"/rank"+r9);
    }
    System.out.println("coverage top"+n+" inLex="+inLex
      +" 9key top10="+hit10+" ("+String.format("%.1f",100.0*hit10/n)+"%)"
      +" top30="+hit30+" ("+String.format("%.1f",100.0*hit30/n)+"%)"
      +" top80="+hit80+" ("+String.format("%.1f",100.0*hit80/n)+"%)"
      +" [2char n="+n2+" top30="+String.format("%.1f",100.0*h30_2/Math.max(1,n2))+"%"
      +" | 3+char n="+n3+" top10="+String.format("%.1f",100.0*h10_3/Math.max(1,n3))+"%"
      +" top30="+String.format("%.1f",100.0*h30_3/Math.max(1,n3))+"%]"
      +" | 26key top10="+hit10_26+" ("+String.format("%.1f",100.0*hit10_26/n)+"%)"
      +" top30="+hit30_26+" ("+String.format("%.1f",100.0*hit30_26/n)+"%)"
      +" queryMs="+(System.nanoTime()-q0)/1000000);
    System.out.println("9key misses>30 examples: "+fails);
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
