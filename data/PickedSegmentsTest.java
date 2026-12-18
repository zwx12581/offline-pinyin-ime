import com.zwx.ime.PickedSegments;
public class PickedSegmentsTest{
    static int fail=0;
    static void eq(Object got,Object want,String name){
        if(!String.valueOf(got).equals(String.valueOf(want))){
            System.out.println("FAIL "+name+" got="+got+" want="+want);fail++;
        }else System.out.println("ok "+name+"="+got);
    }
    public static void main(String[] a){
        // whole sentence typed, picked front-to-back one by one:
        // wo'xiang'yao'chi'fan -> 我 | 想要 | (chi'fan still composing)
        PickedSegments p=new PickedSegments();
        eq(p.isEmpty(),true,"emptyAtStart");
        p.push("我","wo",1);
        p.push("想要","xiangyao",2);
        eq(p.size(),2,"twoSegs");
        eq(p.allText(),"我想要","allText");
        eq(p.texts().toString(),"[我, 想要]","texts");
        // tap the just-picked dark block （想要）: only it reverts
        String[] plan=p.planRevert(1);
        eq(plan[0],"想要","revertLastText");
        eq(plan[1],"xiangyao","revertLastCode");
        eq(p.sylCountFrom(1),2,"revertLastSyl");
        eq(p.size(),2,"planDoesNotMutate");
        p.truncate(1);
        eq(p.allText(),"我","afterTruncate");
        // re-pick differently, then tap the FIRST segment: it and
        // everything picked after it revert together
        p.push("想","xiang",1);
        String[] plan0=p.planRevert(0);
        eq(plan0[0],"我想","revertFromFirstText");
        eq(plan0[1],"woxiang","revertFromFirstCode");
        eq(p.sylCountFrom(0),2,"revertFromFirstSyl");
        p.truncate(0);
        eq(p.isEmpty(),true,"emptyAfterRevertAll");
        // invalid taps are no-ops
        eq(p.planRevert(0),null,"revertEmptyNull");
        p.push("好","hao",1);
        eq(p.planRevert(5),null,"revertOutOfRangeNull");
        eq(p.planRevert(-1),null,"revertNegativeNull");
        eq(p.size(),1,"invalidRevertKeepsSegs");
        // junk pushes ignored
        p.push("","x",1);p.push("x","",1);p.push(null,null,0);
        eq(p.size(),1,"junkPushIgnored");
        // 9-key digit codes restore verbatim
        PickedSegments n=new PickedSegments();
        n.push("好的","42633",2);
        eq(n.planRevert(0)[1],"42633","nineCodeRestored");
        n.clear();
        eq(n.isEmpty(),true,"clear");
        System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
        if(fail>0)System.exit(1);
    }
}
