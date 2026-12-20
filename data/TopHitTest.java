// Fixed first-candidate hit-rate set (v2.7.36): run BEFORE and AFTER
// any ranking-weight change; reports strict Top1, effective Top1
// (sentence front-chunk rule: first candidate is the front chunk of
// the wanted sentence and the whole sentence is within Top12), and
// Top4. Also asserts candidate governance (correction ledger / pin /
// demote / forget), association purification and decay compression.
//   javac -encoding UTF-8 -d /tmp/rtest src/com/zwx/ime/Engine.java data/TopHitTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/rtest TopHitTest app/assets/lexicon.tsv.gz std
//   java -Dfile.encoding=UTF-8 -cp /tmp/rtest TopHitTest /tmp/lex-rimeice.gz rimeice
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class TopHitTest{
  static int total=0,strict1=0,eff1=0,top4=0,fails=0;
  static void eval(String tag,List<String> l,String want){
    total++;
    boolean s1=!l.isEmpty()&&l.get(0).equals(want);
    boolean e1=s1||(want.length()>=4&&l.indexOf(want)>=0&&l.indexOf(want)<12
                    &&want.startsWith(l.get(0)));
    boolean t4=l.subList(0,Math.min(4,l.size())).contains(want)||e1;
    if(s1)strict1++; if(e1)eff1++; if(t4)top4++;
    System.out.println((e1?"HIT  ":"MISS ")+tag+" want="+want+" got="
      +(l.isEmpty()?"<empty>":l.subList(0,Math.min(4,l.size()))));
  }
  static void check(String tag,boolean ok){
    System.out.println((ok?"PASS ":"FAIL ")+tag);
    if(!ok)fails++;
  }
  public static void main(String[] a)throws Exception{
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    String ed=a.length>1?a[1]:"";
    System.out.println("== "+ed+" size="+e.size());
    // exact typed words must lead (layer: complete exact match)
    String[][] exact={
      {"shezhi","设置"},{"shouji","手机"},{"diannao","电脑"},{"xuexiao","学校"},
      {"gongsi","公司"},{"pengyou","朋友"},{"jintian","今天"},{"mingtian","明天"},
      {"zhongguo","中国"},{"beijing","北京"},{"shanghai","上海"},{"xiexie","谢谢"},
      {"nihao","你好"},{"women","我们"},{"tamen","他们"},{"keyi","可以"},
      {"meiyou","没有"},{"zhidao","知道"},{"shijian","时间"},{"gongzuo","工作"},
      {"xuexi","学习"},{"shenghuo","生活"},{"dianhua","电话"},{"yinhang","银行"},
      {"yiyuan","医院"},{"chaoshi","超市"},{"ditie","地铁"},{"huoche","火车"},
      {"feiji","飞机"},{"tiantian","天天"},{"haochi","好吃"},{"kaixin","开心"},
      {"wo","我"},{"ni","你"},{"hao","好"},{"tan","谈"},{"de","的"},
    };
    for(String[] c:exact)eval("exact-"+c[0],e.candidates(c[0],"",30),c[1]);
    // whole sentences: front chunk first, whole within reach
    String[][] sent={
      {"woxiangni","我想你"},{"nihaoma","你好吗"},{"xiexieni","谢谢你"},
      {"womenyiqikandianying","我们一起看电影"},{"jintianquchifan","今天去吃饭"},
      {"xuexizhongwen","学习中文"},{"mingtianjian","明天见"},{"wodepengyou","我的朋友"},
      {"manmandizou","慢慢地走"},{"paodekuai","跑得快"},{"womenzaijia","我们在家"},
      {"buyaozailai","不要再来"},{"tademama","他的妈妈"},{"dianhuahaoma","电话号码"},
    };
    for(String[] c:sent)eval("sent-"+c[0],e.candidates(c[0],"",30),c[1]);
    // context function words
    eval("ctx-de1",e.candidates("de","我",30),"的");
    eval("ctx-de2",e.candidates("de","慢慢",30),"地");
    eval("ctx-de3",e.candidates("de","跑",30),"得");
    eval("ctx-zai1",e.candidates("zai","不要",30),"再");
    eval("ctx-zai2",e.candidates("zai","我们",30),"在");
    // incomplete tail / jianpin / fuzzy / correction (tolerant layers
    // must stay reachable but never bury the exact cases above)
    eval("prefix-shouj",e.candidates("shouj","",30),"手机");
    eval("jianpin-xxn",e.candidates("xxn","",30),"谢谢你");
    eval("jianpin-nh",e.candidates("nh","",30),"你好");
    eval("jianpin-zgr",e.candidates("zgr","",30),"中国人");
    eval("fuzzy-zongguo",e.candidates("zongguo","",30),"中国");
    eval("correct-woxangni",e.candidates("woxangni","",30),"我想你");
    // 9-key: full code, jianpin, exact syllable
    eval("9-nihao",e.candidates9("64426","",30),"你好");
    eval("9-shezhi",e.candidates9("743944","",30),"设置");
    eval("9-996",e.candidates9("996","",30),"谢谢你");
    eval("9-947",e.candidates9("947","",30),"中国人");
    eval("9-64",e.candidates9("64","",30),"你好");
    eval("9-tan",e.candidates9("826","",30),"谈");
    eval("9-xiang",e.candidates9("94264","",30),"想");
    System.out.printf("TOPHIT %s strictTop1=%d/%d %.1f%% effTop1=%d/%d %.1f%% Top4=%d/%d %.1f%%%n",
      ed,strict1,total,100.0*strict1/total,eff1,total,100.0*eff1/total,
      top4,total,100.0*top4/total);
    // ---- governance / purification / decay (mutates engine: last) ----
    // correction ledger: taught choice pins for same code+context only
    List<String> before=e.candidates("tan","",30);
    String alt=null;
    for(String s:before)if(s.length()==1&&!s.equals(before.get(0))){alt=s;break;}
    e.noteCorrection("tan","我们",before.get(0),alt);
    check("ledger-pins-taught",e.candidates("tan","我们",30).get(0).equals(alt));
    check("ledger-context-scoped",!e.candidates("tan","",30).get(0).equals(alt)
          ||before.get(0).equals(alt));
    // pin / demote / forget
    e.pinCandidate("叹");
    check("pin-front",e.candidates("tan","",30).get(0).equals("叹"));
    e.demoteCandidate("叹");
    check("demote-out-of-front4",
      !e.candidates("tan","",30).subList(0,Math.min(4,e.candidates("tan","",30).size())).contains("叹"));
    for(int i=0;i<3;i++)e.learn("弹");
    e.forgetLearning("弹");
    check("forget-clears-count",!e.userCounts().containsKey("弹"));
    // association purification: no punctuation/emoji in first two
    for(String prev:new String[]{"我到家了","谢谢","今天天气不错","集合"}){
      List<String> as=e.associate(prev,14);
      boolean clean=as.size()>=2&&as.get(0).chars().allMatch(c->c>=0x4e00&&c<=0x9fff)
                   &&as.get(1).chars().allMatch(c->c>=0x4e00&&c<=0x9fff);
      check("assoc-clean-"+prev+" "+as.subList(0,Math.min(4,as.size())),clean);
    }
    // decay tick compresses outliers, keeps small counts intact
    Map<String,Integer> m=new HashMap<>();m.put("甲",100);m.put("乙",3);
    e.setUserCount(m);e.decayTick();
    check("decay-compresses",e.userCounts().get("甲")<100&&e.userCounts().get("甲")>=24);
    check("decay-keeps-small",e.userCounts().get("乙")==3);
    if(fails>0){System.out.println("FAIL governance "+fails);System.exit(1);}
    // ranking floor: effective Top1 and Top4 must stay high on both editions
    if(eff1<total-4||top4<total-2){
      System.out.println("FAIL ranking floor");System.exit(1);}
    System.out.println("ALL PASS (tophit)");
  }
}
