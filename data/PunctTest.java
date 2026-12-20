// Auto-punctuation + symbol candidates + long-press narrowing
// test (v2.7.12; v2.7.15 symbols rank second, Han first).
// Run from repo root:
//   javac -encoding UTF-8 -d /tmp/ptest src/com/zwx/ime/Engine.java \
//     src/com/zwx/ime/SelectionNarrower.java data/PunctTest.java
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest PunctTest app/assets/lexicon.tsv.gz std
//   java -Dfile.encoding=UTF-8 -cp /tmp/ptest PunctTest /tmp/lex-rimeice.gz rimeice
import com.zwx.ime.*;
import java.io.*;
import java.util.*;
public class PunctTest{
  static int fail=0;
  static void check(boolean ok,String msg){
    System.out.println((ok?"PASS ":"FAIL ")+msg); if(!ok)fail++;
  }
  static int rank(List<String> l,String w){int i=l.indexOf(w);return i<0?-1:i+1;}
  static long now=2000000L;
  static void say(Engine e,String text,String syl){
    now+=1000;e.noteCommittedPhrase(text,syl.split(" "),now);e.breakPhraseRun();
  }
  public static void main(String[] a)throws Exception{
    String label=a.length>1?a[1]:"";
    Engine e=new Engine();
    e.load(new FileInputStream(a[0]));
    e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
    System.out.println("== "+label+" size="+e.size());

    // regression: short jianpin untouched by punctuation variants
    check(rank(e.candidates9("996","",30),"谢谢你")==1,"996 谢谢你 #1 (no punct variant)");
    check(rank(e.candidates9("64426","",30),"你好")==1,"64426 你好 #1");
    List<String> xiang=e.candidates9("94264","",30);
    check(rank(xiang,"想")<=3&&rank(xiang,"向")<=3,"94264 想/向 front");
    List<String> tan=e.candidates9("826","",30);
    check(rank(tan,"谈")<=3&&rank(tan,"弹")>=1&&rank(tan,"弹")<=8,"826 谈/弹 front");

    // 1) punctuation judgment rules
    check(Engine.sentencePunct("你吃饭了吗").equals("？"),"question 吗 -> ？");
    check(Engine.sentencePunct("你在哪里").equals("？"),"question 哪里 -> ？");
    check(Engine.sentencePunct("这是什么").equals("？"),"question 什么 -> ？");
    check(Engine.sentencePunct("太好了").equals("！"),"exclaim 太好了 -> ！");
    check(Engine.sentencePunct("谢谢你的帮助").equals("！"),"exclaim 谢谢 -> ！");
    check(Engine.sentencePunct("快点过来").equals("！"),"imperative 快点 -> ！");
    check(Engine.sentencePunct("我到家了").equals("。"),"statement -> 。");
    check(Engine.sentencePunct("我到家了。").equals(""),"already punctuated -> none");
    check(Engine.sentencePunct("谢谢你").equals(""),"short word -> none");
    check(Engine.stripSentencePunct("我到家了。").equals("我到家了"),"strip punct");

    // learned phrases carry punctuation, punctuated first, plain next
    say(e,"你吃饭了吗","ni chi fan le ma");say(e,"你吃饭了吗","ni chi fan le ma");
    List<String> q9=e.candidates9("62356","",30); // n c f l m initials
    System.out.println("62356 top4="+q9.subList(0,Math.min(4,q9.size())));
    check(rank(q9,"你吃饭了吗")==1&&rank(q9,"你吃饭了吗？")==2,
      "question phrase plain first, ？ second (9-key jianpin)");
    List<String> q26=e.candidates("ncflm","",30);
    check(rank(q26,"你吃饭了吗")==1&&rank(q26,"你吃饭了吗？")==2,"question phrase plain first, ？ second (26-key)");

    say(e,"我到家了","wo dao jia le");say(e,"我到家了","wo dao jia le");
    List<String> d9=e.candidates9("9355","",30);
    System.out.println("9355 top4="+d9.subList(0,Math.min(4,d9.size())));
    check(rank(d9,"我到家了")==1&&rank(d9,"我到家了。")==2,
      "statement phrase plain first, 。 second");
    // prefix prediction also punctuated
    List<String> pre=e.candidates9("93","",30);
    check(rank(pre,"我到家了")>=1&&rank(pre,"我到家了")<=3
      &&rank(pre,"我到家了。")==rank(pre,"我到家了")+1,
      "prefix 93 predicts plain front, 。 right after "+pre.subList(0,Math.min(5,pre.size())));
    // whole-sentence decode punctuated
    List<String> dec=e.candidates("wodaojiale","",30);
    System.out.println("wodaojiale top4="+dec.subList(0,Math.min(4,dec.size())));
    check(rank(dec,"我到家了")==1&&rank(dec,"我到家了。")==2,"full-pinyin decode plain first, 。 second");
    // learning counts bare text: punctuated commit still one phrase
    check(e.phraseCounts().getOrDefault("我到家了",0)==2,"phrase count on bare text");
    // autoPunct off: plain only
    e.autoPunct=false;
    check(rank(e.candidates9("9355","",30),"我到家了")==1
      &&rank(e.candidates9("9355","",30),"我到家了。")<0,"autoPunct off -> plain only");
    e.autoPunct=true;

    // 2) symbol by name: jianpin + full pinyin, both keyboards
    List<String> gth=e.candidates("gth","",30);System.out.println("gth top4="+gth.subList(0,Math.min(4,gth.size())));
    check(rank(gth,"感叹号")==1&&rank(gth,"！")==2,"gth -> 感叹号 #1, ！ #2");
    check(rank(e.candidates("gantanhao","",30),"感叹号")==1&&rank(e.candidates("gantanhao","",30),"！")==2,"gantanhao -> 感叹号 #1, ！ #2");
    check(rank(e.candidates("wenhao","",30),"问号")==1&&rank(e.candidates("wenhao","",30),"？")==2,"wenhao -> 问号 #1, ？ #2");
    check(rank(e.candidates("wh","",30),"？")>=2&&rank(e.candidates("wh","",30),"？")<=3,"wh -> Han #1, ？ #2-3");
    check(rank(e.candidates("juhao","",30),"句号")==1&&rank(e.candidates("juhao","",30),"。")==2,"juhao -> 句号 #1, 。 #2");
    check(rank(e.candidates("douhao","",30),"逗号")==1&&rank(e.candidates("douhao","",30),"，")==2,"douhao -> 逗号 #1, ， #2");
    check(rank(e.candidates("shengluehao","",30),"省略号")==1&&rank(e.candidates("shengluehao","",30),"……")==2,"shengluehao -> 省略号 #1, …… #2");
    check(rank(e.candidates("kuohao","",30),"括号")==1&&rank(e.candidates("kuohao","",30),"（）")==2,"kuohao -> 括号 #1, （） #2");
    List<String> g9=e.candidates9("484","",30);System.out.println("484 top4="+g9.subList(0,Math.min(4,g9.size())));
    check(rank(g9,"感叹号")==1&&rank(g9,"！")==2,"9-key 484 -> 感叹号 #1, ！ #2");
    check(rank(e.candidates9("936426","",30),"问号")==1&&rank(e.candidates9("936426","",30),"？")==2,"9-key wenhao -> 问号 #1, ？ #2");
    // prefix of symbol name still offers symbol
    check(rank(e.candidates("gantan","",30),"！")>=2,"gantan prefix -> Han #1, ！ present after");

    // association row carries punctuation, mood first
    List<String> aq=e.associate("你吃饭了吗",12);
    System.out.println("assoc 你吃饭了吗 top5="+aq.subList(0,Math.min(5,aq.size())));
    check(rank(aq,"？")>=3&&rank(aq,"？")<=4,"assoc after question: Han first two, ？ behind (v2.7.36 purification)");
    List<String> ad=e.associate("我到家了",12);
    check(rank(ad,"。")>=3&&rank(ad,"。")<=4,"assoc after statement: Han first two, 。 behind (v2.7.36)");
    List<String> ac=e.associate("我到",12);
    System.out.println("assoc 我到 top5="+ac.subList(0,Math.min(5,ac.size())));
    check(rank(ac,"家了")==1&&rank(ac,"。")>=3,"assoc completion 家了 first, punct behind first two");
    List<String> aw=e.associate("打",12);
    check(rank(aw,"。")>=1||rank(aw,"，")>=1,"assoc after word: punct present "+aw);
    // symbol frequency learning lifts a just-used symbol
    for(int i=0;i<5;i++)e.learnSymbol("！");
    List<String> af=e.associate("我到家了",12);
    System.out.println("assoc after ！x5 top5="+af.subList(0,Math.min(5,af.size())));
    check(rank(af,"！")>=1&&rank(af,"！")<rank(af,"？"),
      "used ！ ranks before unused ？");
    check(e.symbolCount("！")==5,"symbol count persisted in userCount");

    // ordering: exact char/word first, phrases after by count
    List<String> oWo=e.candidates("wo","",30);
    check(rank(oWo,"我")==1&&rank(oWo,"我到家了")==2&&rank(oWo,"我到家了。")==3,"wo: 我#1 phrase#2 punct#3");
    List<String> oWd=e.candidates("wodao","",30);
    check(rank(oWd,"我到")==1&&rank(oWd,"我到家了")==2&&rank(oWd,"我到家了。")==3,"wodao: 我到#1 phrase#2 punct#3");
    List<String> o9=e.candidates9("9","",30);
    check(rank(o9,"我")==1&&rank(o9,"我到家了")==2&&rank(o9,"我到家了。")==3,"9: 我#1 phrase#2 punct#3 "+o9.subList(0,4));
    List<String> o93=e.candidates9("93","",30);
    check(rank(o93,"我到")==1&&rank(o93,"我到家了")==2&&rank(o93,"我到家了。")==3,"93: 我到#1 phrase#2 punct#3 "+o93.subList(0,4));

    // symbol-name exhaustive audit (v2.7.14): every table entry
    // reachable by full pinyin, jianpin initials, 9-key full code
    String[][] symTab=Engine.symbolTable();
    int symBad=0;StringBuilder symBadList=new StringBuilder();
    java.util.function.Function<String,String> code9=py->{
      StringBuilder b=new StringBuilder();
      for(char c:py.toCharArray())b.append("22233344455566677778889999".charAt(c-'a'));
      return b.toString();};
    for(String[] x:symTab){
      boolean okFull=rank(e.candidates(x[1],"",40),x[2])>=2;
      boolean okIni=x[3].length()<2||rank(e.candidates(x[3],"",40),x[2])>=2;
      boolean ok9=rank(e.candidates9(code9.apply(x[1]),"",40),x[2])>=2;
      if(!(okFull&&okIni&&ok9)){symBad++;
        if(symBadList.length()<300)symBadList.append(x[0]).append("/").append(x[1])
          .append(okFull?"":" fullX").append(okIni?"":" iniX").append(ok9?"":" 9X").append("; ");}}
    System.out.println("symbol audit entries="+symTab.length+" bad="+symBad+" "+symBadList);
    check(symBad==0,"symbol names exhaustive: "+symTab.length+" entries reachable, never #1");
    List<String> my=e.candidates("my","",30);System.out.println("my top4="+my.subList(0,Math.min(4,my.size())));
    check(rank(my,"$")>=2&&rank(my,"$")<=3&&!my.get(0).equals("$"),"my -> Han #1, $ #2-3");
    List<String> myFull=e.candidates("meiyuan","",30);System.out.println("meiyuan top4="+myFull.subList(0,Math.min(4,myFull.size())));
    check(rank(myFull,"美元")==1&&rank(myFull,"$")==2,"meiyuan -> 美元 #1, $ #2");
    List<String> my9=e.candidates9("6349826","",30);System.out.println("6349826 top4="+my9.subList(0,Math.min(4,my9.size())));
    check(rank(my9,"美元")==1&&rank(my9,"$")==2,"9-key meiyuan -> 美元 #1, $ #2");
    List<String> c69=e.candidates9("69","",30);
    check(rank(c69,"没有")==1&&rank(c69,"$")>=2,"69: 没有#1, $ reachable "+c69.subList(0,Math.min(6,c69.size())));
    check(rank(e.candidates("ouyuan","",30),"欧元")==1&&rank(e.candidates("ouyuan","",30),"€")==2,"ouyuan -> 欧元 #1, € #2");
    check(rank(e.candidates("yingbang","",30),"英镑")==1&&rank(e.candidates("yingbang","",30),"£")==2,"yingbang -> 英镑 #1, £ #2");
    check(rank(e.candidates("bitebi","",30),"比特币")==1&&rank(e.candidates("bitebi","",30),"₿")==2,"bitebi -> 比特币 #1, ₿ #2");
    check(rank(e.candidates("chuhao","",30),"除号")==1&&rank(e.candidates("chuhao","",30),"÷")==2,"chuhao -> 除号 #1, ÷ #2");
    check(rank(e.candidates("aixin","",30),"爱心")==1&&rank(e.candidates("aixin","",30),"♥")==2,"aixin -> 爱心 #1, ♥ #2");
    check(rank(e.candidates("banquan","",30),"版权")==1&&rank(e.candidates("banquan","",30),"©")==2,"banquan -> 版权 #1, © #2");
    // v2.7.27 field bug: keyi/kexi share 9-key code 5394; symbol
    // name 克西 must not steal first place from 可以 (ξ stays #2),
    // while exact 26-key kexi still promotes 克西/ξ
    List<String> keyi9=e.candidates9("5394","",30);
    System.out.println("5394 top4="+keyi9.subList(0,Math.min(4,keyi9.size())));
    check(rank(keyi9,"可以")==1&&rank(keyi9,"ξ")==2,"5394: 可以#1, ξ#2 (not 克西#1)");
    check(rank(e.candidates("kexi","",30),"克西")==1&&rank(e.candidates("kexi","",30),"ξ")==2,"kexi 26-key -> 克西 #1, ξ #2");
    // everyday whole word beats same-code stranger, sentence intact
    check(rank(e.candidates9("943943","",30),"谢谢")==1,"943943 谢谢 #1 (not 这些)");
    check(rank(e.candidates9("943943366494","",30),"这些东西")==1,"943943366494 这些东西 #1");
    check(rank(e.candidates9("949264","",30),"希望")==1,"949264 希望 #1");

    // 3) long-press narrowing state machine
    List<String> segs=Arrays.asList("我到家了","到家","家了","我","到","家","了","吃饭","你吃饭了吗");
    int[] n1=SelectionNarrower.narrow("你吃饭了吗",2,segs);
    check(n1!=null&&n1[0]==1&&n1[1]==2,"whole sentence -> word 吃饭 at anchor");
    int[] n2=SelectionNarrower.narrow("我现在在路上了马上到",5,
      Arrays.asList("现在","路上","马上","我","现","在","路","上","了","马","到"));
    check(n2!=null&&n2[1]>=2&&n2[1]<=4&&n2[0]<=5&&5<n2[0]+n2[1],
      "long sentence -> word segment containing anchor "+Arrays.toString(n2));
    int[] n3=SelectionNarrower.narrow("我到家了",-1,segs);
    check(n3!=null&&n3[0]==0&&n3[1]==4,"word-length selection unchanged");
    int[] n4=SelectionNarrower.narrow("今天天气真不错啊",3,Arrays.asList("今天","天气","不错"));
    check(n4!=null&&n4[0]==2&&n4[1]==2,"anchor in 天气 -> 天气");
    int[] n5=SelectionNarrower.narrow("今天天气真不错啊",4,Collections.emptyList());
    check(n5!=null&&n5[0]==4&&n5[1]==1,"no segments -> single char at anchor");
    // replacement touches only the narrowed target
    String sel="你吃饭了吗";int[] nn=SelectionNarrower.narrow(sel,2,segs);
    String replaced=sel.substring(0,nn[0])+"喝水"+sel.substring(nn[0]+nn[1]);
    check(replaced.equals("你喝水了吗"),"replace only narrowed word: "+replaced);

    // drag-expand: narrowed word -> drag handles to whole sentence
    // exits pick-again (copy), word-sized selection keeps it
    check(SelectionNarrower.isDragExpand(10,true,false,true),
      "drag to sentence -> exit reselect (copy)");
    check(!SelectionNarrower.isDragExpand(2,true,false,true),
      "word selection -> reselect stays");
    check(!SelectionNarrower.isDragExpand(10,false,false,true),
      "no reselect active -> ordinary selection untouched");
    check(!SelectionNarrower.isDragExpand(10,true,true,true),
      "echo of narrowed range -> not a drag");

    check(!SelectionNarrower.isDragExpand(10,true,false,false),
      "fresh long-press elsewhere -> re-narrow, not drag-exit");
    System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
    if(fail>0)System.exit(1);
  }
}
