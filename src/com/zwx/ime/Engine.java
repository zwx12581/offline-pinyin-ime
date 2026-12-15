package com.zwx.ime;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Pinyin lattice decoder: Viterbi over syllable lattice + unigram log-freq
 *  + bigram bonus (prev word + candidate forming a lexicon word / known collocation)
 *  + user-learned frequency. Context = last committed text. */
public class Engine {
    public static class Entry { public String word; public String[] syl; public String py; public double score;
        Entry(String w,String[] s,double sc){word=w;syl=s;py=String.join("",s);score=sc;} }
    /** Candidate + how many composing characters (pinyin letters in
     *  26-key, digit-code chars in 9-key) it consumes. A candidate that
     *  covers only the first word of a long composing string must commit
     *  just that part and KEEP the remaining pinyin composing (Baidu
     *  behaviour); discarding the remainder truncated whole sentences
     *  to the first one or two characters (v2.3.0 field bug). */
    public static class Cand { public String text; public int consumed;
        public Cand(String t,int c){text=t;consumed=c;} }
    // Lexicon is loaded on a background thread while the UI thread may
    // already query candidates (e.g. tapping the 9/26-key switch right
    // after opening the keyboard). Publishing half-built HashMaps caused
    // ConcurrentModificationException on the UI thread = IME crash.
    // Fix: build into local maps, publish atomically, queries return
    // empty until ready.
    /** Standard Mandarin toneless syllable table (406 syllables).
     *  The left column may ONLY ever show syllables from this table:
     *  every option (same-code, confusable swap, completion, and the
     *  typed segment itself) is filtered through it, so made-up
     *  spellings (zhaang, xion, ng, hm, single key letters) can never
     *  appear as tappable "pinyin" (v2.4.0 field feedback). */
    private static final Set<String> LEGAL=new HashSet<>(Arrays.asList(
        "a","ai","an","ang","ao","ba","bai","ban","bang","bao","bei","ben","beng","bi","bian","biao","bie","bin","bing","bo","bu","ca","cai","can","cang","cao","ce","cen","ceng","cha","chai","chan","chang","chao","che","chen","cheng","chi","chong","chou","chu","chua","chuai","chuan","chuang","chui","chun","chuo","ci","cong","cou","cu","cuan","cui","cun","cuo","da","dai","dan","dang","dao","de","dei","den","deng","di","dian","diao","die","ding","diu","dong","dou","du","duan","dui","dun","duo","e","ei","en","eng","er","fa","fan","fang","fei","fen","feng","fo","fou","fu","ga","gai","gan","gang","gao","ge","gei","gen","geng","gong","gou","gu","gua","guai","guan","guang","gui","gun","guo","ha","hai","han","hang","hao","he","hei","hen","heng","hong","hou","hu","hua","huai","huan","huang","hui","hun","huo","ji","jia","jian","jiang","jiao","jie","jin","jing","jiong","jiu","ju","juan","jue","jun","ka","kai","kan","kang","kao","ke","ken","keng","kong","kou","ku","kua","kuai","kuan","kuang","kui","kun","kuo","la","lai","lan","lang","lao","le","lei","leng","li","lia","lian","liang","liao","lie","lin","ling","liu","long","lou","lu","luan","lun","luo","lv","lve","ma","mai","man","mang","mao","me","mei","men","meng","mi","mian","miao","mie","min","ming","miu","mo","mou","mu","na","nai","nan","nang","nao","ne","nei","nen","neng","ni","nian","niang","niao","nie","nin","ning","niu","nong","nou","nu","nuan","nuo","nv","nve","o","ou","pa","pai","pan","pang","pao","pei","pen","peng","pi","pian","piao","pie","pin","ping","po","pou","pu","qi","qia","qian","qiang","qiao","qie","qin","qing","qiong","qiu","qu","quan","que","qun","ran","rang","rao","re","ren","reng","ri","rong","rou","ru","rua","ruan","rui","run","ruo","sa","sai","san","sang","sao","se","sen","seng","sha","shai","shan","shang","shao","she","shei","shen","sheng","shi","shou","shu","shua","shuai","shuan","shuang","shui","shun","shuo","si","song","sou","su","suan","sui","sun","suo","ta","tai","tan","tang","tao","te","teng","ti","tian","tiao","tie","ting","tong","tou","tu","tuan","tui","tun","tuo","wa","wai","wan","wang","wei","wen","weng","wo","wu","xi","xia","xian","xiang","xiao","xie","xin","xing","xiong","xiu","xu","xuan","xue","xun","ya","yan","yang","yao","ye","yi","yin","ying","yo","yong","you","yu","yuan","yue","yun","za","zai","zan","zang","zao","ze","zei","zen","zeng","zha","zhai","zhan","zhang","zhao","zhe","zhen","zheng","zhi","zhong","zhou","zhu","zhua","zhuai","zhuan","zhuang","zhui","zhun","zhuo","zi","zong","zou","zu","zuan","zui","zun","zuo"));
    public static boolean isLegalSyllable(String s){return s!=null&&LEGAL.contains(s);}
    private static final Set<String> LEGAL_CODES=new HashSet<>();
    static{for(String s:LEGAL)LEGAL_CODES.add(digitCode(s));}
    /** Common-character tiers (现代汉语常用字, highest-frequency first).
     *  Lexicon scores are WORD frequencies: a very common character
     *  that rarely stands alone as a word （思/晨/现/机/妈） scores far
     *  below same-sound strangers and got buried in the candidate
     *  list. Single-char candidates therefore get a character-
     *  frequency boost on top of word frequency, exact-pinyin
     *  priority and sentence context: ranking = 字频 x 拼音匹配 x
     *  整句上下文. Tier1 = 700 highest-frequency single characters,
     *  tier2 = next 1800 (常用字表 range) plus surnames/everyday
     *  characters; derived from lexicon single-char frequency
     *  filtered to GB2312 common characters. */
    private static final String COMMON1=
        "了是在的我他你有和不人这就也说都她上为对到去要中来把还会很得着个一好等地被那年能与又从给而但大将想过里多做后用时下看只以没让并吗它月于最吃再向更新可事走之前所才跟比出由听叫或见高道吧却们请当小谁日呢已使住像家问打该其死您啊起内话便钱太找点成写笑正门书带快号三如买长爱老水开拿真本天每手无路别及站先学因连进则至两此曾各讲字间另回难完者同分米头坐哪些花穿心倒自约作跑种车山二鱼女喝生受干即马杀帮忙早达送总著行张少教待按呀既名外热放仍往国美越处若副岁全称气啦条边远派四茶睡信市占位怕红应离哭拉较低元子么发脸五画错重刚区省非近病强卖段面风读第万今掉西狗变未河菜加次黑指神台部跳儿接王靠共反久刀冷酒相飞忘白南玩性转肉船火类且经属声口金搞据晚光州队旧活常满弄急均仅湖桥懂尽藏谈城药停换县传坏挂安电令办背算件提空军差词明选命直抓借黄海动清落入雨街亲随需剑建半敢场树双初关朝知脚拍任报深取留救骂系设定收唱身诗姓极男座皆除六量式师腿骑戴左党管猫饭包乱挺虽愿言抱甚改怪破线贵乘短意雪顶语杨右宽兵数洞草呆八丢东修假十妈盐血嘴爬图平龙七记洗球伤块游觉原流吓梦哦牛照某赢替望法够云枪瞧恨累啥交岛北弹烧偷凭李方断皮力响鬼几犯肯求冒躺搭须德九归贴冲合眼镇亦糖竟汤林楼追曰炒纸装呈通班度香表墙嘛文考店鸟铁主咬陪轻痛领闻必代村油熟旁搬刺撞英型物房化推吹胜笔毛周片页课青味抢蛋投躲含阿饿灯铺网食银份逼散圆床烟居机举喊理群制战票苦翻烤寄特级摸故似众养脱暖石色治支产歌煮卷慢乡踢俩兼木盖感厚亮喂底赶驻句闹斯折布俺输期官立架守隔体念倍钟射猪供足咱罢府细卡超醒哼绿稍劝具蛇调罪硬封职杯鸡步员逃猜试论贼土善率秒退朱铜蓝扔情抽赚碗塔骗辆存引祝星摆插";
    private static final String COMMON2=
        "郡毒酸获跨盯团解值室乃载瞎扑敌刘单查夏史族滑松利圈吻礼状娶易挑擦克汗切纯嗯根汉造欠科虎般涓浜拖项首掌院欲甲锛暗现冰广吨股象亚傻古列哥角惊丹棒器诸碰羊付题叹丁疼公吐编负疯灭牙鞋泥尚宫舞配春港毁集吴爹形忽招练章版叶置泡江田素狼权甜篇穷款粮抬齐滚圣紫操巴套紧臣节端升堂依陈偏核挖箭夹绕奇胖寺摔颇软凡组愈弦怎精帐恶乐租奖福灵民围遭脉混宝摇托扯墓骨世殿蒙醉客刷玉答苏爸伞跪牌拜横窗复瘦闯工层波吸灰湿奔音届捉志谢降艘唐户臭挥社持亿夜透敲锅沙纹矣剩绣颗轮压厂猛缺煎鄂鹿业剪承俄功排佛争攻果拔戏撒唉珍哩患移结砍尖挤罗烂余衣仗视盛薄惹费运仙害趁塞耳批堆睁额武砸跌辖握厅零订祭腰扇弯迟丝埋炸侧姊煤环遇货屋板喜伸计娘实父赴哈僧挡婚雄胡商盘尾绝补略柄瓦浅钻楚千怒劲刻休准浓税哄锁京虫莫登鼓熊朕踩奉废弱雕母恩雾韩兴欧捧矮斗鲜格纵藕吵哇涨虚营尝何芙界岂抹源刮曹质献拨富术扶掷义绑顾赤粗抛胸目帝哟晒岗烫整胃脑旗邦末脏划嫌驾扎聚致顺势闪确司瓶碎施秋参免赏辣麻镑坛尼扫沉保演瞪垂肩幅印伊窝御摘咋宋专样罚嫁阴智沿垸埃附踏微涂捡呼顿吾败弟奶迷饮杖闭孙魔险蒸决浠认洲显填烦庙瞒赵聊迎静限增测壳饶库卒撑嫩击观华斩耶渐始巨终粉哎继剧许拆己狂肥迁邪忌麦淡遂独曲陵递戒距糕寨秦饼注诏谱僭护怀园温识讯夫赛扣亡奏创飘例校槽料廊局审忠粘坤尊喀遍拼境丑密竹徒割袭蛮容诺爆磨皇思蜀尤尔湘歇肺蹲兽告辞抄然档钢辽缩财晃邀失采基证沾愣郎赌政泪舰纳乌挣炮抵秀展凶液勿挨呵宜氧佳谜鸭杩寻慌襄赐贾奴澶闲谷异困洒戳抗签削册窄阳阵催兄饱彩叉壮壁虾俱备百拐品郭峰瞅逛码宗讨娃幺涌尿梨鼻拱岭溜毕耍止拌爷碳盒滴君孔铅涔棣朵漆夺勾减联穴价鹰束律防奥钉糟壶湾唤恐馆季闷甩枚狠寒魏捐棵懒案庄震症亏标牵简膜袁伴净授斜仁亭漏露临稳钞猴健氨颈旨番跃剥钩亩孝堡噢旅冬揉扁粥垫怔录歪荆梅珠枝服吊熬颁弃嘉宁征严荣吉裂永氏叔籍棉添凑桶浮肿禁潜浣琴链误妖脊尸柳寰豆雇灌妃捏维轿俘晴眨裙氢鸿述监积针判士掘扒伏避锌卫潮岩役辟阁探辨沟晕廷荫凉柴阙痒庸贺池腹伯沪徐祖墩兜腾吼丘席皱矿柔扛镜磅庆仇嚼朗拥缠璇喘幕押议驴撕嘿魂冠咦鹅影执盗统灏筑赖宅弓劈酱堵撤腔谎纲染杂缝野妙拳陆唯搜擒忍助瓜坟捕截坑稿渡程债织规桌梁速敬暂域互乎济缘铲兰犹囊倚搁帽烈裹轴披兔谋历扭控汁景砖孤赞锦津突阔叠雷膝喵邻洛倾鞭袍陷铝绘搂扩汪泰娜岸姜帅评拟担威私剃姐轰珊榜耐农贱勇趟葬悬垮夸誉赔洪搅磕齿醋砰否罩棺缓锡摩勒什兆菌童恰渴咧遣玄胆忧巧牢敝焉径筋译柱浇碑妇荡疏肌箱剁嗨疾笨犬胪翁竖瀹峡阻豪触棍玛愁固键恭蟹川肝惨仪吕策堤闸乔肚冻拦荷盼润伪臂镖姑坚琳颤丽乖消拽粒瑜态焖扬缁翅龟察舵卿娥哨勤缚洋隐吞妻刑剂摄典酥泉坡资鲁掩溶沔隆炉蹇罐珞泽召霜瞥汞砌乾郑莲充唬卵衔菲雅栽息燕璧账晋帖贝杜磁捅宠妮枯雌挟妾委桃索粑优喔舍肠督檐厄井禀宰希抖欺尘访鼎抚藉杆稀偶夷庵惧俗渝婶鳞秃裁仓弗串呜捞艾俊觅逾肾碧挽妹拾乙灶怨窑残祀叙饰咸屏蠢寮磷镶返莱鹤赋播沈揪敏阶迈普蕲泼携允斤栏务斋茎辈溪候彼滩瀛杈逆炕舱警塌绮芯钦趋淑溅遮淮唇濂伙葱兑焦猎宣翼爪旺劫寸舌恕启岱杭澡贪喷导貌友哀崖蜂振欢鸣丸摊途卞幼蔡厮侯拒墨激革哉琼贤拴苔昏鼠汇姆筒嗤捣酶习啪兮衰谓釜後灞苗良奈屯侍驰脆岳掠邓棕咪繁浆汝辩侵衫仰祸卜棋撰旋咳嫂纪搓伐售筛哑惯眉符浪渔娟藻映遗蒜赦翘羽覆屡责叩陀贫疑钙璁庇嚷仆喇叮泛际技竞桂昆陡鸠堪窜苕郢瓷劳禾挠桩狮序靴忒炼鞑卦悟腌翠咽续艳嘻揭崇苯康褰鳙舔侨航硫予盆睿梢训楞绳隋梗卧铸模袋婆灾珂浸医荒誓丈龄舆缴辅诰凸於援澧坊彭妆逗兀刃宸斑哗袖硅泄损擅唔啄蒋秘丧匹碟凿详曼揽钓盏购挪幢萨戟虏栖篮窃董窟莎恼锰呛薛侄跺逮巢艺究舟逢姝坠侠笛扮帕钾穆腻熄奕宴碱惟逐啃伦泊示屁砂躬剌惜育拚鳌黔嫣屎卸娇迪娌浩谕杰驮浼驼斧艇瑕笼嵌畔倘拧胶渠佣傅兹迫醇晓獾奸爽坝熙匪餐瑰粤蹦凤陕鲸霍虹咯梳豫坦棱裘憋咏丐斡痰蘸丛午潭脾萧薇钠撮沐昭衬锋恒孟羞禹颂渣钛幸循塘煨凝材铃椒枕宿尺禅拂屈驱敕蓉嗣芳镍喙谏祠茨谨璋骞掐狱销频坪闽咀延掏析烘范诛漫烩享鲢攀胎乳滨牧慧锯冤浑韦妥释寿甘暮筹遵馋呸娑伽瑙姹效霸佐拎巡拣盟乞涉窖笃缸圭址宇詹卢荤肃悲宏晾箢聘椅鞍株徙纱菊丰贷蝉吏唷辇卤冈揖械博桑茬构棚企瑞适拢匾韵惠滇豹妄淫嵋促绉葛彦桨耙膳哲轨诚剿旱歼毙逸狭畅贯呗暴森颊捷瀵悔炎盲氯窦姥裤陶羹熏璺铀匠搴鳄簿幽浙胀佑薪茅蜡捆舒悉罕攒橙申阅彬黎裕梯捎螺皖栋氟摹杉藩鳖预储铮赣诀锥俞堕夔蒿辱蚁捂慈芝怡驿瓣贡饵煌榻榨澳裸盾耕脂凌择昔眯勘嗅厨慕舅晁贸慎危蕉铣咖谭耿迅漠孕恋樊寇甥益蔚甄询闵靳讶虑戈柿蛛况钥庞廉昼郝尹慰袜锻葡币姬苍夕寞厕纺植柯蹈蓬钮虞戚姚瀑缪屿阮萝蜜愤倪邮抑愉崩汽啸潘暨奋诊雍姻翟廖殖禄燥茹烛宾媒匡鲍莓沃朋赠沼祷饺啤炭伍庭邵诞旦祈衡晨噪瞿邱喻疗婴浦颜厉翔检霾昨络娄跤冀侦倦柠孩努茄冯霞钳弘淘裴鞠疫焊蒲聂畜嗽巫悦娱疲苹巩融邢寂卓舶冉栈阎桓骆峭龚研忆览辛骤仲柏验枣冶昌檬晏隧啡戎驶饥邹崔迹敖洁匙姨屠芽郁泳浴";
    private static final Set<Character> COMMON1_SET=new HashSet<>(),COMMON2_SET=new HashSet<>();
    static{for(char c:COMMON1.toCharArray())COMMON1_SET.add(c);
           for(char c:COMMON2.toCharArray())COMMON2_SET.add(c);}
    /** Character-frequency boost for single-char entries. */
    static double commonBoost(String word){
        if(word==null||word.length()!=1)return 0;
        char c=word.charAt(0);
        if(COMMON1_SET.contains(c))return 2.4;
        if(COMMON2_SET.contains(c))return 1.5;
        return -2.2; // not a common character: never ahead of common ones
    }
    private volatile Map<String,List<Entry>> byPy=Collections.emptyMap();
    private volatile Map<String,Entry> byWord=Collections.emptyMap();
    private volatile Set<String> syllables=Collections.emptySet();
    private volatile boolean ready=false;
    public boolean isReady(){return ready;}
    private final Map<String,Integer> userCount=new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Map<String,Double> bigram=Collections.emptyMap();
    private final Set<String> hotwords=Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    // v2: fuzzy pinyin toggles
    public boolean fuzzyZCS=true, fuzzyNL=false, fuzzyNasal=true, fuzzyFH=false;
    private Map<String,List<Entry>> byFuzzy=null; private String fuzzyKey="";
    private Map<String,List<Entry>> byInitials=null;
    private volatile List<String> englishWords=Collections.emptyList();
    public void loadEnglish(InputStream in)throws IOException{List<String> out=new ArrayList<>();BufferedReader r=new BufferedReader(new InputStreamReader(in,"UTF-8"));String l;while((l=r.readLine())!=null){l=l.trim();if(!l.isEmpty())out.add(l);}r.close();englishWords=out;}
    private String fuzzyNorm(String py){
        String t=py;
        if(fuzzyZCS)t=t.replace("zh","z").replace("ch","c").replace("sh","s");
        if(fuzzyNasal)t=t.replace("ing","in").replace("eng","en").replace("ang","an").replace("iang","ian").replace("uang","uan");
        if(fuzzyNL)t=t.replace('l','n');
        if(fuzzyFH)t=t.replace('f','h');
        return t;
    }
    private synchronized Map<String,List<Entry>> fuzzyIndex(){
        String key=fuzzyZCS+","+fuzzyNL+","+fuzzyNasal+","+fuzzyFH;
        if(byFuzzy!=null&&key.equals(fuzzyKey))return byFuzzy;
        fuzzyKey=key; byFuzzy=new HashMap<>();
        if(!(fuzzyZCS||fuzzyNL||fuzzyNasal||fuzzyFH))return byFuzzy;
        for(List<Entry> es:byPy.values())for(Entry e:es){
            String n=fuzzyNorm(e.py);
            if(!n.equals(e.py))byFuzzy.computeIfAbsent(n,k->new ArrayList<>()).add(e);
        }
        for(List<Entry> l:byFuzzy.values())l.sort((a,b)->Double.compare(b.score,a.score));
        return byFuzzy;
    }
    private synchronized Map<String,List<Entry>> initialsIndex(){
        if(byInitials!=null)return byInitials;
        byInitials=new HashMap<>();
        for(Entry e:byWord.values()){
            if(e.syl.length<2)continue;
            StringBuilder sb=new StringBuilder();
            for(String sy:e.syl)if(!sy.isEmpty())sb.append(sy.charAt(0));
            byInitials.computeIfAbsent(sb.toString(),k->new ArrayList<>()).add(e);
        }
        for(List<Entry> l:byInitials.values())l.sort((a,b)->Double.compare(b.score,a.score));
        return byInitials;
    }
    /** span lookup: exact entries, plus fuzzy entries (penalty handled by caller via marker list) */
    private final Set<Entry> fuzzyEntries=Collections.newSetFromMap(new IdentityHashMap<>());
    private List<Entry> spanEntries(String span,boolean[] fuzzyHit){
        List<Entry> exact=byPy.get(span);
        List<Entry> fz=fuzzyIndex().get(fuzzyNorm(span));
        fuzzyEntries.clear();
        if(fz==null||fz.isEmpty()){fuzzyHit[0]=false;return exact;}
        if(exact==null){fuzzyHit[0]=true;fuzzyEntries.addAll(fz);return fz;}
        fuzzyHit[0]=false;
        List<Entry> merged=new ArrayList<>(exact);
        for(Entry e:fz)if(!merged.contains(e)){merged.add(e);fuzzyEntries.add(e);}
        return merged;
    }
    // ---- code tables: Wubi86 + stroke input (basic usable) ----
    private volatile TreeMap<String,List<String>> wubiTable=null, strokeTable=null;
    private TreeMap<String,List<String>> loadCodeTable(InputStream gz)throws IOException{
        TreeMap<String,List<String>> m=new TreeMap<>();
        BufferedReader r=new BufferedReader(new InputStreamReader(new GZIPInputStream(gz),"UTF-8"));
        String line;
        while((line=r.readLine())!=null){
            String[] p=line.split("\t");if(p.length<2)continue;
            List<String> l=m.computeIfAbsent(p[1],k->new ArrayList<>());
            if(l.size()<40&&!l.contains(p[0]))l.add(p[0]);
        }
        r.close();return m;
    }
    public void loadWubi(InputStream gz)throws IOException{wubiTable=loadCodeTable(gz);}
    public void loadStroke(InputStream gz)throws IOException{strokeTable=loadCodeTable(gz);}
    /** Exact code first, then prefix completions (table order = frequency). */
    private List<String> codeCandidates(TreeMap<String,List<String>> table,String code,int limit){
        List<String> out=new ArrayList<>();
        if(table==null||code==null||code.isEmpty())return out;
        List<String> exact=table.get(code);
        if(exact!=null)out.addAll(exact);
        for(Map.Entry<String,List<String>> en:table.tailMap(code).entrySet()){
            if(!en.getKey().startsWith(code))break;
            if(en.getKey().equals(code))continue;
            for(String w:en.getValue()){if(!out.contains(w))out.add(w);if(out.size()>=limit)return out;}
        }
        return out.size()>limit?out.subList(0,limit):out;
    }
    public List<String> wubiCandidates(String code,int limit){return codeCandidates(wubiTable,code,limit);}
    public List<String> strokeCandidates(String code,int limit){return codeCandidates(strokeTable,code,limit);}
    /** English candidates: dictionary frequency order, re-ranked by
     *  personal learned frequency (local only, never uploaded).
     *  A word the user commits often rises: type part of it and it
     *  moves to the front of the association list. Words the user
     *  typed that are not in the dictionary are learned too and
     *  complete from their prefix once used. */
    public List<String> englishCandidates(String input,int limit){
        List<String> out=new ArrayList<>();
        if(input==null||input.isEmpty())return out;
        String in=input.toLowerCase(Locale.ROOT);
        List<Object[]> scored=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(int i=0;i<englishWords.size();i++){
            String w=englishWords.get(i);
            if(!w.startsWith(in))continue;
            double sc=-Math.log(i+1.0); // dictionary order = frequency
            if(w.equals(in))sc+=0.5;
            Integer u=userCount.get(w);
            if(u!=null)sc+=1.5+2.5*Math.log1p(u); // personal memory first
            scored.add(new Object[]{w,sc});seen.add(w);
        }
        for(Map.Entry<String,Integer> e:userCount.entrySet()){
            String w=e.getKey();
            if(seen.contains(w)||!w.startsWith(in))continue;
            if(!w.matches("[a-z][a-z']*"))continue; // learned English only
            double sc=-9.0+1.5+2.5*Math.log1p(e.getValue());
            if(w.equals(in))sc+=0.5;
            scored.add(new Object[]{w,sc});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){out.add((String)o[0]);if(out.size()>=limit)break;}
        return out;
    }
    /** Swipe decoding: word pinyin / english word as subsequence of swipe path, same first/last letter. */
    public List<String> swipeCandidates(String path,String prev,int limit){
        if(!ready)return new ArrayList<>();
        LinkedHashMap<String,Double> cand=new LinkedHashMap<>();
        if(path==null||path.length()<3)return new ArrayList<>();
        List<Object[]> scored=new ArrayList<>();
        for(List<Entry> es:byPy.values()){
            Entry e=es.get(0);
            if(e.py.length()>=3&&e.py.charAt(0)==path.charAt(0)&&e.py.charAt(e.py.length()-1)==path.charAt(path.length()-1)&&isSubseq(e.py,path))
                scored.add(new Object[]{e.word,score(e,prev)-0.35*Math.abs(path.length()-e.py.length())});
        }
        for(int i=0;i<englishWords.size();i++){
            String w=englishWords.get(i);
            if(w.length()>=3&&w.charAt(0)==path.charAt(0)&&w.charAt(w.length()-1)==path.charAt(path.length()-1)&&isSubseq(w,path))
                scored.add(new Object[]{w,-2.0-0.01*i-0.35*Math.abs(path.length()-w.length())});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){cand.putIfAbsent((String)o[0],(Double)o[1]);if(cand.size()>=limit)break;}
        return new ArrayList<>(cand.keySet());
    }
    private boolean isSubseq(String needle,String hay){
        int i=0,miss=0;
        for(int j=0;j<hay.length()&&i<needle.length();j++){
            if(hay.charAt(j)==needle.charAt(i))i++;
        }
        if(i==needle.length())return true;
        // allow one skipped letter in needle (e.g. double letter in hello)
        for(int skip=1;skip<needle.length()-1;skip++){
            String n2=needle.substring(0,skip)+needle.substring(skip+1);
            int k=0;for(int j=0;j<hay.length()&&k<n2.length();j++)if(hay.charAt(j)==n2.charAt(k))k++;
            if(k==n2.length())return true;
        }
        return false;
    }
    /** Pinyin typo correction variants: transposition, deletion, dedupe. */
    private List<String> corrections(String py){
        LinkedHashSet<String> out=new LinkedHashSet<>();
        for(int i=0;i+1<py.length();i++){char[] c=py.toCharArray();char t=c[i];c[i]=c[i+1];c[i+1]=t;out.add(new String(c));}
        for(int i=0;i<py.length();i++)out.add(py.substring(0,i)+py.substring(i+1));
        out.remove(py);return new ArrayList<>(out);
    }
    public void setHotwords(Collection<String> h){hotwords.clear();if(h!=null)hotwords.addAll(h);cache9Code=null;cache9Best=null;}
    private volatile Map<String,List<Object[]>> bigramNext=Collections.emptyMap();
    public void loadBigram(InputStream gz)throws IOException{
        Map<String,Double> m=new HashMap<>();
        Map<String,List<Object[]>> nxt=new HashMap<>();
        BufferedReader r=new BufferedReader(new InputStreamReader(new GZIPInputStream(gz),"UTF-8"));String l;
        while((l=r.readLine())!=null){String[] p=l.split("\t");if(p.length>=3){
            double v=Double.parseDouble(p[2]);
            m.put(p[0]+"\u0001"+p[1],v);
            nxt.computeIfAbsent(p[0],k->new ArrayList<>()).add(new Object[]{p[1],v});
        }}
        r.close();bigram=m;bigramNext=nxt;cache9Code=null;cache9Best=null;
    }
    // function-word context rules: prevChar -> boosted chars for a syllable
    private static final Map<String,String> CTX=new HashMap<>();
    static{
        // de/di/de handled in scoring via prev word class below
    }
    public void load(InputStream gz) throws IOException{
        Map<String,List<Entry>> py=new TreeMap<>();
        Map<String,Entry> word=new HashMap<>();
        Set<String> syl=new HashSet<>();
        BufferedReader r=new BufferedReader(new InputStreamReader(new GZIPInputStream(gz),"UTF-8"));
        String line;
        while((line=r.readLine())!=null){
            String[] p=line.split("\t"); if(p.length<3) continue;
            String[] sy=p[1].split(" ");
            Entry e=new Entry(p[0],sy,Double.parseDouble(p[2]));
            py.computeIfAbsent(e.py,k->new ArrayList<>()).add(e);
            word.putIfAbsent(e.word,e);
            for(String x:sy) syl.add(x);
        }
        r.close();
        addExtra(py,word,syl);
        for(List<Entry> l:py.values()) l.sort((a,b)->Double.compare(b.score+commonBoost(b.word),a.score+commonBoost(a.word)));
        // atomic publish: UI queries never see a half-built lexicon
        byPy=py; byWord=word; syllables=syl;
        synchronized(this){byFuzzy=null;byInitials=null;byCode=null;cache9Code=null;cache9Best=null;strokeCodeByChar=null;}
        ready=true;
    }

