import com.zwx.ime.PinyinEdit;
public class PinyinEditTest{
    static int fail=0;
    static void eq(Object got,Object want,String name){
        if(!String.valueOf(got).equals(String.valueOf(want))){
            System.out.println("FAIL "+name+" got="+got+" want="+want);fail++;
        }else System.out.println("ok "+name+"="+got);
    }
    public static void main(String[] a){
        eq(PinyinEdit.letterCount("wo'xiang'yao"),10,"letterCount");
        eq(PinyinEdit.letterCount(""),0,"letterCountEmpty");
        float[] b={10,20,30,40,50};
        eq(PinyinEdit.posForX(b,10),0,"tapStart");
        eq(PinyinEdit.posForX(b,24),1,"tapLeftHalf");
        eq(PinyinEdit.posForX(b,26),2,"tapRightHalf");
        eq(PinyinEdit.posForX(b,999),4,"tapBeyondEnd");
        eq(PinyinEdit.posForX(b,-5),0,"tapBeforeStart");
        eq(PinyinEdit.syllableStart("wo'xiang'yao",0),0,"sylStart0");
        eq(PinyinEdit.syllableStart("wo'xiang'yao",1),0,"sylStartMid1");
        eq(PinyinEdit.syllableStart("wo'xiang'yao",2),2,"sylStartBoundary");
        eq(PinyinEdit.syllableStart("wo'xiang'yao",6),2,"sylStartMid2");
        eq(PinyinEdit.syllableStart("wo'xiang'yao",7),7,"sylStart3");
        eq(PinyinEdit.syllableStart("wo'xiang'yao",10),7,"sylStartEnd");
        // insert/delete at arbitrary cursor (26-key letters)
        StringBuilder comp=new StringBuilder("woxiangyao");
        int cur=PinyinEdit.insert(comp,2,'m');
        eq(comp.toString(),"womxiangyao","insertMid");eq(cur,3,"insertCursor");
        cur=PinyinEdit.deleteBefore(comp,cur);
        eq(comp.toString(),"woxiangyao","deleteMid");eq(cur,2,"deleteCursor");
        cur=PinyinEdit.deleteBefore(comp,0);
        eq(comp.toString(),"woxiangyao","deleteAtStartNoop");eq(cur,0,"deleteAtStartCursor");
        cur=PinyinEdit.insert(comp,0,'a');
        eq(comp.toString(),"awoxiangyao","insertStart");
        cur=PinyinEdit.insert(comp,comp.length(),'x');
        eq(comp.toString(),"awoxiangyaox","insertEnd");
        // 9-key digits: same letter-index math
        StringBuilder d=new StringBuilder("96494269626");
        int dc=PinyinEdit.deleteBefore(d,2);
        eq(d.toString(),"9494269626","nineDelete");eq(dc,1,"nineDeleteCursor");
        dc=PinyinEdit.insert(d,dc,'6');
        eq(d.toString(),"96494269626","nineInsertBack");
        eq(PinyinEdit.clampPos(-3,5),0,"clampLow");
        eq(PinyinEdit.clampPos(99,5),5,"clampHigh");
        System.out.println(fail==0?"ALL PASS":"FAILURES="+fail);
        if(fail>0)System.exit(1);
    }
}
