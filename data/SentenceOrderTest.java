// v2.7.31: whole-sentence input must NOT put the whole decoded
// sentence first. Front = first word/char chunk decoded in
// whole-sentence context, then first entry/char + front-span
// alternatives, whole sentence demoted but reachable. Short
// phrases (<=3 syllables) and personal habitual sentences keep
// the whole candidate first.
// Run: javac -encoding UTF-8 -d /tmp/sot src/com/zwx/ime/Engine.java data/SentenceOrderTest.java
//      java -Dfile.encoding=UTF-8 -cp /tmp/sot SentenceOrderTest app/assets/lexicon.tsv.gz std
import com.zwx.ime.*;import java.io.*;import java.util.*;
public class SentenceOrderTest{
 static int fail=0;
 static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fail++;}
 static int rank(List<Engine.Cand> l,String w){
   for(int i=0;i<l.size();i++)if(l.get(i).text.equals(w))return i+1;return -1;}
 static String top(List<Engine.Cand> l,int n){
   StringBuilder sb=new StringBuilder();
   for(int i=0;i<Math.min(n,l.size());i++)sb.append(l.get(i).text)
     .append('(').append(l.get(i).consumed).append(") ");
   return sb.toString();}
 public static void main(String[] a)throws Exception{
  Engine e=new Engine();e.load(new FileInputStream(a[0]));
  e.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
  String label=a.length>1?a[1]:"";
  // {pinyin, expected front chunk, whole sentence}
  String[][] sents={
   {"wojintianquchaoshimaicaile","我今天","我今天去超市买菜了"},
   {"tashiwodepengyou","他是","他是我的朋友"},
   {"xiexienidebangzhu","谢谢你","谢谢你的帮助"},
   {"woxiangqubeijinglvyou","我想",null},
   {"jintianqitianhenhao","今天",null},
   {"womenyaoquchifanle","我们","我们要去吃饭了"},
   {"zhegeshoujihenhaoyong","这个","这个手机很好用"},
   {"womingtianquxuexiao","我明天","我明天去学校"},
   {"womenyiqikandianying","我们","我们一起看电影"},
   {"jintiantianqihenhao","今天天气","今天天气很好"},
  };
  for(String[] s:sents){
   for(int nine=0;nine<2;nine++){
    String input=nine==1?Engine.digitCode(s[0]):s[0];
    List<Engine.Cand> c=nine==1?e.candidates9C(input,"",30)
                                :e.candidatesC(input,"",30);
    String tag=label+" "+(nine==1?"9":"26")+" "+s[0];
    // front chunk may be a longer first entry on the other
    // lexicon （我想去/我们一起）: must start with the expected
    // chunk and stay a proper prefix of the sentence
    check(!c.isEmpty()&&c.get(0).text.startsWith(s[1]),
      tag+" front starts "+s[1]+" got "+top(c,6));
    check(!c.isEmpty()&&c.get(0).consumed<input.length(),
      tag+" front consumes part only "+top(c,3));
    if(s[2]!=null&&nine==0){
     int r=rank(c,s[2]);
     check(r>=3&&r<=12,tag+" whole "+s[2]+" demoted rank="+r+" "+top(c,10));
    }
    if(nine==1){ // 9-key whole decode may differ; it must still be demoted, not first
     int wr=-1;
     for(int i=0;i<c.size();i++)
       if(c.get(i).consumed>=input.length()
          &&Engine.stripSentencePunct(c.get(i).text).length()>=4){wr=i+1;break;}
     check(wr>=3&&wr<=12,tag+" whole-length cand demoted rank="+wr+" "+top(c,10));
    }
   }
  }
  // sequential picking: pick front chunk, remainder re-decodes
  // with the picked text as context, next front chunk follows
  List<Engine.Cand> c1=e.candidatesC("tashiwodepengyou","",30);
  String rest="tashiwodepengyou".substring(c1.get(0).consumed);
  List<Engine.Cand> c2=e.candidatesC(rest,c1.get(0).text,30);
  check(c1.get(0).text.equals("他是")&&rest.equals("wodepengyou")
        &&!c2.isEmpty()&&c2.get(0).text.startsWith("我"),
    label+" sequential 他是 -> "+rest+" -> "+top(c2,4));
  // short phrases keep whole first
  check(e.candidates("nihaoma","",30).get(0).equals("你好吗"),
    label+" nihaoma whole first "+e.candidates("nihaoma","",5));
  check(e.candidates("xiexieni","",30).get(0).equals("谢谢你"),
    label+" xiexieni whole first "+e.candidates("xiexieni","",5));
  check(e.candidates9("42633","",30).get(0).equals("好的"),
    label+" 42633 好的 first "+e.candidates9("42633","",5));
  check(e.candidates("hao'de","",30).get(0).equals("好的"),
    label+" hao'de 好的 first "+e.candidates("hao'de","",5));
  // separator sentence: front chunk first, whole demoted
  List<Engine.Cand> sep=e.candidatesC("ta'shi'wo'de'peng'you","",30);
  check(!sep.isEmpty()&&!sep.get(0).text.equals("他是我的朋友")
        &&rank(sep,"他是我的朋友")>=2&&rank(sep,"他是我的朋友")<=8,
    label+" separator sentence front chunk "+top(sep,8));
  // personal habitual sentence keeps the front (high confidence)
  Engine e2=new Engine();e2.load(new FileInputStream(a[0]));
  e2.loadBigram(new FileInputStream("app/assets/bigram.tsv.gz"));
  long now=1000000L;
  for(int i=0;i<2;i++){now+=1000;
    e2.noteCommittedPhrase("我今天去超市买菜了",
      "wo jin tian qu chao shi mai cai le".split(" "),now);
    e2.breakPhraseRun();}
  List<Engine.Cand> pc=e2.candidatesC("wojintianquchaoshimaicaile","",30);
  check(!pc.isEmpty()&&pc.get(0).text.equals("我今天去超市买菜了"),
    label+" personal sentence keeps front "+top(pc,4));
  System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
  if(fail>0)System.exit(1);
 }
}