    /** Polyphonic single chars (lexicon carries one reading per word)
     *  and common spoken collocations the corpus lexicon misses or
     *  underweights (吃糖/买菜/唱歌/超市...). Without these the decoder
     *  picks same-sound strangers (池塘 for 吃糖, 买才 for 买菜) and
     *  common readings simply do not exist (长 chang, 行 hang).
     *  Format: word syllables score; existing entries are raised to
     *  at least the given score, never lowered. */
    private static final String[] EXTRA={
        "长 chang -8.6","行 hang -9.2","乐 yue -10.2","重 chong -9.8","还 huan -8.8",
        "都 du -8.2","为 wei -6.2","得 dei -7.4","着 zhao -9.4","发 fa -7.2",
        "少 shao -8.0","教 jiao -7.6","觉 jiao -9.6","空 kong -8.4","藏 zang -10.4",
        "薄 bo -11.2","系 ji -10.6","结 jie -9.0","散 san -9.2","盛 cheng -11.4",
        "省 xing -10.8","曾 zeng -9.6","参 shen -11.0","差 chai -10.6","差 ci -11.4",
        "朝 zhao -10.2","调 tiao -9.8","转 zhuan -8.6","量 liang -9.0","难 nan -7.8",
        "看 kan -6.4","好 hao -6.2","恶 wu -11.6","中 zhong -5.4","间 jian -7.8",
        "更 geng -6.8","便 pian -9.8","强 qiang -8.2","劲 jing -11.2","率 shuai -11.0",
        "泊 bo -11.8","迫 pai -11.6","亲 qing -11.2","切 qie -10.2","数 shu -9.0",
        "载 zai -10.4","折 she -11.4","铺 pu -10.2","啊 a -5.6","嗯 en -7.2","嗯 ng -8.4",
        "吃糖 chi tang -7.6","买菜 mai cai -7.6","唱歌 chang ge -7.2","超市 chao shi -7.8",
        "张三 zhang san -8.2","上网 shang wang -8.0","在家上网 zai jia shang wang -8.6",
        "来晚了 lai wan le -7.2","上车 shang che -7.2","长大 zhang da -7.2","很长 hen chang -7.6",
        "买个 mai ge -7.4","为什么啊 wei shen me a -7.2","晚上好 wan shang hao -7.4",
        "早上好 zao shang hao -7.4","我爱你 wo ai ni -6.8","我爱 wo ai -7.0","爱我 ai wo -7.6","很冷 hen leng -7.2",
        "去超市 qu chao shi -8.0","买手机 mai shou ji -8.0","打电话 da dian hua -7.4",
        "发微信 fa wei xin -8.0","看电视 kan dian shi -8.0","玩游戏 wan you xi -8.0",
        "打游戏 da you xi -7.8","点外卖 dian wai mai -8.2","叫外卖 jiao wai mai -8.2",
        "上班了 shang ban le -8.0","下班了 xia ban le -8.0","回家了 hui jia le -7.8",
        "吃饭了 chi fan le -7.8","睡觉了 shui jiao le -7.8","起床了 qi chuang le -8.0",
        "洗澡了 xi zao le -8.4","出门了 chu men le -8.2","到家了 dao jia le -8.0",
        "知道了 zhi dao le -7.2","没问题 mei wen ti -7.2","没关系 mei guan xi -7.2",
        "对不起 dui bu qi -7.2","谢谢你 xie xie ni -7.2","辛苦了 xin ku le -8.0",
        "太好了 tai hao le -7.6","真的吗 zhen de ma -7.8","怎么样 zen me yang -7.4",
        "多少钱 duo shao qian -7.4","在哪里 zai na li -7.6","怎么走 zen me zou -8.0",
        "我饿了 wo e le -8.0","我累了 wo lei le -8.0","我困了 wo kun le -8.2",
        "好想你 hao xiang ni -8.4","想你了 xiang ni le -8.2","喜欢你 xi huan ni -7.8",
        "明天见 ming tian jian -7.8","晚安 wan an -8.0","早安 zao an -8.2",
        "加油 jia you -8.0","集合 ji he -8.6","集合了 ji he le -8.2","谢谢了 xie xie le -8.2",
        "你好吗 ni hao ma -7.8","撤退 che tui -9.2","打团 da tuan -9.0",
        "佛 fo -9.0","嗯 eng -9.5","谁 shei -7.0",
        "早上 zao shang -7.0","晚上 wan shang -7.4",
        "今天晚上 jin tian wan shang -7.6","明天早上 ming tian zao shang -7.6",
        "开黑 kai hei -9.4","上分 shang fen -9.4","吃鸡 chi ji -9.2","王者 wang zhe -8.8",
        "原神 yuan shen -9.0","抖音 dou yin -8.6","微信 wei xin -7.8","支付宝 zhi fu bao -8.4",
        "快递 kuai di -8.4","外卖 wai mai -8.2","奶茶 nai cha -8.4","火锅 huo guo -8.6",
        "烧烤 shao kao -8.8","啤酒 pi jiu -8.8","咖啡 ka fei -8.6","可乐 ke le -8.8",
        "手机 shou ji -7.6","电脑 dian nao -8.2","耳机 er ji -8.8","充电器 chong dian qi -9.0",
        "下雨了 xia yu le -8.2","天晴了 tian qing le -8.6","降温了 jiang wen le -8.8",
        "热死了 re si le -8.8","冷死了 leng si le -8.8","饿死了 e si le -8.8",
        "累死了 lei si le -8.8","困死了 kun si le -9.0","忙死了 mang si le -9.0",
        // Everyday vocabulary the corpus lexicon underweights: in
        // 9-key same-code decoding these lost to corpus strangers
        // (校长->现象, 超市->表示, 拼音->琴心, 隐私->银器), so the
        // bubble showed the wrong syllables for ordinary sentences.
        "校长 xiao zhang -7.2","超市 chao shi -6.9","拼音 pin yin -7.6","隐私 yin si -7.8",
        "候选 hou xuan -8.2","排序 pai xu -8.4","整句 zheng ju -8.6","输入 shu ru -7.8",
        "输入法 shu ru fa -7.8","常用字 chang yong zi -8.4","错别字 cuo bie zi -8.6",
        "联想 lian xiang -8.4","左侧 zuo ce -8.8","长按 chang an -8.8","删除 shan chu -8.2",
        "早上 zao shang -6.9","跑步 pao bu -8.2","干活 gan huo -8.6","少年 shao nian -7.8",
        "朝阳 zhao yang -8.6","长安 chang an -8.4","江南 jiang nan -8.4","江苏 jiang su -8.2",
        "山西 shan xi -8.4","陕西 shan xi -8.4","贵州 gui zhou -8.6","福建 fu jian -8.6",
        "西藏 xi zang -8.6","小狗 xiao gou -8.6","洗澡 xi zao -8.4","外面 wai mian -7.4",
        "上车 shang che -8.4","学习 xue xi -4.9","保护 bao hu -6.0","重量 zhong liang -8.4",
        "人参 ren shen -9.0","窗户 chuang hu -8.2","朝向 chao xiang -9.0","长得 zhang de -6.2",
        "北京 bei jing -7.0","上海 shang hai -7.2","广州 guang zhou -7.8","深圳 shen zhen -7.8",
        "天津 tian jin -8.0","重庆 chong qing -8.0","成都 cheng du -8.0","武汉 wu han -8.2",
        "西安 xi an -8.0","南京 nan jing -8.0","杭州 hang zhou -8.0","苏州 su zhou -8.4",
        "河南 he nan -8.2","河北 he bei -8.2","山东 shan dong -8.2","广东 guang dong -8.0",
        "湖南 hu nan -8.2","湖北 hu bei -8.2","四川 si chuan -8.2","云南 yun nan -8.4",
        "辽宁 liao ning -8.6","吉林 ji lin -8.6","黑龙江 hei long jiang -8.6","新疆 xin jiang -8.4",
        "内蒙古 nei meng gu -8.8","海南 hai nan -8.4","安徽 an hui -8.6","江西 jiang xi -8.4",
        "浙江 zhe jiang -8.2","广西 guang xi -8.4","甘肃 gan su -8.8","青海 qing hai -8.6",
        "宁夏 ning xia -8.8","学校 xue xiao -7.4","老师 lao shi -7.2","学生 xue sheng -7.4",
        "同学 tong xue -7.6","朋友 peng you -7.2","公司 gong si -7.4","老板 lao ban -7.8",
        "同事 tong shi -7.8","工作 gong zuo -7.2","上班 shang ban -7.6","下班 xia ban -7.6",
        "开会 kai hui -7.8","医院 yi yuan -7.8","医生 yi sheng -7.8","药店 yao dian -8.6",
        "银行 yin hang -7.8","饭店 fan dian -8.2","酒店 jiu dian -8.0","机场 ji chang -8.2",
        "火车 huo che -8.0","汽车 qi che -7.8","地铁 di tie -8.0","公交 gong jiao -8.4",
        "出租车 chu zu che -8.4","手机 shou ji -7.4","电脑 dian nao -7.8","电视 dian shi -7.8",
        "冰箱 bing xiang -8.6","洗衣机 xi yi ji -8.8","空调 kong tiao -8.2","沙发 sha fa -8.6",
        "桌子 zhuo zi -8.4","椅子 yi zi -8.6","床上 chuang shang -8.4","厨房 chu fang -8.4",
        "厕所 ce suo -8.4","阳台 yang tai -8.6","客厅 ke ting -8.4","卧室 wo shi -8.6",
        "早饭 zao fan -8.2","午饭 wu fan -8.2","晚饭 wan fan -8.2","面条 mian tiao -8.4",
        "饺子 jiao zi -8.4","包子 bao zi -8.4","馒头 man tou -8.6","米饭 mi fan -8.2",
        "蔬菜 shu cai -8.4","水果 shui guo -8.2","苹果 ping guo -8.2","香蕉 xiang jiao -8.6",
        "西瓜 xi gua -8.6","葡萄 pu tao -8.8","草莓 cao mei -8.8","鸡蛋 ji dan -8.2",
        "牛奶 niu nai -8.2","面包 mian bao -8.2","蛋糕 dan gao -8.4","糖果 tang guo -8.8",
        "爸爸 ba ba -7.4","妈妈 ma ma -7.4","哥哥 ge ge -7.8","姐姐 jie jie -7.8",
        "弟弟 di di -7.8","妹妹 mei mei -7.8","爷爷 ye ye -8.0","奶奶 nai nai -8.0",
        "孩子 hai zi -7.2","女儿 nv er -8.0","儿子 er zi -8.0","老婆 lao po -7.8",
        "老公 lao gong -7.8","家人 jia ren -8.0","亲戚 qin qi -8.6","邻居 lin ju -8.6",
        "早上好 zao shang hao -7.2","晚上好 wan shang hao -7.2","中午 zhong wu -8.0",
        "下午 xia wu -7.8","上午 shang wu -7.8","夜里 ye li -8.6","半夜 ban ye -8.4",
        "周末 zhou mo -8.0","星期 xing qi -7.8","生日 sheng ri -7.8","节日 jie ri -8.4",
        "春节 chun jie -8.2","国庆 guo qing -8.4","放假 fang jia -8.0","休息 xiu xi -7.8",
        "睡觉 shui jiao -7.6","起床 qi chuang -8.0","洗脸 xi lian -8.6","刷牙 shua ya -8.8",
        "穿衣 chuan yi -8.8","走路 zou lu -8.2","跑步 pao bu -8.2","游泳 you yong -8.4",
        "打球 da qiu -8.6","钓鱼 diao yu -8.8","爬山 pa shan -8.8","旅游 lv you -8.2",
        "回家 hui jia -7.6","出门 chu men -8.0","进门 jin men -8.4","开门 kai men -8.2",
        "关门 guan men -8.2","开车 kai che -8.0","坐车 zuo che -8.2","骑车 qi che -8.4",
        "买东西 mai dong xi -8.0","卖东西 mai dong xi -8.4","花钱 hua qian -8.4","赚钱 zhuan qian -8.4",
        "便宜 pian yi -7.6","贵了 gui le -8.6","好吃 hao chi -7.6","好喝 hao he -8.4",
        "好看 hao kan -7.6","好听 hao ting -8.2","好玩 hao wan -8.2","舒服 shu fu -8.0",
        "难受 nan shou -8.4","头疼 tou teng -8.6","肚子 du zi -8.2","感冒 gan mao -8.4",
        "发烧 fa shao -8.6","咳嗽 ke sou -8.8","累了 lei le -8.4","饿了 e le -8.4",
        "困了 kun le -8.6","渴了 ke le -8.8","开心 kai xin -7.8","难过 nan guo -8.2",
        "生气 sheng qi -8.2","害怕 hai pa -8.2","担心 dan xin -8.0","放心 fang xin -8.0",
        "高兴 gao xing -7.8","快乐 kuai le -7.8","幸福 xing fu -8.2","平安 ping an -8.2",
        "健康 jian kang -8.0","安全 an quan -7.8","危险 wei xian -8.2","小心 xiao xin -7.8",
        "注意 zhu yi -7.6","记得 ji de -7.8","忘记 wang ji -8.0","知道 zhi dao -7.2",
        "明白 ming bai -7.8","懂了 dong le -8.4","学会 xue hui -8.2","教会 jiao hui -8.8",
        "说话 shuo hua -7.8","聊天 liao tian -8.0","打电话 da dian hua -7.4","发消息 fa xiao xi -8.2",
        "看书 kan shu -8.2","写字 xie zi -8.4","读书 du shu -8.2","听歌 ting ge -8.4",
        "唱歌 chang ge -7.4","跳舞 tiao wu -8.4","画画 hua hua -8.6","拍照 pai zhao -8.4",
        "录像 lu xiang -8.8","直播 zhi bo -8.4","游戏 you xi -7.8","电影 dian ying -7.8",
        "电视剧 dian shi ju -8.4","新闻 xin wen -8.0","天气 tian qi -7.6","下雨 xia yu -8.0",
        "下雪 xia xue -8.4","刮风 gua feng -8.6","晴天 qing tian -8.4","阴天 yin tian -8.6",
        "太阳 tai yang -7.8","月亮 yue liang -8.2","星星 xing xing -8.4","云彩 yun cai -8.8",
        "大海 da hai -8.4","河流 he liu -8.8","大山 da shan -8.6","森林 sen lin -8.6",
        "草原 cao yuan -8.6","沙漠 sha mo -8.8","城市 cheng shi -7.8","农村 nong cun -8.2",
        "村子 cun zi -8.6","镇上 zhen shang -8.8","县城 xian cheng -8.6","省会 sheng hui -8.8",
        "首都 shou du -8.2","祖国 zu guo -8.4","人民 ren min -7.8","国家 guo jia -7.6",
        "政府 zheng fu -7.8","警察 jing cha -8.2","军人 jun ren -8.6","农民 nong min -8.4",
        "工人 gong ren -8.2","商人 shang ren -8.6","司机 si ji -8.4","厨师 chu shi -8.8",
        "护士 hu shi -8.6","记者 ji zhe -8.4","演员 yan yuan -8.4","歌手 ge shou -8.6",
        "明天 ming tian -7.2","今天 jin tian -7.0","昨天 zuo tian -7.6","现在 xian zai -7.4",
        "刚才 gang cai -8.0","马上 ma shang -7.8","已经 yi jing -7.4","正在 zheng zai -7.8",
        "还是 hai shi -7.4","或者 huo zhe -7.8","因为 yin wei -7.6","所以 suo yi -7.6",
        "但是 dan shi -7.4","如果 ru guo -7.6","虽然 sui ran -8.0","然后 ran hou -7.6",
        "接着 jie zhe -8.4","最后 zui hou -7.8","首先 shou xian -8.2","其实 qi shi -7.8",
        "真的 zhen de -7.6","觉得 jue de -7.6","希望 xi wang -7.8","应该 ying gai -7.6",
        "可以 ke yi -7.2","需要 xu yao -7.6","想要 xiang yao -8.0","打算 da suan -8.2",
        "准备 zhun bei -7.8","开始 kai shi -7.6","结束 jie shu -8.0","继续 ji xu -8.0",
        "停止 ting zhi -8.4","完成 wan cheng -8.0","成功 cheng gong -8.0","失败 shi bai -8.4",
        "问题 wen ti -7.4","办法 ban fa -8.0","方法 fang fa -8.0","事情 shi qing -7.6",
        "东西 dong xi -7.6","地方 di fang -7.8","时间 shi jian -7.4","时候 shi hou -7.6",
        "机会 ji hui -8.0","关系 guan xi -7.8","情况 qing kuang -7.8","原因 yuan yin -8.0",
        "结果 jie guo -7.8","影响 ying xiang -8.0","变化 bian hua -8.2","发展 fa zhan -7.8",
        "社会 she hui -7.8","经济 jing ji -7.8","文化 wen hua -8.0","历史 li shi -8.0",
        "未来 wei lai -8.0","世界 shi jie -7.8","生活 sheng huo -7.6","重复 chong fu -8.2",
        "充电器 chong dian qi -8.4","怎么样 zen me yang -7.2","贵州 gui zhou -8.2",
        "我们 wo men -6.8","你们 ni men -7.2","他们 ta men -7.0","她们 ta men -7.6",
        "自己 zi ji -7.4","大家 da jia -7.4","别人 bie ren -7.8","有人 you ren -7.8",
        "没人 mei ren -8.2","什么 shen me -7.0","怎么 zen me -7.2","为什么 wei shen me -7.2",
        "哪里 na li -7.6","哪个 na ge -7.8","谁的 shui de -8.4","多少 duo shao -7.4",
        "几个 ji ge -7.8","很多 hen duo -7.4","很少 hen shao -8.2","一点 yi dian -7.6",
        "一些 yi xie -7.6","全部 quan bu -7.8","所有 suo you -7.6","每个 mei ge -7.8",
        "任何 ren he -8.2","其他 qi ta -7.8","另外 ling wai -8.2","特别 te bie -7.8",
        "非常 fei chang -7.6","十分 shi fen -8.2","相当 xiang dang -8.2","比较 bi jiao -7.8",
        "更加 geng jia -8.2","越来越 yue lai yue -8.0","差不多 cha bu duo -7.8","几乎 ji hu -8.2",
        "乌龟 wu gui -8.8","小猫 xiao mao -8.6","小鸟 xiao niao -8.6","金鱼 jin yu -8.8",
        "兔子 tu zi -8.8","老虎 lao hu -8.6","狮子 shi zi -8.8","大象 da xiang -8.8",
        "熊猫 xiong mao -8.6","猴子 hou zi -8.8","马儿 ma er -9.0","牛儿 niu er -9.0",
        "爸爸 ba ba -6.6","妈妈 ma ma -6.6","哥哥 ge ge -7.0","姐姐 jie jie -7.0",
        "弟弟 di di -7.0","妹妹 mei mei -7.0","爷爷 ye ye -7.4","奶奶 nai nai -7.4",
        "啊 a -4.6","呀 ya -5.2","呢 ne -5.0","吧 ba -5.0","吗 ma -5.0","啦 la -5.6",
        "很 hen -5.2","爱你 ai ni -4.8","旅游 lv you -7.4","孩子 hai zi -6.6",
        "很好 hen hao -5.8","很饿 hen e -5.0","很冷 hen leng -6.2","很热 hen re -6.2",
        "很忙 hen mang -6.2","很累 hen lei -6.2","很困 hen kun -6.4","很开心 hen kai xin -6.4",
        "很高兴 hen gao xing -6.4","很舒服 hen shu fu -6.6","很漂亮 hen piao liang -6.6",
        "小狗 xiao gou -7.0","小猫 xiao mao -7.0","小红 xiao hong -7.6","小明 xiao ming -7.4",
        "小张 xiao zhang -7.6","小王 xiao wang -7.6","西湖 xi hu -6.8","想你 xiang ni -6.4","爱你吗 ai ni ma -6.0","想你吗 xiang ni ma -6.2","想你啊 xiang ni a -6.4","学习啊 xue xi a -6.6","学习 xue xi -4.6","游戏 you xi -7.2",
    };
    private void addExtra(Map<String,List<Entry>> py,Map<String,Entry> word,Set<String> syl){
        for(String row:EXTRA){
            String[] p=row.split(" ");
            double sc=Double.parseDouble(p[p.length-1]);
            String[] sy=Arrays.copyOfRange(p,1,p.length-1);
            String key=String.join("",sy);
            List<Entry> es=py.computeIfAbsent(key,k->new ArrayList<>());
            Entry found=null;
            for(Entry e:es)if(e.word.equals(p[0])){found=e;break;}
            if(found!=null){if(sc>found.score)found.score=sc;}
            else{
                Entry e=new Entry(p[0],sy,sc);
                es.add(e);
                // byWord keeps the strongest entry per word
                Entry cur=word.get(p[0]);
                if(cur==null||sc>cur.score)word.put(p[0],e);
            }
            for(String x:sy)syl.add(x);
        }
    }
    public int size(){return byWord.size();}
    /** Toneless pinyin of a known word/character, or null. Used to
     *  re-open candidates for an already-committed segment that was
     *  picked from association/handwriting (no typed code recorded). */
    public String pinyinOf(String word){
        if(word==null||word.isEmpty())return null;
        Entry e=byWord.get(word);
        return e==null?null:e.py;
    }
    public void setUserCount(Map<String,Integer> m){userCount.clear();userCount.putAll(m);cache9Code=null;cache9Best=null;}
    public void learn(String w){userCount.merge(w,1,Integer::sum);cache9Code=null;cache9Best=null;}
    public Map<String,Integer> userCounts(){return new HashMap<>(userCount);}

