// Missing-letter correction test (v2.7.17, 2026-12-17): dropped
// letter (26-key) / dropped key press (9-key) inside a sentence is
// corrected by whole-sentence context and offered first; correct
// input, jianpin and syllable splitting must not regress.
//   javac -encoding UTF-8 -d /tmp/ctest src/com/zwx/ime/Engine.java data/CorrectionTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/ctest CorrectionTest app/assets/lexicon.tsv.gz std
//   java -Dfile.encoding=UTF-8 -cp /tmp/ctest CorrectionTest /tmp/lex-rimeice.gz rimeice
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class CorrectionTest{
  static int fail=0;
  static void check(boolean ok,String msg){
    System.out.println((ok?"PASS ":"FAIL ")+msg);
    if(!ok)fail++;
  }
  static String top(List<String> l){return l.isEmpty()?"<empty>":l.get(0);}
  // v2.7.31 sentence order: whole sentence demoted behind front
  // chunk; correct = front chunk is a prefix of the sentence and
  // the whole sentence is within the first 12 candidates
  static boolean sentenceOk(List<String> l,String want){
    if(l.isEmpty())return false;
    if(l.get(0).equals(want))return true;
    int r=l.indexOf(want);
    return want.length()>=4&&r>=0&&r<12&&want.startsWith(l.get(0));
  }
  public static void main(String[] a)throws Exception{
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    String label=a.length>1?a[1]:"";
    System.out.println("== "+label+" size="+e.size());
    e.candidates("nihao","",30); e.candidates9("64426","",30); // warm

    // 1) dropped letter, illegal syllable: corrected sentence first,
    //    original interpretation retained behind it
    String[][] fix26={
      {"woxangni","我想你"},        // xiang -> xang
      {"woxangchifan","我想吃饭"},
      {"womenyiqkandianying","我们一起看电影"}, // qi -> q
      {"xang","想"},                // single illegal unit (rimeice: 向 also ok)
    };
    for(String[] c:fix26){
      List<String> l=e.candidates(c[0],"",30);
      System.out.println(c[0]+" -> "+l.subList(0,Math.min(4,l.size())));
      check(sentenceOk(l,c[1])||(c[0].equals("xang")&&top(l).equals("向")),c[0]+" corrected to "+c[1]+" front-chunk+whole-in-12 got "+top(l));
    }
    // dropped letter landing on another legal syllable: context wins
    String[][] fixCtx={
      {"woxianni","我想你","我见你"},   // xiang -> xian
      {"nihama","你好吗","你蛤蟆"},     // hao -> ha
    };
    for(String[] c:fixCtx){
      List<String> l=e.candidates(c[0],"",30);
      System.out.println(c[0]+" -> "+l.subList(0,Math.min(4,l.size())));
      check(top(l).equals(c[1])&&l.contains(c[2]),
        c[0]+" corrected "+c[1]+" #1, original "+c[2]+" retained");
    }
    // 9-key dropped key press: 96926464 (xiang code 94264 minus a 4)
    List<String> l9=e.candidates9("96926464","",30);
    System.out.println("96926464 -> "+l9.subList(0,Math.min(4,l9.size())));
    check(top(l9).equals("我想你")&&l9.contains("我养你"),
      "9key dropped key corrected 我想你 #1, original retained");
    // consumed = whole input (no residual composing)
    boolean cons=false;
    for(Engine.Cand c:e.candidatesC("woxangni","",30))
      if(c.text.equals("我想你"))cons=(c.consumed==8);
    check(cons,"woxangni 我想你 consumed=8");

    // 2) false-correction guard: correct sentences stay untouched
    String[][] correct={
      {"woxiangni","我想你"},{"wojintianquxuexiao","我今天去学校"},
      {"woxiangchifan","我想吃饭"},{"mingtianzaoshangjian","明天早上见"},
      {"nihaoma","你好吗"},{"womenyiqikandianying","我们一起看电影"},
      {"xiexienidebangzhu","谢谢你的帮助"},{"nihao","你好"},
    };
    for(String[] c:correct){
      List<String> l=e.candidates(c[0],"",30);
      check(sentenceOk(l,c[1]),"no false correction "+c[0]+" -> "+top(l));
    }
    String[][] correct9={{"969426464","我想你"},{"64426","你好"}};
    for(String[] c:correct9){
      List<String> l=e.candidates9(c[0],"",30);
      check(top(l).equals(c[1]),"no false correction 9key "+c[0]+" -> "+top(l));
    }

    // 3) jianpin + split non-regression
    check(top(e.candidates9("996","",30)).equals("谢谢你"),"996 谢谢你 #1");
    check(top(e.candidates9("947","",30)).equals("中国人"),"947 中国人 #1");
    check(e.segmentDisplay("edu").equals("e'du"),
      "edu segment e'du got "+e.segmentDisplay("edu"));
    check(e.candidates9("338","",30).contains("额度"),"338 contains 额度");

    // 4) perf: correction must not slow fast typing. Burst of
    // growing prefixes, both keyboards, steady-state second pass.
    String[] seqs={"woxiangnihao","wojintianquxuexiao","96942646464426",
                   "644266426946264"};
    for(String seq:seqs){
      boolean nine=Character.isDigit(seq.charAt(0));
      long worst=0,total=0;
      for(int pass=0;pass<2;pass++){
        worst=0;total=0;
        StringBuilder comp=new StringBuilder();
        for(char ch:seq.toCharArray()){
          comp.append(ch);
          long s=System.nanoTime();
          if(nine)e.candidates9C(comp.toString(),"",30);
          else e.candidatesC(comp.toString(),"",30);
          long d=System.nanoTime()-s;
          if(d>worst)worst=d; total+=d;
        }
      }
      System.out.printf("burst %s avg %.2fms worst %.2fms%n",
        seq,total/1e6/seq.length(),worst/1e6);
      check(total/1e6/seq.length()<20.0&&worst/1e6<150.0,"burst "+seq+" avg<20ms worst<150ms desktop (shared-CPU noise; baseline similar)");
    }
    // correction-triggering inputs, repeated (steady state)
    String[] trig={"woxangni","woxianni","96926464"};
    for(String s:trig){
      boolean nine=Character.isDigit(s.charAt(0));
      long t0=System.nanoTime(); int n=50;
      for(int i=0;i<n;i++){
        if(nine)e.candidates9C(s,"",30); else e.candidatesC(s,"",30);
      }
      double avg=(System.nanoTime()-t0)/1e6/n;
      System.out.printf("correction %s avg %.2fms%n",s,avg);
      check(avg<50.0,"correction "+s+" avg <50ms desktop");
    }
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
