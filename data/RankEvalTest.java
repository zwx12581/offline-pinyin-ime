// Candidate ranking evaluation (v2.7.22): personal habit + usage
// frequency PRIMARY, context LM (bigram) AUXILIARY. Measures
// first-candidate accuracy on 的/地/得、在/再、他/她/它、frequent
// phrases, jianpin, correction and personal-phrase cases.
//   javac -encoding UTF-8 -d /tmp/rtest src/com/zwx/ime/Engine.java data/RankEvalTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/rtest RankEvalTest app/assets/lexicon.tsv.gz std
//   java -Dfile.encoding=UTF-8 -cp /tmp/rtest RankEvalTest /tmp/lex-rimeice.gz rimeice
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class RankEvalTest{
  static int total=0,hit=0;
  static void eval(String tag,List<String> l,String want){
    total++;
    // v2.7.31: sentence-like wants (>=4 chars) are demoted behind
    // a front chunk; hit = front chunk prefixes the want and the
    // whole want is within the first 12 candidates
    boolean ok=!l.isEmpty()&&(l.get(0).equals(want)
      ||(want.length()>=4&&l.indexOf(want)>=0&&l.indexOf(want)<12
         &&want.startsWith(l.get(0))));
    if(ok)hit++;
    System.out.println((ok?"HIT  ":"MISS ")+tag+" want="+want+" got="+(l.isEmpty()?"<empty>":l.subList(0,Math.min(3,l.size()))));
  }
  public static void main(String[] a)throws Exception{
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    System.out.println("== "+(a.length>1?a[1]:"")+" size="+e.size());
    // context-dependent function words (LM auxiliary role)
    String[][] ctx={
      {"wodepengyou","","我的朋友"},{"manmandizou","","慢慢地走"},
      {"paodekuai","","跑得快"},{"womenzaijia","","我们在家"},
      {"buyaozailai","","不要再来"},{"tademama","","他的妈妈"},
      {"de","我","的"},{"de","慢慢","地"},{"de","跑","得"},
      {"zai","不要","再"},{"zai","我们","在"},
      {"ta","姐姐","她"},{"ta","哥哥","他"},
    };
    for(String[] c:ctx)eval(c[0]+"|"+c[1],e.candidates(c[0],c[1],30),c[2]);
    // frequent phrases / whole sentences (frequency primary)
    String[][] freq={
      {"xiexieni","谢谢你"},{"zhongguoren","中国人"},{"nihaoma","你好吗"},
      {"womenyiqikandianying","我们一起看电影"},{"jintianquchifan","今天去吃饭"},
      {"xuexizhongwen","学习中文"},{"dianhuahaoma","电话号码"},
      {"woxiangni","我想你"},{"mingtianjian","明天见"},{"edu","额度"},
      {"woxangni","我想你"}, // typo correction gate unchanged
    };
    for(String[] c:freq)eval(c[0],e.candidates(c[0],"",30),c[1]);
    // exact typed match first, associations after (v2.7.23)
    String[][] exact={
      {"shezhi","设置"},{"shezhijiemian","设置界面"},{"shouji","手机"},
      {"diannao","电脑"},{"xuexiao","学校"},{"gongsi","公司"},
      {"pengyou","朋友"},{"jintian","今天"},{"mingtian","明天"},
      {"wo","我"},{"ni","你"},{"hao","好"},
    };
    for(String[] c:exact)eval("exact-"+c[0],e.candidates(c[0],"",30),c[1]);
    eval("exact9-shezhi",e.candidates9("743944","",30),"设置");
    // 9-key jianpin
    eval("996",e.candidates9("996","",30),"谢谢你");
    eval("947",e.candidates9("947","",30),"中国人");
    eval("64426",e.candidates9("64426","",30),"你好");
    // personal habit: phrase committed twice -> jianpin #1
    long now=1000000L;
    for(int i=0;i<2;i++){now+=1000;e.noteCommittedPhrase("我到家了","wo dao jia le".split(" "),now);e.breakPhraseRun();}
    eval("wdjl-personal",e.candidates("wdjl","",30),"我到家了");
    eval("9355-personal",e.candidates9("9355","",30),"我到家了");
    // personal word habit beats raw frequency: user keeps picking 弹 over 谈
    for(int i=0;i<5;i++)e.learn("弹");
    eval("tan-habit",e.candidates("tan","",30),"弹");
    // hotwords capped: never jump to #1 over habit/frequency
    e.setHotwords(Arrays.asList("谢谢您"));
    List<String> hw=e.candidates("xiexieni","",30);
    total++; boolean hwOk=!hw.isEmpty()&&hw.get(0).equals("谢谢你"); if(hwOk)hit++;
    System.out.println((hwOk?"HIT  ":"MISS ")+"hotword-cap got="+hw.subList(0,Math.min(3,hw.size())));
    System.out.println("ACCURACY "+hit+"/"+total+" = "+String.format("%.1f%%",100.0*hit/total));
    if(hit<total-3){System.out.println("FAIL too many misses");System.exit(1);}
    System.out.println("ALL PASS (eval)");
  }
}