    private double score(Entry e,String prev){
        double s=e.score+commonBoost(e.word);
        Integer u=userCount.get(e.word);
        if(u!=null) s+=1.5+Math.min(6.0,1.8*Math.log1p(u)); // personal memory = top priority
        if(hotwords.contains(e.word)) s+=0.4; // online hotwords: capped, never override user habit
        if(prev!=null&&!prev.isEmpty()){
            // bigram: prev tail + this word forms a known longer word => strong collocation
            for(int k=Math.min(3,prev.length());k>=1;k--){
                String combo=prev.substring(prev.length()-k)+e.word;
                Entry c=byWord.get(combo);
                if(c!=null){ s+=2.0+0.3*k; break; }
            }
            // strongest bigram over all prev-tail lengths, capped: the
            // raw 0.7*log1p(count) weight (up to ~5.5) swamped unigram
            // frequency and flipped common words to corpus strangers
            double bestBg=0;
            for(int k=Math.min(4,prev.length());k>=1;k--){
                Double bg=bigram.get(prev.substring(prev.length()-k)+"\u0001"+e.word);
                if(bg!=null&&bg>bestBg)bestBg=bg;
            }
            s+=Math.min(3.2,bestBg);
            s+=contextRule(prev,e.word);
        }
        // prefer longer words slightly (fewer segments = more coherent)
        s+=1.3*(e.word.length()-1);
        return s;
    }
    private double contextRule(String prev,String w){
        char last=prev.charAt(prev.length()-1);
        // 的/地/得
        if(w.equals("的")){ if("我你他她它这那谁好大小新旧".indexOf(last)>=0) return 1.6; }
        if(w.equals("地")){ if("慢慢快好好轻轻悄悄渐渐".indexOf(last)>=0) return 1.8; }
        if(w.equals("得")){ if("跑走说做看听写打吃喝玩累忙".indexOf(last)>=0) return 1.8; }
        // 在/再
        if(w.equals("再")){ if("不没别要想会能请".indexOf(last)>=0) return 1.6; }
        if(w.equals("在")){ if("正现存放坐站躺".indexOf(last)>=0) return 1.2; }
        // 他/她/它 after verbs of saying etc. keep neutral; 她 boosted after 女/姐/妹/妈/姑娘
        if(w.equals("她")&&"女姐妹妈婆姨".indexOf(last)>=0) return 2.0;
        if(w.equals("它")&&"猫狗鸟鱼车书手机电脑".indexOf(last)>=0) return 1.5;
        // sentence-final particles after question words
        if(w.equals("啊")&&"么呢吧呀谁哪".indexOf(last)>=0) return 3.4;
        if(w.equals("吗")&&"么".indexOf(last)>=0) return -1.5;
        if(w.equals("呢")&&"么".indexOf(last)>=0) return 1.2;
        // common verb-object endings
        if(w.equals("菜")&&last=='买') return 2.0;
        if(w.equals("糖")&&last=='吃') return 2.0;
        if(w.equals("歌")&&last=='唱') return 2.0;
        if(w.equals("车")&&"上开坐骑".indexOf(last)>=0) return 1.8;
        if(w.equals("饭")&&"吃做".indexOf(last)>=0) return 1.6;
        if(w.equals("觉")&&last=='睡') return 2.0;
        if(w.equals("门")&&"开关出进".indexOf(last)>=0) return 1.4;
        // sentence-final particles must not be absorbed into the
        // previous syllable (xue'xi'a displayed xue'xia, hen'e as
        // he'ne): a particle after real context is the natural reading
        if(w.length()==1&&"啊呀呢吧啦嘛".indexOf(w.charAt(0))>=0&&prev.length()>=2) return 2.6;
        if(w.equals("饿")&&"很太好".indexOf(last)>=0) return 3.0;
        return 0;
    }
    /** Viterbi best sentence for full pinyin string. Returns list of words. */
    public List<String> decodeBest(String py,String prev){
        List<String> out=new ArrayList<>();
        for(Entry e:decodeBestEntries(py,prev))out.add(e.word);
        return out;
    }
    /** Manual separator boundaries in the separator-stripped string. */
    private static Set<Integer> separatorBoundaries(String s){
        Set<Integer> out=new HashSet<>();int off=0;
        for(char c:s.toCharArray()){if(c=='\'')out.add(off);else off++;}
        return out;
    }
    /** Entry placed at offset i respects forced syllable boundaries:
     *  a word may cross a separator only where its own syllable
     *  boundary aligns (西安 xi'an crosses, 先 xian does not). */
    private static boolean entryAligns(Entry e,int i,Set<Integer> bounds){
        if(bounds.isEmpty())return true;
        Set<Integer> sylBounds=new HashSet<>();int off=0;
        for(int k=0;k<e.syl.length-1;k++){off+=e.syl[k].length();sylBounds.add(off);}
        for(int b:bounds)
            if(b>i&&b<i+e.py.length()&&!sylBounds.contains(b-i))return false;
        return true;
    }
    public List<Entry> decodeBestEntries(String py,String prev){
        if(!ready||py==null||py.isEmpty())return Collections.emptyList();
        // Word-lattice Viterbi: segmentation and word choice in ONE
        // DP over all paths (no greedy, full backtracking via dp[]).
        // Manual separator ' forces a syllable boundary in the lattice.
        Set<Integer> bounds=separatorBoundaries(py);
        if(!bounds.isEmpty())py=py.replace("'","");
        int n=py.length();
        double[] dp=new double[n+1]; Arrays.fill(dp,-1e18); dp[0]=0;
        int[] back=new int[n+1]; Entry[] bw=new Entry[n+1]; String[] ctx=new String[n+1]; ctx[0]=prev==null?"":prev;
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17) continue;
            String curPrev = ctx[i];
            for(int j=i+1;j<=Math.min(n,i+24);j++){
                boolean[] fh=new boolean[1];
                List<Entry> es=spanEntries(py.substring(i,j),fh);
                if(es==null) continue;
                int lim=Math.min(es.size(),24);
                for(int t=0;t<lim;t++){
                    Entry e=es.get(t);
                    if(!entryAligns(e,i,bounds))continue;
                    // Strong segment penalty (was -0.95): inside a
                    // sentence a word/long syllable must not be carved
                    // into common single characters (ping'an displayed
                    // pin'gan, wan'an as wa'nan) just because the pieces
                    // are frequent. Fuzzy must never beat exact.
                    double sc=dp[i]+score(e,curPrev)-4.2-0.25*e.syl.length-(e.py.length()==1?2.6:0)-(fuzzyEntries.contains(e)?3.2:0); // single-letter syllable heavily penalised
                    if(sc>dp[j]){dp[j]=sc;back[j]=i;bw[j]=e;ctx[j]=(ctx[i]==null?"":ctx[i])+e.word;}
                }
            }
        }
        if(dp[n]<=-1e17) return Collections.emptyList();
        LinkedList<Entry> out=new LinkedList<>();
        for(int j=n;j>0;j=back[j]) out.addFirst(bw[j]);
        return out;
    }

    /** Candidate tiers (screenshot order): whole sentence first, then
     *  the front half of the sentence, then the first three / two /
     *  one syllables as words, then all first-word alternatives.
     *  Prefix candidates consume only their syllables; the rest of
     *  the composing string stays for the next pick. */
    private void addPrefixTiers(LinkedHashMap<String,Cand> cand,String input,String prev,
                                boolean nine,Map<Integer,String> forced,String[] syls){
        addPrefixTiers(cand,input,prev,nine,forced,syls,null);
    }
    private void addPrefixTiers(LinkedHashMap<String,Cand> cand,String input,String prev,
                                boolean nine,Map<Integer,String> forced,String[] syls,
                                List<Entry> whole){
        if(syls==null||syls.length<3)return;
        int sum=0;for(String sy:syls)sum+=sy.length();
        if(sum!=input.length())return;
        int n=syls.length;
        TreeSet<Integer> ks=new TreeSet<>(Collections.reverseOrder());
        ks.add((n+1)/2);ks.add(3);ks.add(2);ks.add(1);
        for(int k:ks){
            if(k<1||k>=n)continue;
            int len=0;for(int i=0;i<k;i++)len+=syls[i].length();
            // tier text = first k syllables of the WHOLE-sentence
            // candidate (consistent with what the user sees first;
            // decoding the prefix alone flips 9-key readings,
            // ni'dao -> mi'dao). Fall back to prefix decode only
            // when there is no whole-sentence decode.
            if(whole!=null&&!whole.isEmpty()){
                StringBuilder sb=new StringBuilder();int need=k;boolean ok=true;
                for(Entry e:whole){
                    if(need<=0)break;
                    if(e.word.length()!=e.syl.length){ok=false;break;}
                    int take=Math.min(need,e.syl.length);
                    sb.append(e.word.substring(0,take));need-=take;
                }
                if(ok&&need==0&&sb.length()>0){
                    cand.putIfAbsent(sb.toString(),new Cand(sb.toString(),len));
                    continue;
                }
            }
            String pre=input.substring(0,len);
            List<Entry> dec;
            if(nine){
                Map<Integer,String> f=null;
                if(forced!=null){f=new TreeMap<>();
                    for(Map.Entry<Integer,String> e:forced.entrySet())
                        if(e.getKey()<len)f.put(e.getKey(),e.getValue());}
                dec=decodeBest9(pre,prev,f);
            }else dec=decodeBestEntries(pre,prev);
            if(dec.isEmpty())continue;
            StringBuilder sb=new StringBuilder();int covered=0;
            for(Entry e:dec){sb.append(e.word);for(String sy:e.syl)covered+=sy.length();}
            if(covered!=len||sb.length()==0)continue;
            cand.putIfAbsent(sb.toString(),new Cand(sb.toString(),len));
        }
    }
    private static String[] sylsOf(List<Entry> entries){
        List<String> out=new ArrayList<>();
        for(Entry e:entries)out.addAll(Arrays.asList(e.syl));
        return out.toArray(new String[0]);
    }
    /** Candidate list: whole sentence, front half, first words, then alternatives. */
    public List<String> candidates(String py,String prev,int limit){
        List<String> out=new ArrayList<>();
        for(Cand c:candidatesC(py,prev,limit))out.add(c.text);
        return out;
    }
    public List<Cand> candidatesC(String py,String prev,int limit){
        if(!ready||py==null||py.isEmpty())return new ArrayList<>();
        if(py.indexOf('\'')>=0){
            // forced-boundary input: whole-sentence candidate from
            // chunk decodes first, then first-chunk candidates
            // (consumed includes the separator when chunk is done)
            LinkedHashMap<String,Cand> out=new LinkedHashMap<>();
            List<Entry> best=decodeBestEntries(py,prev);
            if(!best.isEmpty()){
                StringBuilder sb=new StringBuilder();
                for(Entry e:best)sb.append(e.word);
                out.put(sb.toString(),new Cand(sb.toString(),py.length()));
            }
            int sep=py.indexOf('\'');
            String first=py.substring(0,sep);
            if(!first.isEmpty())
                for(Cand c:candidatesC(first,prev,limit)){
                    int consumed=c.consumed>=first.length()?sep+1:c.consumed;
                    out.putIfAbsent(c.text,new Cand(c.text,consumed));
                    if(out.size()>=limit)break;
                }
            return new ArrayList<>(out.values());
        }
        LinkedHashMap<String,Cand> cand=new LinkedHashMap<>();
        List<Entry> bestE=decodeBestEntries(py,prev);
        List<String> best=new ArrayList<>();
        for(Entry e:bestE)best.add(e.word);
        if(!best.isEmpty()) cand.put(String.join("",best),new Cand(String.join("",best),py.length()));
        else if(py.length()>2){
            // whole-sentence fallback: decode the longest prefix and
            // complete the incomplete tail, so the first candidate is
            // the whole sentence (space commits it all) instead of a
            // one/two-character first word. If the tail cannot be
            // completed, the decoded head is the first candidate and
            // only the tail stays composing.
            for(int cut=py.length()-1;cut>=1;cut--){
                List<String> pre=decodeBest(py.substring(0,cut),prev);
                if(pre.isEmpty())continue;
                String head=String.join("",pre), tail=py.substring(cut);
                Entry comp=null; double compScore=-1e18; int scanned=0;
                if(byPy instanceof TreeMap){
                    for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byPy).tailMap(tail).entrySet()){
                        if(!en.getKey().startsWith(tail))break;
                        Entry e=en.getValue().get(0);
                        double sc=score(e,(prev==null?"":prev)+head);
                        if(sc>compScore){compScore=sc;comp=e;}
                        if(++scanned>300)break;
                    }
                }
                if(comp!=null)cand.put(head+comp.word,new Cand(head+comp.word,py.length()));
                else cand.put(head,new Cand(head,cut));
                break;
            }
        }
        // tiers: front half, then first 3/2/1 syllables (screenshot order)
        addPrefixTiers(cand,py,prev,false,null,
            bestE.isEmpty()?segmentDisplay(py).split("'"):sylsOf(bestE),bestE);
        // first-word candidates (exact span prefixes that are valid words)
        List<Object[]> scored=new ArrayList<>();
        for(int j=1;j<=Math.min(py.length(),24);j++){
            List<Entry> es=byPy.get(py.substring(0,j));
            if(es==null) continue;
            boolean full=(j==py.length());
            for(int t=0;t<Math.min(es.size(),full?80:8);t++){
                Entry e=es.get(t);
                // A shorter span is a DIFFERENT syllable: when the whole
                // input is one complete syllable (jin), ji-syllable
                // characters must not bury jin characters. In a
                // multi-syllable sentence first-word candidates stay
                // available with a mild penalty.
                double partPen=full?0:(LEGAL.contains(py)?-7.0-0.5*(py.length()-j):-1.5-0.1*(py.length()-j));
                double s=score(e,prev)-0.4*(e.word.length()-1)+partPen;
                scored.add(new Object[]{e.word,s,j});
            }
        }
        // prefix (incomplete syllable) matches: words whose py starts with input.
        // When the input already IS a complete syllable, completions
        // (de->deng 等/灯, ma->mai 买不到, chen->cheng 城市) must not
        // bury the exact-reading common characters: heavy demotion.
        // While still typing an incomplete syllable they stay useful.
        double prefixPenalty=LEGAL.contains(py)?11.0:5.0;
        if(py.length()>=2&&byPy instanceof TreeMap){
            int added=0;
            for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byPy).tailMap(py).entrySet()){
                if(!en.getKey().startsWith(py))break;
                if(en.getKey().length()>py.length()){
                    Entry e=en.getValue().get(0);
                    scored.add(new Object[]{e.word,score(e,prev)-prefixPenalty,py.length()}); // prefix completions after exact readings
                    if(++added>400) break;
                }
            }
        }
        // jianpin / initials (e.g. zwx -> words with initials z,w,x).
        // Never when the input is already a complete syllable:
        // ba must give 把/吧/八/爸, not initials matches 不爱/变暗.
        if(py.length()>=2&&!LEGAL.contains(py)){
            List<Entry> ini=initialsIndex().get(py);
            if(ini!=null)for(int t=0;t<Math.min(ini.size(),10);t++){Entry e=ini.get(t);scored.add(new Object[]{e.word,score(e,prev)-3.6,py.length()});} // jianpin below full pinyin
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){
            cand.putIfAbsent((String)o[0],new Cand((String)o[0],(Integer)o[2]));
            if(cand.size()>=limit) break;
        }
        // typo correction: ONLY when the exact pinyin does not decode
        // at all. Running it always inserted deletion variants (zhang
        // -> hang 杭) as candidate #2 and buried the common readings.
        if(py.length()>=3&&best.isEmpty()){
            for(String v:corrections(py)){
                List<String> cb=decodeBest(v,prev);
                if(!cb.isEmpty()){
                    String joined=String.join("",cb);
                    cand.putIfAbsent(joined,new Cand(joined,py.length()));
                    break;
                }
            }
        }
        // english mixed input: exact/prefix english words after Chinese candidates
        for(String w:englishCandidates(py,4))cand.putIfAbsent(w,new Cand(w,py.length()));
        List<Cand> out=new ArrayList<>(cand.values());
        return out.size()>limit+4?out.subList(0,limit+4):out;
    }
    /** 9-key: digit code -> candidates. Code from pinyin letters mapping. */
    public static String digitCode(String py){
        StringBuilder sb=new StringBuilder();
        for(char c:py.toCharArray()){
            if(c=='\'')sb.append('\'');
            else if(c>='a'&&c<='c')sb.append('2'); else if(c<='f')sb.append('3');
            else if(c<='i')sb.append('4'); else if(c<='l')sb.append('5');
            else if(c<='o')sb.append('6'); else if(c<='s')sb.append('7');
            else if(c<='v')sb.append('8'); else sb.append('9');
        }
        return sb.toString();
    }
    private Map<String,List<Entry>> byCode;
    private synchronized void ensureByCode(){
        if(byCode!=null)return;
        byCode=new TreeMap<>();
        for(List<Entry> es:byPy.values()) for(Entry e:es)
            byCode.computeIfAbsent(digitCode(e.py),k->new ArrayList<>()).add(e);
        for(List<Entry> l:byCode.values()) l.sort((a,b)->Double.compare(b.score+commonBoost(b.word),a.score+commonBoost(a.word)));
    }
    /** 9-key sentence decoding: Viterbi over digit-code segments, so a long
     *  continuous code (whole sentence typed without picking words) still
     *  yields candidates instead of an empty bar. Returns best entries. */
    private String cache9Code=null,cache9Prev=null; private List<Entry> cache9Best=null;
    private double cache9Score=-1e18,lastDecode9Score=-1e18;
    public List<Entry> decodeBest9(String code,String prev){return decodeBest9(code,prev,null);}
    /** Forced syllables (start index in digit code -> syllable the user
     *  explicitly tapped in the left column). Without this, picking a
     *  same-code option (da->fa, both digit code 32) changed nothing:
     *  the digit string was identical, so decoding kept picking the
     *  original syllable and the tap looked dead (v2.3.1 field bug).
     *  A forced span must decode as exactly that syllable; no word may
     *  cross its boundaries. */
    public synchronized List<Entry> decodeBest9(String code,String prev,Map<Integer,String> forced){
        if(!ready||code==null||code.isEmpty())return Collections.emptyList();
        Set<Integer> bounds=separatorBoundaries(code);
        if(!bounds.isEmpty()){code=code.replace("'","");forced=null;}
        boolean hasForced=forced!=null&&!forced.isEmpty();
        boolean noCache=hasForced||!bounds.isEmpty();
        if(!noCache&&code.equals(cache9Code)&&(prev==null?"":prev).equals(cache9Prev)&&cache9Best!=null){lastDecode9Score=cache9Score;return cache9Best;}
        ensureByCode();
        int n=code.length();
        // A code that IS one whole legal syllable (94264=zhang/xiang,
        // 6464=ming, 748264=shuang) must decode as ONE syllable, never
        // split into other syllables (xia'ni, ni'ni, qi'ta'ni): the
        // split pieces are common characters whose summed scores beat
        // the single syllable at any sane segment penalty, so this is
        // a hard constraint, not a weight. Split-phrase readings stay
        // available lower in the candidate list. Forced spans that
        // only cover part of the code disable the constraint.
        boolean singleSylCode=bounds.isEmpty()&&LEGAL_CODES.contains(code)
            &&(!hasForced||(forced.size()==1&&forced.containsKey(0)
                            &&forced.get(0).length()==n));
        double[] dp=new double[n+1]; Arrays.fill(dp,-1e18); dp[0]=0;
        int[] back=new int[n+1]; Entry[] bw=new Entry[n+1]; String[] ctx=new String[n+1];
        ctx[0]=prev==null?"":prev;
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17) continue;
            for(int j=i+1;j<=Math.min(n,i+24);j++){
                if(singleSylCode&&!(i==0&&j==n))continue;
                if(hasForced&&!forcedSpanOk(forced,i,j))continue;
                List<Entry> es=byCode.get(code.substring(i,j));
                if(es==null) continue;
                String forcedSyl=hasForced?forced.get(i):null;
                int lim=forcedSyl!=null?es.size():Math.min(es.size(),24);
                for(int t=0;t<lim;t++){
                    Entry e=es.get(t);
                    if(!entryAligns(e,i,bounds))continue;
                    if(singleSylCode&&e.syl.length!=1)continue;
                    if(forcedSyl!=null&&!(e.syl.length==1&&e.syl[0].equals(forcedSyl)))continue;
                    // Strong segment + per-syllable penalty: inside a
                    // sentence a long syllable/word (zhang, shuang)
                    // must not be carved into common-char pieces
                    // (xia'ni) just because the pieces are frequent.
                    double sc=dp[i]+score(e,ctx[i])-13.0-1.0*e.syl.length-(e.py.length()==1?2.6:0);
                    if(sc>dp[j]){dp[j]=sc;back[j]=i;bw[j]=e;ctx[j]=ctx[i]+e.word;}
                }
            }
        }
        lastDecode9Score=dp[n];
        if(dp[n]<=-1e17){
            if(!noCache){cache9Code=code;cache9Prev=prev==null?"":prev;cache9Best=Collections.emptyList();cache9Score=dp[n];}
            return Collections.emptyList();
        }
        LinkedList<Entry> out=new LinkedList<>();
        for(int j=n;j>0;j=back[j]) out.addFirst(bw[j]);
        if(!noCache){cache9Code=code;cache9Prev=prev==null?"":prev;cache9Best=out;cache9Score=dp[n];}
        return out;
    }
    /** Transition i->j must not cross a forced syllable span, and a
     *  transition starting at a forced span must cover exactly it. */
    private static boolean forcedSpanOk(Map<Integer,String> forced,int i,int j){
        for(Map.Entry<Integer,String> en:forced.entrySet()){
            int s=en.getKey(),e=s+en.getValue().length();
            if(i==s){if(j!=e)return false;}
            else if(i<s&&j>s)return false;
            else if(i>s&&i<e)return false;
        }
        return true;
    }
    /** Does entry e placed at code offset 0 respect forced spans inside
     *  the consumed range [0,consumed)? Spans starting at/after the
     *  consumed range stay composing and are fine. */
    private static boolean entryRespectsForced(Entry e,int consumed,Map<Integer,String> forced){
        if(forced==null||forced.isEmpty())return true;
        for(Map.Entry<Integer,String> en:forced.entrySet()){
            int s=en.getKey(),end=s+en.getValue().length();
            if(s>=consumed)continue;
            if(end>consumed)return false;
            int off=0;boolean ok=false;
            for(String sy:e.syl){if(off==s&&sy.equals(en.getValue())){ok=true;break;}off+=sy.length();}
            if(!ok)return false;
        }
        return true;
    }
    public static class NineResult{public String py="";public List<String> cands=new ArrayList<>();}
    /** One decode for both composing pinyin display and candidates.
     *  Previously bestPy9 + candidates9 each ran the full Viterbi decode
     *  (plus prefix scans), doubling per-keystroke cost on the phone. */
    public NineResult candidates9Full(String code,String prev,int limit){
        NineResult r=new NineResult();
        r.cands=candidates9(code,prev,limit);
        r.py=bestPy9(code,prev);
        return r;
    }
    public List<String> candidates9(String code,String prev,int limit){
        List<String> out=new ArrayList<>();
        for(Cand c:candidates9C(code,prev,limit))out.add(c.text);
        return out;
    }
    public List<Cand> candidates9C(String code,String prev,int limit){
        return candidates9C(code,prev,limit,null);
    }
    public List<Cand> candidates9C(String code,String prev,int limit,Map<Integer,String> forced){
        if(!ready||code==null||code.isEmpty())return new ArrayList<>();
        if(code.indexOf('\'')>=0){
            LinkedHashMap<String,Cand> out=new LinkedHashMap<>();
            StringBuilder whole=new StringBuilder();
            List<Entry> part=decodeBest9(code,prev,null);
            boolean ok=!part.isEmpty();
            for(Entry e:part)whole.append(e.word);
            if(ok&&whole.length()>0)
                out.put(whole.toString(),new Cand(whole.toString(),code.length()));
            int sep=code.indexOf('\'');
            String first=code.substring(0,sep);
            if(!first.isEmpty())
                for(Cand c:candidates9C(first,prev,limit,null)){
                    int consumed=c.consumed>=first.length()?sep+1:c.consumed;
                    out.putIfAbsent(c.text,new Cand(c.text,consumed));
                    if(out.size()>=limit)break;
                }
            return new ArrayList<>(out.values());
        }
        ensureByCode();
        LinkedHashMap<String,Cand> cand=new LinkedHashMap<>();
        // best whole-sentence decode first (long continuous 9-key input)
        List<Entry> best=decodeBest9(code,prev,forced);
        if(!best.isEmpty()){
            StringBuilder sb=new StringBuilder();
            for(Entry e:best)sb.append(e.word);
            cand.put(sb.toString(),new Cand(sb.toString(),code.length()));
        }else if(code.length()>2){
            // incomplete tail: decode longest prefix + association for the tail
            for(int cut=code.length()-1;cut>=1;cut--){
                List<Entry> pre=decodeBest9(code.substring(0,cut),prev,forced);
                if(pre.isEmpty())continue;
                StringBuilder sb=new StringBuilder();
                for(Entry e:pre)sb.append(e.word);
                String tail=code.substring(cut);
                List<Object[]> assoc=new ArrayList<>();
                for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byCode).tailMap(tail).entrySet()){
                    if(!en.getKey().startsWith(tail))break;
                    if(en.getKey().length()>tail.length()){
                        Entry e=en.getValue().get(0);
                        assoc.add(new Object[]{e.word,score(e,prev+sb)});
                        if(assoc.size()>300)break;
                    }
                }
                assoc.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
                for(Object[] o:assoc){String t=sb.toString()+o[0];cand.putIfAbsent(t,new Cand(t,code.length()));if(cand.size()>=8)break;}
                // prefix-only decode: consumes just the decoded prefix,
                // the undecodable tail stays composing (never discarded)
                if(cand.isEmpty())cand.put(sb.toString(),new Cand(sb.toString(),cut));
                break;
            }
        }
        // tiers: front half, then first 3/2/1 syllables (screenshot order)
        addPrefixTiers(cand,code,prev,true,forced,
            best.isEmpty()?bestPy9(code,prev,forced).replaceAll("[0-9]","").split("'"):sylsOf(best),best);
        List<Object[]> scored=new ArrayList<>();
        // first-word alternatives (exact segment prefixes)
        for(int j=1;j<=Math.min(code.length(),24);j++){
            List<Entry> es=byCode.get(code.substring(0,j));
            if(es==null)continue;
            boolean full=(j==code.length());
            for(int t=0;t<Math.min(es.size(),full?80:8);t++){
                Entry e=es.get(t);
                if(!entryRespectsForced(e,j,forced))continue;
                // same rule as 26-key: a code that is one whole
                // syllable (94264=xiang) demotes shorter-segment
                // characters (94=yi/zi/xi) below xiang characters
                double partPen=full?0:(LEGAL_CODES.contains(code)?-7.0-0.5*(code.length()-j):-1.5-0.1*(code.length()-j));
                scored.add(new Object[]{e.word,score(e,prev)-0.4*(e.word.length()-1)+partPen,j});
            }
        }
        // longer words starting with code (association, short input)
        if(code.length()>=1&&best.isEmpty()){
            int added=0;
            for(Map.Entry<String,List<Entry>> en:((TreeMap<String,List<Entry>>)byCode).tailMap(code).entrySet()){
                if(!en.getKey().startsWith(code))break;
                if(en.getKey().length()>code.length()){
                    Entry e=en.getValue().get(0);
                    scored.add(new Object[]{e.word,score(e,prev)-5.5,code.length()}); // 9-key jianpin association: well below full-code candidates
                    if(++added>300) break;
                }
            }
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        for(Object[] o:scored){
            cand.putIfAbsent((String)o[0],new Cand((String)o[0],(Integer)o[2]));
            if(cand.size()>=limit)break;
        }
        return new ArrayList<>(cand.values());
    }
    /** Display form of composing pinyin with syllable separators, e.g. ni'hao.
     *  DP segmentation, not greedy: a 4-6 letter syllable (ming, zhang,
     *  shuang) stays ONE segment, and a still-being-typed tail that is
     *  a syllable prefix (zhan on the way to zhang) also stays one
     *  segment instead of splitting into zha'n. Segment score favours
     *  longer, common syllables and fewer segments. */
    public String segmentDisplay(String py){return segmentDisplay(py,null);}
    /** prevDisp = bubble segmentation shown for the previous
     *  keystroke. STABILITY RULE (v2.6.6 field bug): syllables the
     *  user already saw completed must not be re-carved to absorb
     *  the still-being-typed tail (wojint showed wo'ji'nv, mingt
     *  showed ni'niu, wananz showed wa'nan'z). Boundaries already
     *  displayed earn a bonus, and so does a boundary at the end of
     *  the previous input when its last syllable was complete and
     *  the new letters cannot still grow that syllable (jin+t:
     *  "jint" starts no legal syllable, so jin is finished;
     *  fa+ng: "fang" is a legal syllable, so no forced boundary). */
    public String segmentDisplay(String py,String prevDisp){
        if(py==null||py.isEmpty())return "";
        if(!ready)return py;
        if(py.indexOf('\'')>=0){
            // manual separator: segment each chunk, keep the forced
            // boundary visible (xi'an stays xi'an, never xian)
            List<String> parts=new ArrayList<>();
            for(String chunk:py.split("'",-1))
                if(!chunk.isEmpty())parts.add(segmentDisplay(chunk,null));
            return String.join("'",parts);
        }
        Set<Integer> prevBounds=prevBoundaries(py,prevDisp,false);
        int prevLen=prevDisp==null?0:prevDisp.replace("'","").length();
        // Bubble segmentation must agree with the whole-sentence
        // decoder (word-aware): the old syllable-only DP shifted
        // boundaries (ping'an -> pin'gan, wan'an -> wa'nan,
        // chang'an -> chan'gan) even when the candidate was right.
        List<Entry> dec=decodeBestEntries(py,"");
        String decDisp=null;
        if(!dec.isEmpty()){
            List<String> syl=new ArrayList<>();
            for(Entry e:dec)syl.addAll(Arrays.asList(e.syl));
            if(String.join("",syl).equals(py))decDisp=String.join("'",syl);
        }
        String dpDisp=segmentDisplayDP(py,prevBounds,prevLen);
        if(decDisp==null)return dpDisp;
        if(dpDisp==null)return decDisp;
        // Score BOTH segmentations (syllable frequency + lexicon
        // word evidence + displayed-boundary stability) instead of
        // the old fewer-segments rule, which picked wa'nan (2 segs)
        // over wan'an'zao... shifted boundaries whenever the decoder
        // merged across a syllable edge. Incomplete tail kept whole
        // (tia, not ti'a) falls out of the tail score.
        return scoreDisp(py,dpDisp,prevBounds,prevLen)>=scoreDisp(py,decDisp,prevBounds,prevLen)
            ?dpDisp:decDisp;
    }
    /** Boundary offsets (in composing chars) worth preserving from
     *  the previous bubble display. nine=true: prevDisp syllable
     *  lengths map 1:1 onto digit-code offsets. */
    private Set<Integer> prevBoundaries(String cur,String prevDisp,boolean nine){
        Set<Integer> out=new HashSet<>();
        if(prevDisp==null||prevDisp.isEmpty()||cur==null)return out;
        String[] parts=prevDisp.split("'");
        int prevLen=0;for(String p:parts)prevLen+=p.length();
        if(prevLen==0||prevLen>cur.length()+6)return out;
        int off=0;
        for(int i=0;i<parts.length-1;i++){off+=parts[i].length();if(off<cur.length())out.add(off);}
        // boundary at previous end: previous last syllable complete
        // and new input cannot grow it into a longer syllable
        if(prevLen<cur.length()){
            String last=parts[parts.length-1];
            boolean growable=false;
            if(nine){
                // code from prevLen on could extend last syllable?
                String tailCode=cur.substring(prevLen);
                for(String sy:LEGAL)
                    if(sy.length()>last.length()&&digitCode(sy).startsWith(digitCode(last)+tailCode)){growable=true;break;}
                if(LEGAL.contains(last)&&!growable)out.add(prevLen);
            }else{
                String grown=cur.substring(prevLen-last.length());
                if(isSyllablePrefix(grown)||LEGAL.contains(grown))growable=true;
                if(LEGAL.contains(last)&&!growable)out.add(prevLen);
            }
        }
        return out;
    }
    /** Lexicon word bonus: a span of 2+ displayed syllables that is
     *  a real word with exactly those syllables （平安 ping'an,
     *  晚安 wan'an, 长安 chang'an) beats shifted boundaries. */
    private double wordBonus(String py,String[] syls,int[] starts){
        double bonus=0;
        for(int a=0;a<syls.length;a++){
            StringBuilder concat=new StringBuilder();
            for(int b=a;b<Math.min(syls.length,a+4);b++){
                concat.append(syls[b]);
                if(b==a)continue;
                List<Entry> es=byPy.get(concat.toString());
                if(es==null)continue;
                for(int t=0;t<Math.min(es.size(),8);t++){
                    Entry e=es.get(t);
                    if(e.syl.length==b-a+1&&Arrays.equals(e.syl,Arrays.copyOfRange(syls,a,b+1))){
                        // scaled by word frequency: 天气/晚安 strong,
                        // 提案/暗器 weak (must not split tian -> ti'an)
                        bonus+=Math.max(0,Math.min(5.5,12.0+e.score));break;
                    }
                }
            }
        }
        return bonus;
    }
    private double scoreDisp(String py,String disp,Set<Integer> prevBounds,int prevLen){
        String[] syls=disp.split("'");
        int[] starts=new int[syls.length];
        double sc=0;int off=0;
        for(int i=0;i<syls.length;i++){
            starts[i]=off;
            String seg=syls[i];
            if(LEGAL.contains(seg))sc+=2.0*seg.length()+Math.max(-6,sylScore(seg))*0.15-5.0;
            else if(i==syls.length-1&&seg.length()>=2&&isSyllablePrefix(seg))sc+=2.0*seg.length()-5.5;
            else if(i==syls.length-1&&seg.length()==1)sc+=-3.0; // new syllable just started
            else sc+=-9.0; // non-syllable segment in the middle: heavily wrong
            off+=seg.length();
            if(i<syls.length-1&&prevBounds.contains(off))sc+=2.0; // stability
            else if(i<syls.length-1&&off<prevLen)sc-=2.0; // new boundary inside a shown syllable
        }
        if(off!=py.length())sc-=20.0;
        sc+=wordBonus(py,syls,starts);
        return sc;
    }
    private String segmentDisplayDP(String py){return segmentDisplayDP(py,Collections.emptySet(),0);}
    private String segmentDisplayDP(String py,Set<Integer> prevBounds,int prevLen){
        int n=py.length();
        double[] dp=new double[n+1];Arrays.fill(dp,-1e18);dp[0]=0;
        int[] back=new int[n+1];
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17)continue;
            double boundBonus=(i>0&&prevBounds.contains(i))?2.0
                :(i>0&&i<prevLen?-2.0:0); // splitting a shown syllable
            for(int j=i+1;j<=Math.min(n,i+6);j++){
                String seg=py.substring(i,j);
                double sc;
                if(LEGAL.contains(seg))
                    sc=dp[i]+boundBonus+2.0*seg.length()+Math.max(-6,sylScore(seg))*0.15-5.0
                       +wordSpanBonus(py,i,j);
                else if(j==n&&seg.length()>=2&&isSyllablePrefix(seg))
                    sc=dp[i]+boundBonus+2.0*seg.length()-5.5; // incomplete tail, kept whole (tia, not ti'a)
                else if(j==n&&seg.length()==1)
                    sc=dp[i]+boundBonus-3.0; // first letter of next syllable: jin't, not ji'nv
                else continue;
                if(sc>dp[j]){dp[j]=sc;back[j]=i;}
            }
        }
        if(dp[n]<=-1e17){
            // no clean segmentation: longest complete prefix + raw tail
            for(int cut=n-1;cut>=1;cut--){
                String head=segmentDisplayDP(py.substring(0,cut));
                if(head.indexOf('\'')>=0||LEGAL.contains(head))
                    return head+"'"+py.substring(cut);
            }
            return py;
        }
        LinkedList<String> parts=new LinkedList<>();
        for(int j=n;j>0;j=back[j])parts.addFirst(py.substring(back[j],j));
        return String.join("'",parts);
    }
    /** Bonus when py[i:j] ends a lexicon word whose previous
     *  syllable boundary is exactly i (word-aware DP transition). */
    private double wordSpanBonus(String py,int i,int j){
        if(i==0)return 0;
        for(int k=Math.max(0,i-12);k<i;k++){
            List<Entry> es=byPy.get(py.substring(k,j));
            if(es==null)continue;
            for(int t=0;t<Math.min(es.size(),8);t++){
                Entry e=es.get(t);
                if(e.syl.length<2)continue;
                int off=k;boolean boundary=false;
                for(int s=0;s<e.syl.length-1;s++){off+=e.syl[s].length();if(off==i)boundary=true;}
                if(boundary&&off+e.syl[e.syl.length-1].length()==j)
                    return Math.max(0,Math.min(5.5,12.0+e.score));
            }
        }
        return 0;
    }
    private boolean isSyllablePrefix(String seg){
        for(String sy:LEGAL)if(sy.length()>seg.length()&&sy.startsWith(seg))return true;
        return false;
    }
    /** Best-matching pinyin for a 9-key digit code (for composing display).
     *  Long codes are sentence-decoded so the display shows pinyin, never the
     *  raw digit string; an undecodable tail is shown after the decoded part. */
    public String bestPy9(String code,String prev){return bestPy9(code,prev,null);}
    /** Most common legal syllable whose digit code starts with the
     *  (incomplete) tail code, or null. Display shows it truncated to
     *  the tail length (typing tian: tail code 842 -> "tia"). */
    private String bestSameCodeSyllable(String code){
        String bs=null;double bsc=-1e18;
        for(String sy:LEGAL)if(digitCode(sy).equals(code)){
            double sc=sylScore(sy);
            if(sc>bsc){bsc=sc;bs=sy;}
        }
        return bs;
    }
    private String tailCompletion(String tailCode){
        String bs=null;double bsc=-1e18;
        for(String sy:LEGAL){
            String c=digitCode(sy);
            if(c.length()>tailCode.length()&&c.startsWith(tailCode)){
                double sc=sylScore(sy);
                if(sc>bsc){bsc=sc;bs=sy;}
            }
        }
        return bs;
    }
    public String bestPy9(String code,String prev,Map<Integer,String> forced){
        return bestPy9(code,prev,forced,null);
    }
    public String bestPy9(String code,String prev,Map<Integer,String> forced,String prevDisp){
        if(!ready||code==null||code.isEmpty())return "";
        ensureByCode();
        if(code.indexOf('\'')>=0){
            // display = optimal lattice path syllables, separator
            // kept at its forced boundary (xi'an, not yi'an)
            Set<Integer> bounds=separatorBoundaries(code);
            List<Entry> dec=decodeBest9(code,prev,null);
            if(!dec.isEmpty()){
                List<String> parts=new ArrayList<>();int off=0;
                for(Entry e:dec)for(String sy:e.syl){
                    parts.add(sy);off+=sy.length();
                    if(bounds.contains(off)&&off<code.replace("'","").length())
                        parts.add("\u0001");
                }
                return String.join("'",parts).replace("'\u0001'","'");
            }
            List<String> parts=new ArrayList<>();
            for(String chunk:code.split("'",-1))
                if(!chunk.isEmpty())parts.add(bestPy9(chunk,prev,null,null));
            return String.join("'",parts);
        }
        Set<Integer> prevBounds=prevBoundaries(code,prevDisp,true);
        int prevLen9=prevDisp==null?0:prevDisp.replace("'","").length();
        // One whole legal syllable typed alone (ang/cui/jiong/chua/
        // rua/nve...) must display as ONE segment. The tail-aware
        // logic below split these into a'ni, bu'h, jin'ni, bi'ta
        // because no common character carries those readings, so a
        // split into common pieces scored higher (v2.5.7 field bug).
        if(LEGAL_CODES.contains(code)
           &&(forced==null||forced.isEmpty()
              ||(forced.size()==1&&forced.containsKey(0)&&forced.get(0).length()==code.length()))){
            if(forced!=null&&forced.containsKey(0))return forced.get(0);
            String bs=bestSameCodeSyllable(code);
            if(bs!=null)return bs;
        }
        // Display pinyin = syllables of the FIRST candidate (the
        // word-lattice optimal path over the digit code directly;
        // digits are never expanded into letter combinations).
        // No separate display segmentation is assembled, so the
        // bubble always matches the candidate the user sees
        // (64426 -> ni'hao). One exception: while the last syllable
        // is still being typed, the lattice may re-carve a finished
        // syllable to absorb the tail (wojint -> wo'ji'nv); when the
        // previous display ended on a completed syllable that the
        // new digits cannot grow, fall through to prefix+tail below.
        boolean tailTriggered=false;
        {
            List<Entry> dec=decodeBest9(code,prev,forced);
            if(!dec.isEmpty()){
                List<String> syl=new ArrayList<>();Set<Integer> decBounds=new HashSet<>();
                int off=0;
                for(Entry e:dec)for(String sy:e.syl){syl.add(sy);off+=sy.length();decBounds.add(off);}
                if(off==code.length()){
                    if(prevLen9>0&&prevLen9<code.length()
                       &&prevBounds.contains(prevLen9)&&!decBounds.contains(prevLen9))
                        tailTriggered=true;
                    else return String.join("'",syl);
                }
            }
        }
        List<Entry> best=decodeBest9(code,prev,forced);
        double fullScore=best.isEmpty()?-1e18:lastDecode9Score;
        // Tail-aware display: while the last syllable is still being
        // typed, the full-code decoder re-segments the COMPLETED part
        // to absorb the tail digits (ming't -> ni'niu, jin'tia ->
        // li'mu'ha, hai'zi'zha -> hai'yi'xia): the bubble visibly
        // split syllables the user had already typed correctly.
        // Compare against "decoded prefix + incomplete tail kept as
        // ONE segment" and prefer it when it scores better.
        {
            int n=code.length();
            List<String> bestTailSyl=null;double bestTailScore=-1e18;
            for(int tailLen=1;tailLen<=6&&tailLen<=n;tailLen++){
                int cut=n-tailLen;
                String tailCode=code.substring(cut);
                if(forced!=null&&forced.containsKey(cut))continue;
                // tail may be an incomplete syllable (tia) or a
                // complete one the decoder split (women+ming ->
                // wo'men'ni'ni); either way it stays ONE segment
                boolean completeTail=tailLen>=2&&LEGAL_CODES.contains(tailCode);
                String comp=completeTail?bestSameCodeSyllable(tailCode)
                                         :tailCompletion(tailCode);
                if(comp==null)continue;
                List<Entry> pre=cut==0?Collections.emptyList()
                    :decodeBest9(code.substring(0,cut),prev,forced);
                if(cut>0&&pre.isEmpty())continue;
                double preScore=cut==0?0:lastDecode9Score;
                // tail segment: same segment penalty as a syllable,
                // plus the completion's frequency pro-rated by how
                // much of it has been typed
                double tailScore=-7.5+sylScore(comp)
                    *(completeTail?1.0:(double)tailLen/comp.length());
                double total=preScore+tailScore;
                if(total>bestTailScore){
                    bestTailScore=total;
                    bestTailSyl=new ArrayList<>();
                    for(Entry e:pre)bestTailSyl.addAll(Arrays.asList(e.syl));
                    bestTailSyl.add(completeTail?comp:comp.substring(0,tailLen));
                }
            }
            if(tailTriggered&&bestTailSyl!=null)
                return String.join("'",bestTailSyl);
            // margin: a complete last syllable (nizaiganma) must not
            // be re-read as prefix+tail (ni'zai'gan'm)
            if(bestTailSyl!=null&&bestTailScore>fullScore-1.0)
                return String.join("'",bestTailSyl);
            // Display must not carve a typed syllable into pieces
            // (jing'ma shown ji'ni'ma, ang'ma shown a'ni'ma): when
            // prefix+tail uses FEWER segments than the full decode,
            // prefer it unless it scores drastically worse. The
            // candidate list still comes from the full decoder.
            if(bestTailSyl!=null&&!best.isEmpty()){
                int fullSeg=0;for(Entry e:best)fullSeg+=e.syl.length;
                if(bestTailSyl.size()<fullSeg&&bestTailScore>fullScore-16.0)
                    return String.join("'",bestTailSyl);
            }
            if(!best.isEmpty()){
                List<String> syl=new ArrayList<>();
                for(Entry e:best)syl.addAll(Arrays.asList(e.syl));
                return String.join("'",syl);
            }
            if(bestTailSyl!=null)return String.join("'",bestTailSyl);
        }
        if(LEGAL_CODES.contains(code)){
            // whole code is one legal syllable but no lexicon entry
            // decoded: display the most common same-code syllable as
            // ONE segment, never a split into other syllables
            String bs=null;double bsc=-1e18;
            for(String sy:LEGAL)if(digitCode(sy).equals(code)){
                double sc=sylScore(sy);
                if(sc>bsc){bsc=sc;bs=sy;}
            }
            if(bs!=null)return bs;
        }
        for(int cut=code.length()-1;cut>=1;cut--){
            List<Entry> pre=decodeBest9(code.substring(0,cut),prev,forced);
            if(!pre.isEmpty()){
                List<String> syl=new ArrayList<>();
                for(Entry e:pre)syl.addAll(Arrays.asList(e.syl));
                // undecodable tail: show each key's first letter so the
                // composing bubble is never blank / input never looks lost
                for(int i=cut;i<code.length();){
                    String f=forced!=null?forced.get(i):null;
                    if(f!=null){syl.add(f);i+=f.length();}
                    else{syl.add(keyLetter(code.charAt(i)));i++;}
                }
                return String.join("'",syl);
            }
        }
        // nothing decodable yet (e.g. first tap on PQRS): show key letters
        List<String> syl=new ArrayList<>();
        for(int i=0;i<code.length();){
            String f=forced!=null?forced.get(i):null;
            if(f!=null){syl.add(f);i+=f.length();}
            else{syl.add(keyLetter(code.charAt(i)));i++;}
        }
        return String.join("'",syl);
    }
    private static String keyLetter(char d){
        switch(d){case '2':return "a";case '3':return "d";case '4':return "g";
        case '5':return "j";case '6':return "m";case '7':return "p";
        case '8':return "t";case '9':return "w";default:return ""+d;}
    }
    /** All plausible syllables for a tapped segment: same 9-key digit code
     *  (da/fa) plus confusable initial/final swaps (da/ta, zhe/ze, en/eng),
     *  so the user can fix a syllable by tapping instead of retyping.
     *  EVERY option must be a real syllable from the standard table
     *  (LEGAL): the typed segment itself is only included when it is
     *  legal, swaps/completions are filtered, and same-code options
     *  are complete (all legal syllables sharing the digit code). */
    public List<String> syllableOptions(String syl){
        LinkedHashSet<String> out=new LinkedHashSet<>();
        if(syl==null||syl.isEmpty()||!ready)return new ArrayList<>(out);
        if(LEGAL.contains(syl))out.add(syl);
        String code=digitCode(syl);
        List<String> same=new ArrayList<>();
        for(String sy:LEGAL)if(digitCode(sy).equals(code))same.add(sy);
        same.sort((a,b)->Double.compare(sylScore(b),sylScore(a)));
        out.addAll(same);
        String[][] ini={{"zh","z"},{"ch","c"},{"sh","s"},{"d","t"},{"b","p"},{"g","k"},{"n","l"},{"f","h"},{"j","q"},{"x","q"}};
        for(String[] p:ini){
            if(syl.startsWith(p[0])){String v=p[1]+syl.substring(p[0].length());if(LEGAL.contains(v))out.add(v);}
            if(syl.startsWith(p[1])&&!syl.startsWith(p[0])){String v=p[0]+syl.substring(p[1].length());if(LEGAL.contains(v))out.add(v);}
        }
        String[][] fin={{"eng","en"},{"ing","in"},{"ang","an"},{"iang","ian"},{"uang","uan"},{"ai","ei"},{"ao","ou"}};
        for(String[] p:fin){
            if(syl.endsWith(p[0])){String v=syl.substring(0,syl.length()-p[0].length())+p[1];if(LEGAL.contains(v))out.add(v);}
            else if(syl.endsWith(p[1])){String v=syl.substring(0,syl.length()-p[1].length())+p[0];if(LEGAL.contains(v))out.add(v);}
        }
        List<String> r=new ArrayList<>(out);
        return r.size()>40?r.subList(0,40):r;
    }
    /** Left-column options for the syllable currently being typed:
     *  a complete syllable gets its confusable alternatives
     *  (syllableOptions); an incomplete tail (zh, q, p...) gets ALL
     *  legal syllable completions starting with it (scrollable, most
     *  common syllable first), so the column always shows tappable
     *  real pinyin that matches what was just typed. A tail that no
     *  legal syllable starts with (zhaang, xion is fine -> xiong)
     *  yields no fake options at all. */
    public List<String> syllableOptionsOrCompletions(String syl){
        if(syl==null||syl.isEmpty()||!ready)return new ArrayList<>();
        if(LEGAL.contains(syl))return syllableOptions(syl);
        List<String> out=new ArrayList<>();
        for(String sy:LEGAL)if(sy.startsWith(syl))out.add(sy);
        out.sort((a,b)->Double.compare(sylScore(b),sylScore(a)));
        if(out.isEmpty())return new ArrayList<>(); // never invent pinyin
        return out.size()>40?out.subList(0,40):out;
    }
    /** True if the syllable can stand alone as a forced segment
     *  (a lexicon entry whose only syllable is exactly this). */
    public boolean hasSyllableEntry(String sy){
        List<Entry> es=byPy.get(sy);
        if(es==null)return false;
        for(Entry e:es)if(e.syl.length==1&&e.syl[0].equals(sy))return true;
        return false;
    }
    private double sylScore(String sy){
        List<Entry> es=byPy.get(sy);
        if(es==null||es.isEmpty())return -99;
        Entry e=es.get(0);
        return e.score+commonBoost(e.word);
    }
    /** Smart association （智能联想） after committing text: the most
     *  likely NEXT characters/words given the committed context, so
     *  the user picks the right continuation instead of typing a
     *  homophone typo. Three evidence sources, combined:
     *  (1) corpus bigram next-word statistics for the last 1-3 chars;
     *  (2) lexicon words continuing the last 1-2 chars (suffix);
     *  (3) personal learned words (via score()). Ranked by combined
     *  score; duplicates, punctuation and non-Chinese filtered out.
     *  After sentence-ending punctuation, common sentence starters. */
    public List<String> associate(String prev,int limit){
        if(!ready||prev==null||prev.isEmpty())return Collections.emptyList();
        char last=prev.charAt(prev.length()-1);
        if("。！？；\n".indexOf(last)>=0)
            return new ArrayList<>(Arrays.asList("我","你","这","那","好","谢谢","好的","没问题","在吗","集合","走","来")
                .subList(0,Math.min(limit,12)));
        Map<String,Double> best=new HashMap<>();
        // (1) bigram next-word: longer context match weighs more
        for(int k=Math.min(3,prev.length());k>=1;k--){
            String tail=prev.substring(prev.length()-k);
            List<Object[]> nxt=bigramNext.get(tail);
            if(nxt==null)continue;
            for(Object[] o:nxt){
                String w=(String)o[0];
                if(w.isEmpty()||w.length()>4)continue;
                double sc=(Double)o[1]*1.15+0.55*k;
                Entry e=byWord.get(w);
                if(e!=null)sc+=0.28*(e.score+commonBoost(w));
                // function words / pronouns are rarely the wanted
                // continuation; keep them available but behind content words
                if(w.length()==1&&"的了是我你他她在不和也就都还".indexOf(w.charAt(0))>=0)sc-=1.6;
                if(w.length()==1&&prev.indexOf(w)>=0&&"我你他她".indexOf(w.charAt(0))>=0)sc-=2.0;
                Integer u=userCount.get(w);
                if(u!=null)sc+=1.5+Math.min(4.0,1.5*Math.log1p(u));
                best.merge(w,sc,Math::max);
            }
        }
        // (2) lexicon continuation: committed tail + candidate = known word.
        // Two-char tail first; one-char continuations are demoted when
        // a two-char continuation exists （谢谢->你 beats 谢->谢你，
        // 集合->了 beats 合->合作）, but stay strong when none does
        // （买->菜/东西）. Rare-word continuations （饿->饿狼/饿鬼）
        // and suffixes with uncommon characters are dropped.
        boolean tail2Found=prev.length()>=2&&byWord.containsKey(prev.substring(prev.length()-2));
        for(int k=Math.min(2,prev.length());k>=1;k--){
            String tail=prev.substring(prev.length()-k);
            for(Entry e:byWord.values()){
                if(e.word.length()>k&&e.word.length()<=k+3&&e.word.startsWith(tail)&&e.score>=-11.5){
                    String suf=e.word.substring(k);
                    boolean common=true;
                    for(char c:suf.toCharArray())if(commonBoost(""+c)<0){common=false;break;}
                    if(!common)continue;
                    if(k==2)tail2Found=true;
                    // normalized onto the bigram score scale, else
                    // lexicon continuations （打->电话, 吃->饭, 买->菜）
                    // never surface above corpus function words
                    double sc=4.6+0.5*e.score+0.3*(score(e,prev)-e.score)
                        +1.6+0.5*k-0.35*suf.length();
                    if(byWord.containsKey(suf))sc+=1.2; // suffix is a word itself （电话/东西）
                    if(suf.length()==1)sc-=0.7;
                    if(contextRule(prev,suf)>0)sc+=2.0; // 买菜/吃糖/唱歌-type collocations
                    if(k==1&&tail2Found)sc-=4.5;
                    best.merge(suf,sc,Math::max);
                }
            }
        }
        List<Object[]> scored=new ArrayList<>();
        for(Map.Entry<String,Double> en:best.entrySet()){
            String w=en.getKey();
            if(w.isEmpty()||w.length()>4)continue;
            boolean han=true;
            for(char c:w.toCharArray())if(c<0x4e00||c>0x9fff){han=false;break;}
            if(!han)continue;
            if(prev.endsWith(w)&&w.length()>1)continue; // don't repeat what was just typed
            scored.add(new Object[]{w,en.getValue()});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        List<String> out=new ArrayList<>();
        for(Object[] o:scored){out.add((String)o[0]);if(out.size()>=limit)break;}
        return out;
    }
    /** Single characters with exactly this reading, common first
     *  （候选展开页左侧拼音列点选筛选）. */
    public List<String> charsForSyllable(String syl,int limit){
        List<String> out=new ArrayList<>();
        if(syl==null)return out;
        List<Entry> es=byPy.get(syl);
        if(es==null)return out;
        List<Entry> singles=new ArrayList<>();
        for(Entry e:es)if(e.syl.length==1&&e.word.length()==1)singles.add(e);
        singles.sort((a,b)->Double.compare(score(b,""),score(a,"")));
        for(Entry e:singles){if(!out.contains(e.word))out.add(e.word);if(out.size()>=limit)break;}
        return out;
    }
    /** Two-syllable words syl+next (expand page: tapping a syllable
     *  also offers words continuing into the next syllable). */
    public List<String> wordsForSyllablePair(String syl,String next,int limit){
        List<String> out=new ArrayList<>();
        if(syl==null||next==null)return out;
        List<Entry> es=byPy.get(syl+next);
        if(es==null)return out;
        List<Entry> ws=new ArrayList<>();
        for(Entry e:es)if(e.syl.length==2&&e.syl[0].equals(syl)&&e.syl[1].equals(next))ws.add(e);
        ws.sort((a,b)->Double.compare(score(b,""),score(a,"")));
        for(Entry e:ws){if(!out.contains(e.word))out.add(e.word);if(out.size()>=limit)break;}
        return out;
    }
    /** Left pinyin column of the candidate expand page (Baidu-style:
     *  min / nin / mi / ni ...): same-code alternatives for the
     *  current syllable plus its legal prefix syllables and their
     *  same-code alternatives, longest first, all real syllables. */
    public List<String> pinyinColumnOptions(String syl){
        LinkedHashSet<String> out=new LinkedHashSet<>();
        if(syl==null||syl.isEmpty()||!ready)return new ArrayList<>();
        out.addAll(syllableOptions(syl));
        for(int len=syl.length()-1;len>=2;len--){
            String pre=syl.substring(0,len);
            if(LEGAL.contains(pre))out.addAll(syllableOptions(pre));
        }
        List<String> r=new ArrayList<>(out);
        r.sort((a,b)->a.length()!=b.length()?b.length()-a.length()
                                            :Double.compare(sylScore(b),sylScore(a)));
        // screenshot order: longest syllables first, current one is
        // highlighted in place, NOT moved to the top
        return r.size()>40?r.subList(0,40):r;
    }
    private volatile Map<String,String> strokeCodeByChar=null;
    /** Stroke code (1-5 digits) of a character, for the expand
     *  page's 笔画 tab filtering. Null if unknown. */
    public String strokeCodeOf(String ch){
        if(strokeTable==null||ch==null||ch.isEmpty())return null;
        if(strokeCodeByChar==null){
            Map<String,String> m=new HashMap<>();
            for(Map.Entry<String,List<String>> en:strokeTable.entrySet())
                for(String w:en.getValue())if(w.length()==1)m.putIfAbsent(w,en.getKey());
            strokeCodeByChar=m;
        }
        return strokeCodeByChar.get(ch);
    }

    /** Left pinyin column for the syllable at idx (main keyboard and
     *  candidate page share this list, screenshot mie/nie/mi/ni):
     *  EVERY legal syllable the first character could still be given
     *  the keys already typed -- in 9-key a syllable may absorb the
     *  next digit (ni + dao... -> mie/nie are possible first
     *  syllables), in 26-key it must be a letter prefix of the typed
     *  stream. Confusable swaps of the current syllable are kept.
     *  Order: longest syllable first, then syllable frequency; the
     *  current syllable stays in place and is highlighted by the UI.
     *  Scrollable, tap to lock that syllable. */
    public List<String> syllableColumnOptions(String[] syls,int idx,boolean nine){
        if(syls==null||idx<0||idx>=syls.length||!ready)return new ArrayList<>();
        String cur=syls[idx];
        if(cur.isEmpty())return new ArrayList<>();
        if(!LEGAL.contains(cur)&&idx==syls.length-1){
            // still-typing tail: completions, longest first
            List<String> out=syllableOptionsOrCompletions(cur);
            out.sort((a,b)->a.length()!=b.length()?b.length()-a.length()
                                                  :Double.compare(sylScore(b),sylScore(a)));
            return out;
        }
        StringBuilder stream=new StringBuilder();
        for(int i=idx;i<syls.length;i++)stream.append(nine?digitCode(syls[i]):syls[i]);
        String st=stream.toString();
        LinkedHashSet<String> out=new LinkedHashSet<>();
        for(String sy:LEGAL){
            String code=nine?digitCode(sy):sy;
            if(code.length()>=2&&st.startsWith(code))out.add(sy);
        }
        if(LEGAL.contains(cur))out.add(cur);
        // screenshot order inside the column: longest first, then
        // alphabetical (mie/nie/mi/ni, min/nin/mi/ni) so sliding
        // to a known pinyin is predictable
        List<String> r=new ArrayList<>(out);
        r.sort((a,b)->a.length()!=b.length()?b.length()-a.length():a.compareTo(b));
        // confusable swaps (da/ta) stay reachable below the fold
        List<String> swaps=new ArrayList<>();
        for(String o:syllableOptions(cur))if(!out.contains(o))swaps.add(o);
        swaps.sort((a,b)->a.length()!=b.length()?b.length()-a.length():a.compareTo(b));
        r.addAll(swaps);
        return r.size()>40?r.subList(0,40):r;
    }
    /** Left-column options for the FIRST (next unconfirmed) character
     *  of the composing sentence, ranked by how likely each syllable
     *  is given the committed context AND the following syllables:
     *  the decoder's own first syllable first, then options whose
     *  best character / word-with-next-syllable fits the context.
     *  All options are legal syllables from the standard table. */
    public List<String> syllableOptionsRanked(String[] syls,String prev){
        if(syls==null||syls.length==0||!ready)return new ArrayList<>();
        String first=syls[0];
        List<String> opts=syllableOptionsOrCompletions(first);
        if(opts.size()<=1)return opts;
        String next=syls.length>1?syls[1]:null;
        if(next!=null)ensureByCode();
        List<Object[]> scored=new ArrayList<>();
        for(String opt:opts){
            double sc=0;
            if(opt.equals(first))sc+=30.0; // whole-sentence decoder's pick: always first
            if(!digitCode(opt).equals(digitCode(first)))sc-=0.9; // confusable swap, not same keys
            // best standalone character for this syllable in context
            List<Entry> es=byPy.get(opt);
            if(es!=null){
                double b=-1e18;
                for(int t=0;t<Math.min(es.size(),30);t++){
                    Entry e=es.get(t);
                    if(e.syl.length==1)b=Math.max(b,score(e,prev));
                }
                if(b>-1e17)sc+=0.45*b;
            }
            // word formed with the next syllable (exact, or same 9-key
            // code as the decoded next syllable)
            if(next!=null){
                double b=-1e18;
                List<Entry> exact=byPy.get(opt+next);
                if(exact!=null)for(Entry e:exact)b=Math.max(b,score(e,prev)+2.2);
                List<Entry> coded=byCode.get(digitCode(opt)+digitCode(next));
                if(coded!=null)for(int t=0;t<Math.min(coded.size(),40);t++){
                    Entry e=coded.get(t);
                    if(e.syl.length>=2&&e.syl[0].equals(opt))b=Math.max(b,score(e,prev)+1.4);
                }
                if(b>-1e17)sc+=0.5*b;
            }
            scored.add(new Object[]{opt,sc});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        List<String> out=new ArrayList<>();
        for(Object[] o:scored)out.add((String)o[0]);
        return out;
    }
}
