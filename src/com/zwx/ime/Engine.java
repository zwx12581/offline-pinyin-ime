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
    /** Standard Mandarin toneless syllable table (410 syllables).
     *  The left column may ONLY ever show syllables from this table:
     *  every option (same-code, confusable swap, completion, and the
     *  typed segment itself) is filtered through it, so made-up
     *  spellings (zhaang, xion, ng, hm, single key letters) can never
     *  appear as tappable "pinyin" (v2.4.0 field feedback). */
    private static final Set<String> LEGAL=new HashSet<>(Arrays.asList(
        "a","ai","an","ang","ao","ba","bai","ban","bang","bao","bei","ben","beng","bi","bian","biao","bie","bin","bing","bo","bu","ca","cai","can","cang","cao","ce","cen","ceng","cha","chai","chan","chang","chao","che","chen","cheng","chi","chong","chou","chu","chua","chuai","chuan","chuang","chui","chun","chuo","ci","cong","cou","cu","cuan","cui","cun","cuo","da","dai","dan","dang","dao","de","dei","den","deng","di","dia","dian","diao","die","ding","diu","dong","dou","du","duan","dui","dun","duo","e","ei","en","eng","er","fa","fan","fang","fei","fen","feng","fo","fou","fu","ga","gai","gan","gang","gao","ge","gei","gen","geng","gong","gou","gu","gua","guai","guan","guang","gui","gun","guo","ha","hai","han","hang","hao","he","hei","hen","heng","hong","hou","hu","hua","huai","huan","huang","hui","hun","huo","ji","jia","jian","jiang","jiao","jie","jin","jing","jiong","jiu","ju","juan","jue","jun","ka","kai","kan","kang","kao","ke","kei","ken","keng","kong","kou","ku","kua","kuai","kuan","kuang","kui","kun","kuo","la","lai","lan","lang","lao","le","lei","leng","li","lia","lian","liang","liao","lie","lin","ling","liu","long","lou","lu","luan","lun","luo","lv","lve","ma","mai","man","mang","mao","me","mei","men","meng","mi","mian","miao","mie","min","ming","miu","mo","mou","mu","na","nai","nan","nang","nao","ne","nei","nen","neng","ni","nian","niang","niao","nie","nin","ning","niu","nong","nou","nu","nuan","nuo","nv","nve","o","ou","pa","pai","pan","pang","pao","pei","pen","peng","pi","pian","piao","pie","pin","ping","po","pou","pu","qi","qia","qian","qiang","qiao","qie","qin","qing","qiong","qiu","qu","quan","que","qun","ran","rang","rao","re","ren","reng","ri","rong","rou","ru","rua","ruan","rui","run","ruo","sa","sai","san","sang","sao","se","sen","seng","sha","shai","shan","shang","shao","she","shei","shen","sheng","shi","shou","shu","shua","shuai","shuan","shuang","shui","shun","shuo","si","song","sou","su","suan","sui","sun","suo","ta","tai","tan","tang","tao","te","tei","teng","ti","tian","tiao","tie","ting","tong","tou","tu","tuan","tui","tun","tuo","wa","wai","wan","wang","wei","wen","weng","wo","wu","xi","xia","xian","xiang","xiao","xie","xin","xing","xiong","xiu","xu","xuan","xue","xun","ya","yan","yang","yao","ye","yi","yin","ying","yo","yong","you","yu","yuan","yue","yun","za","zai","zan","zang","zao","ze","zei","zen","zeng","zha","zhai","zhan","zhang","zhao","zhe","zhei","zhen","zheng","zhi","zhong","zhou","zhu","zhua","zhuai","zhuan","zhuang","zhui","zhun","zhuo","zi","zong","zou","zu","zuan","zui","zun","zuo"));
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
    // Rust edition: core decoding/candidates run in the native
    // Rust engine; personal phrases/words and candidate governance
    // are overlaid here so learned behaviour matches the Java
    // edition. Native failure -> Java path below, unchanged.
    private volatile boolean rustReady=false;
    public boolean isRustReady(){return rustReady;}
    public void loadRust(byte[] lexicon,byte[] bigram){
        rustReady=RustEngine.load(lexicon,bigram);
    }
    private List<Cand> rustCandidates(String code,String prev,int limit,boolean nine){
        if(!rustReady)return null;
        int flags=(fuzzyZCS?1:0)|(fuzzyNL?2:0)|(fuzzyNasal?4:0)|(fuzzyFH?8:0);
        List<Cand> raw=RustEngine.candidates(code,prev,
            Math.max(limit+24,64),nine,flags);
        if(raw==null)return null;
        String decode=null;
        for(Cand c:raw)if(c.consumed>=code.length()){decode=c.text;break;}
        LinkedHashMap<String,Cand> out=new LinkedHashMap<>();
        // personal front block (phrases/user words by use count)
        // leads, same pool the Java path ranks; decode/exact items
        // already in the Rust list keep their Rust position.
        Set<String> rawTexts=new HashSet<>();
        for(Cand c:raw)rawTexts.add(c.text);
        for(String t:frontBlock(code,nine,decode)){
            if(t.equals(decode)||rawTexts.contains(t))continue;
            out.putIfAbsent(t,new Cand(t,code.length()));
            String pv=punctVariant(t);
            if(pv!=null&&!rawTexts.contains(pv))
                out.putIfAbsent(pv,new Cand(pv,code.length()));
        }
        for(Cand c:raw)out.putIfAbsent(c.text,c);
        List<Cand> governed=applyGovernance(
            new ArrayList<>(out.values()),code,prev,nine);
        int cap=Math.max(limit+4,320);
        return governed.size()>cap?governed.subList(0,cap):governed;
    }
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
        for(Entry e:byWord.values())addInitials(e);
        for(List<Entry> es:userByPy.values())for(Entry e:es)addInitials(e);
        for(List<Entry> l:byInitials.values())l.sort((a,b)->Double.compare(b.score+jpBoost(b.word),a.score+jpBoost(a.word)));
        return byInitials;
    }
    private void addInitials(Entry e){
        if(e.syl.length<2||e.word.length()!=e.syl.length)return;
        StringBuilder sb=new StringBuilder();
        for(String sy:e.syl){if(sy.isEmpty())return;sb.append(sy.charAt(0));}
        byInitials.computeIfAbsent(sb.toString(),k->new ArrayList<>()).add(e);
    }
    /** span lookup: exact entries, plus fuzzy entries (penalty handled by caller via marker list) */
    private final Set<Entry> fuzzyEntries=Collections.newSetFromMap(new IdentityHashMap<>());
    private List<Entry> spanEntries(String span,boolean[] fuzzyHit){
        List<Entry> exact=byPy.get(span);
        List<Entry> user=userEntries(span);
        if(!user.isEmpty()){
            // user words first: span truncation (lim 24) must not
            // cut the word the user personally created
            List<Entry> merged=new ArrayList<>(user);
            if(exact!=null)merged.addAll(exact);
            exact=merged;
        }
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
            if(u!=null)sc+=1.5+Math.min(7.0,2.5*Math.log1p(u)); // personal first, capped
            if(candPins.contains(w))sc+=20.0;
            Integer dm=candDemotes.get(w);if(dm!=null)sc-=20.0*dm;
            scored.add(new Object[]{w,sc});seen.add(w);
        }
        for(Map.Entry<String,Integer> e:userCount.entrySet()){
            String w=e.getKey();
            if(seen.contains(w)||!w.startsWith(in))continue;
            if(!w.matches("[a-z][a-z']*"))continue; // learned English only
            double sc=-9.0+1.5+Math.min(7.0,2.5*Math.log1p(e.getValue()));
            if(candPins.contains(w))sc+=20.0;
            Integer dm2=candDemotes.get(w);if(dm2!=null)sc-=20.0*dm2;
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
    // ---- missing-letter correction (v2.7.17) ----
    // User drops one letter (26-key) or one key press (9-key) inside
    // a syllable while typing a sentence (xiang -> xang / 94264 ->
    // 9264). For each decoded syllable unit, generate legal syllables
    // reachable by inserting ONE letter (26) / ONE digit into the
    // unit's digit code (9), substitute it into the syllable
    // sequence, and rescore the WHOLE sentence with the same
    // unigram+bigram+context scoring as the decoder (syllable-level
    // lattice, cheap: positions = syllables, not letters). The
    // corrected sentence is offered first ONLY when it beats the
    // as-typed decode by penalty+margin, so correct input and
    // jianpin are not rewritten; the original decode stays right
    // behind it, nothing is force-replaced. No result is cached or
    // stored (password fields never reach candidate generation).
    // (rimeice branch: 2.5/0.5, its lexicon scores run ~2x lower)
    private static final double CORRECT_PENALTY=0.0, CORRECT_MARGIN=0.0; // v2.7.22: legal-syllable damage （想->下/见） needs lower gate; fluent-skip protects correct input
    private static Map<String,List<String>> deletionToLegal=null; // xang -> [xiang]
    private static Map<String,List<String>> codeToLegal=null;
    private static Map<String,List<String>> deletion2ToLegal=null; // xa -> [xiang] (2 letters dropped)     // 94264 -> [xiang,zhang]
    private static synchronized void buildNeighborMaps(){
        if(deletionToLegal!=null)return;
        deletionToLegal=new HashMap<>(); codeToLegal=new HashMap<>(); deletion2ToLegal=new HashMap<>();
        for(String s:LEGAL){
            codeToLegal.computeIfAbsent(digitCode(s),k->new ArrayList<>()).add(s);
            for(int i=0;i<s.length();i++){
                String d=s.substring(0,i)+s.substring(i+1);
                List<String> l=deletionToLegal.computeIfAbsent(d,k->new ArrayList<>());
                if(!l.contains(s))l.add(s);
                for(int j=i+1;j<s.length();j++){
                    String d2=s.substring(0,i)+s.substring(i+1,j)+s.substring(j+1);
                    if(d2.length()<2)continue;
                    List<String> l2=deletion2ToLegal.computeIfAbsent(d2,k->new ArrayList<>());
                    if(!l2.contains(s))l2.add(s);
                }
            }
        }
    }
    private final Map<String,List<String>> neighborCache=new HashMap<>();
    /** Legal syllables one inserted letter/digit away from a unit,
     *  best-frequency first, capped: 9-key digit insertion reaches
     *  dozens of syllables per unit and scoring all of them per
     *  keystroke is the main correction cost. */
    private List<String> insertionNeighbors(String unit,boolean nine){
        String key=(nine?"9":"26")+unit;
        List<String> cached=neighborCache.get(key);
        if(cached!=null)return cached;
        buildNeighborMaps();
        LinkedHashSet<String> out=new LinkedHashSet<>();
        if(!nine){
            List<String> l=deletionToLegal.get(unit);
            if(l!=null)out.addAll(l);
            List<String> l2=deletion2ToLegal.get(unit);
            if(l2!=null)out.addAll(l2);
        }else{
            String code=digitCode(unit);
            for(int i=0;i<=code.length();i++)
                for(char d='2';d<='9';d++){
                    List<String> l=codeToLegal.get(
                        code.substring(0,i)+d+code.substring(i));
                    if(l!=null)out.addAll(l);
                    // 2 dropped key presses
                    String c1=code.substring(0,i)+d+code.substring(i);
                    for(int j=i;j<=c1.length();j++)
                        for(char d2='2';d2<='9';d2++){
                            List<String> l2=codeToLegal.get(
                                c1.substring(0,j)+d2+c1.substring(j));
                            if(l2!=null)out.addAll(l2);
                        }
                }
        }
        out.remove(unit);
        List<String> list=new ArrayList<>(out);
        list.sort((a,b)->Double.compare(syllableBest(b),syllableBest(a)));
        if(list.size()>24)list=new ArrayList<>(list.subList(0,24));
        neighborCache.put(key,list);
        return list;
    }
    private double syllableBest(String syl){
        List<Entry> es=byPy.get(syl);
        return es==null||es.isEmpty()?-99:es.get(0).score;
    }
    /** Best word segmentation of an exact syllable sequence, scored
     *  exactly like the letter lattice (segment penalty included).
     *  Returns {text, score} or null when some syllable has no entry. */
    private Object[] scoreSyllableSeq(List<String> syls,String prev){
        int n=syls.size();
        double[] dp=new double[n+1]; Arrays.fill(dp,-1e18); dp[0]=0;
        int[] back=new int[n+1]; Entry[] bw=new Entry[n+1];
        String[] ctx=new String[n+1]; ctx[0]=prev==null?"":prev;
        for(int i=0;i<n;i++){
            if(dp[i]<=-1e17)continue;
            StringBuilder joined=new StringBuilder();
            for(int k=1;k<=Math.min(4,n-i);k++){
                joined.append(syls.get(i+k-1));
                List<Entry> es=byPy.get(joined.toString());
                List<Entry> user=userEntries(joined.toString());
                if(!user.isEmpty()){
                    List<Entry> merged=new ArrayList<>(user);
                    if(es!=null)merged.addAll(es);
                    es=merged;
                }
                if(es==null)continue;
                int lim=Math.min(es.size(),24);
                for(int t=0;t<lim;t++){
                    Entry e=es.get(t);
                    if(e.syl.length!=k)continue;
                    boolean match=true;
                    for(int m=0;m<k;m++)
                        if(!e.syl[m].equals(syls.get(i+m))){match=false;break;}
                    if(!match)continue;
                    double sc=dp[i]+score(e,ctx[i])-4.2-0.25*e.syl.length
                        -(e.py.length()==1?2.6:0);
                    if(sc>dp[i+k]){dp[i+k]=sc;back[i+k]=i;bw[i+k]=e;
                        ctx[i+k]=ctx[i]+e.word;}
                }
            }
        }
        if(dp[n]<=-1e17)return null;
        LinkedList<String> words=new LinkedList<>();
        for(int j=n;j>0;j=back[j])words.addFirst(bw[j].word);
        return new Object[]{String.join("",words),dp[n]};
    }
    /** Corrected whole sentence for a dropped letter/key, or null.
     *  units = decoded syllables (may contain one illegal unit when
     *  the as-typed input does not decode). Conservative: the
     *  correction must beat the as-typed sentence score by
     *  CORRECT_PENALTY+CORRECT_MARGIN under identical scoring. */
    private final LinkedHashMap<String,String> correctionMemo=
        new LinkedHashMap<String,String>(64,0.75f,true){
            protected boolean removeEldestEntry(Map.Entry<String,String> e){return size()>64;}
        };
    private String correctedSentence(List<List<String>> unitSets,String prev,
                                     boolean nine,String origText){
        String memoKey=nine+"|"+(prev==null?"":prev)+"|"+unitSets;
        synchronized(correctionMemo){
            if(correctionMemo.containsKey(memoKey))return correctionMemo.get(memoKey);
        }
        String r=correctedSentenceInner(unitSets,prev,nine,origText);
        synchronized(correctionMemo){correctionMemo.put(memoKey,r);}
        return r;
    }
    private String correctedSentenceInner(List<List<String>> unitSets,String prev,
                                     boolean nine,String origText){
        if(unitSets.isEmpty())return null;
        // fluent as-typed sentence: never correct, skip resync sets
        List<String> first=unitSets.get(0);
        boolean firstLegal=true;
        for(String u:first)if(!LEGAL.contains(u))firstLegal=false;
        double origScore=-1e17;
        if(firstLegal&&first.size()>1){
            Object[] o=scoreSyllableSeq(first,prev);
            if(o!=null){origScore=(Double)o[1];
                if(origScore/first.size()>-4.2)return null;}
        }
        String best=null; double bestScore=-1e18;
        double[] setScore=new double[unitSets.size()];
        Arrays.fill(setScore,-1e17);
        for(int si=0;si<unitSets.size();si++){
            Object[] r=correctedSentenceOne(unitSets.get(si),prev,nine,origText,false);
            if(r!=null){setScore[si]=(Double)r[1];
                if((Double)r[1]>bestScore){bestScore=(Double)r[1]; best=(String)r[0];}}
        }
        // 2 damaged syllables: pair-edit only on 3 best segmentations
        Integer[] so=new Integer[unitSets.size()];
        for(int i=0;i<so.length;i++)so[i]=i;
        Arrays.sort(so,(a,b)->Double.compare(setScore[b],setScore[a]));
        for(int t=0;t<Math.min(3,so.length);t++){
            Object[] r=correctedSentenceOne(unitSets.get(so[t]),prev,nine,origText,true);
            if(r!=null&&(Double)r[1]>bestScore){
                bestScore=(Double)r[1]; best=(String)r[0];
            }
        }
        // Extreme fallback trigger (user spec): only when tier-1
        // result is poor by measurable signals -- unsegmentable
        // residue >=3 letters or >=20% input, low confidence
        // (score/syllable < -6), or no tier-1 correction at all;
        // length guard >=6 letters. Correct fluent typing already
        // returned above, so it can never trigger.
        if(!nine){
            String raw=String.join("",first);
            int residue=0;
            for(String u:first)if(!LEGAL.contains(u))residue+=u.length();
            double perSyl=first.isEmpty()?-99:origScore/first.size();
            String reason=null;
            if(raw.length()>=6&&raw.length()<=40){
                if(residue>=3||(raw.length()>0&&residue*5>=raw.length()))reason="residue="+residue;
                else if(origScore>-1e16&&perSyl<-6.0)reason="lowconf="+String.format("%.1f",perSyl);
                else if(best==null)reason="tier1-none";
            }
            if(reason!=null){
                lastExtremeTrigger=reason+" raw="+raw;
                Object[] r=correctedByBeam(raw,prev,origText);
                // replace tier-1 only on clear margin
                if(r!=null&&(Double)r[1]>bestScore+2.0){
                    bestScore=(Double)r[1]; best=(String)r[0];
                }
            }
        }
        if(best!=null&&origScore>-1e16
           &&bestScore-CORRECT_PENALTY<=origScore+CORRECT_MARGIN)return null;
        return best;
    }
    /** Insert corrected sentence just before the as-typed decode
     *  entry, so personal phrases / exact matches in the front
     *  block keep their priority over a correction. */
    private static void insertCorrected(LinkedHashMap<String,Cand> cand,
            String fixed,int consumed,String decodeText){
        insertCorrected(cand,fixed,consumed,decodeText,false);
    }
    /** afterExact: typed pinyin has an exact lexicon word (shezhi=
     *  设置） -- a missing-letter guess （甚至 shen zhi) must never
     *  outrank the exact typed match; it goes right after it. */
    private static void insertCorrected(LinkedHashMap<String,Cand> cand,
            String fixed,int consumed,String decodeText,boolean afterExact){
        if(fixed==null||cand.containsKey(fixed))return;
        LinkedHashMap<String,Cand> out=new LinkedHashMap<>();
        boolean placed=false;
        for(Map.Entry<String,Cand> e:cand.entrySet()){
            if(!placed&&!afterExact&&e.getKey().equals(decodeText)){
                out.put(fixed,new Cand(fixed,consumed)); placed=true;
            }
            out.put(e.getKey(),e.getValue());
            if(!placed&&afterExact&&e.getKey().equals(decodeText)){
                out.put(fixed,new Cand(fixed,consumed)); placed=true;
            }
        }
        if(!placed){
            LinkedHashMap<String,Cand> head=new LinkedHashMap<>();
            head.put(fixed,new Cand(fixed,consumed));
            head.putAll(out); out=head;
        }
        cand.clear(); cand.putAll(out);
    }
    private Object[] correctedSentenceOne(List<String> units,String prev,
                                     boolean nine,String origText,boolean allowPair){
        if(units==null||units.isEmpty()||units.size()>16)return null;
        boolean hasIllegal=false;
        for(String u:units)if(!LEGAL.contains(u))hasIllegal=true;
        // single short unit = still typing / jianpin territory: only
        // a clearly illegal 4+ letter unit (xang) may correct alone
        if(units.size()==1&&!(hasIllegal&&units.get(0).length()>=4))
            return null;
        double origScore=-1e17;
        if(!hasIllegal){
            Object[] o=scoreSyllableSeq(units,prev);
            if(o!=null)origScore=(Double)o[1];
            // perf gate: a fluent as-typed sentence (measured
            // correct sentences score above -4.4/syllable, dropped-
            // letter ones below) skips neighbor generation entirely,
            // so fast typing of correct text pays ~nothing
            if(origScore/units.size()>-4.2)return null;
        }
        String bestText=null; double bestScore=-1e17;
        // per-position best single-edit score: beam for 2 damaged
        // syllables (user scope: up to 2 syllables x 2 letters)
        double[] posBest=new double[units.size()];
        Arrays.fill(posBest,-1e17);
        for(int i=0;i<units.size();i++){
            for(String nb:insertionNeighbors(units.get(i),nine)){
                List<String> seq=new ArrayList<>(units);
                seq.set(i,nb);
                Object[] r=scoreSyllableSeq(seq,prev);
                if(r==null)continue;
                String text=(String)r[0]; double sc=(Double)r[1];
                if(sc>posBest[i])posBest[i]=sc;
                if(text.equals(origText))continue;
                if(sc>bestScore){bestScore=sc;bestText=text;}
            }
        }
        // two damaged syllables: pair the 3 most promising positions,
        // top-6 neighbors each (108 rescoring max, async + memo)
        if(allowPair&&units.size()>=4){
            Integer[] order=new Integer[units.size()];
            for(int i=0;i<order.length;i++)order[i]=i;
            Arrays.sort(order,(a,b)->Double.compare(posBest[b],posBest[a]));
            int np=Math.min(4,order.length);
            for(int a=0;a<np;a++)for(int b=a+1;b<np;b++){
                int i=order[a],j=order[b];
                List<String> ni=insertionNeighbors(units.get(i),nine);
                List<String> nj=insertionNeighbors(units.get(j),nine);
                for(int x=0;x<Math.min(8,ni.size());x++)
                for(int y=0;y<Math.min(8,nj.size());y++){
                    List<String> seq=new ArrayList<>(units);
                    seq.set(i,ni.get(x)); seq.set(j,nj.get(y));
                    Object[] r=scoreSyllableSeq(seq,prev);
                    if(r==null)continue;
                    String text=(String)r[0]; double sc=(Double)r[1];
                    if(text.equals(origText))continue;
                    if(sc>bestScore){bestScore=sc;bestText=text;}
                }
            }
        }
        if(bestText==null)return null;
        if(hasIllegal){
            // as-typed does not decode as a sentence: accept the
            // best correction when it is a plausible sentence
            // (avg score per syllable not deep-negative junk)
            return bestScore/units.size()>-14.0
                ?new Object[]{bestText,bestScore}:null;
        }
        return bestScore-CORRECT_PENALTY>origScore+CORRECT_MARGIN
            ?new Object[]{bestText,bestScore}:null;
    }

    /** Beam resync (v2.7.22): segmentation DP over raw pinyin where
     *  a chunk may map to a legal syllable 1-2 inserted letters away
     *  (damaged syllable), edit budget 4 / max 2 damaged primary,
     *  extreme fallback budget 6 / max 4 damaged -- only reached
     *  when as-typed decode is not fluent, so normal typing pays
     *  nothing. Beam 24, whole-sentence rescoring of finalists. */
    public static volatile String lastExtremeTrigger="";
    private Object[] correctedByBeam(String py,String prev,String origText){
        int n=py.length();
        // state: {seq(List<String>), score(Double), edits(Integer), damaged(Integer)}
        List<Object[]>[] dp=new List[n+1];
        for(int i=0;i<=n;i++)dp[i]=new ArrayList<>();
        dp[0].add(new Object[]{new ArrayList<String>(),0.0,0,0});
        for(int i=0;i<n;i++){
            if(dp[i].isEmpty())continue;
            dp[i].sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
            if(dp[i].size()>48)dp[i]=new ArrayList<>(dp[i].subList(0,48));
            for(Object[] st:dp[i]){
                List<String> seq=(List<String>)st[0];
                double sc=(Double)st[1]; int edits=(Integer)st[2],dmg=(Integer)st[3];
                for(int j=i+1;j<=Math.min(n,i+6);j++){
                    String chunk=py.substring(i,j);
                    if(LEGAL.contains(chunk)){
                        List<String> ns=new ArrayList<>(seq); ns.add(chunk);
                        dp[j].add(new Object[]{ns,sc+syllableBest(chunk)*0.3-1.0,edits,dmg});
                    }
                    if(chunk.length()>=2&&chunk.length()<=4&&dmg<4){
                        for(String nb:insertionNeighbors(chunk,false)){
                            int ed=nb.length()-chunk.length();
                            if(ed<=0||edits+ed>6)continue;
                            List<String> ns=new ArrayList<>(seq); ns.add(nb);
                            dp[j].add(new Object[]{ns,
                                sc+syllableBest(nb)*0.3-1.0-1.2*ed,edits+ed,dmg+1});
                        }
                    }
                }
            }
        }
        if(dp[n].isEmpty())return null;
        dp[n].sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        String best=null; double bestScore=-1e17;
        Set<String> seen=new HashSet<>();
        int tried=0;
        for(Object[] st:dp[n]){
            if(tried>=48)break;
            List<String> seq=(List<String>)st[0];
            if((Integer)st[3]==0)continue;
            if(!seen.add(String.join("'",seq)))continue;
            tried++;
            Object[] r=scoreSyllableSeq(seq,prev);
            if(r==null)continue;
            String text=(String)r[0]; double sc=(Double)r[1]-1.5*(Integer)st[2];
            if(text.equals(origText))continue;
            if(sc>bestScore){bestScore=sc;best=text;}
        }
        return best==null?null:new Object[]{best,bestScore};
    }
    /** Legal-only segmentation (longer syllables preferred), or null. */
    private static List<String> segmentLegal(String py){
        int n=py.length();
        if(n==0)return new ArrayList<>();
        double[] dp=new double[n+1]; Arrays.fill(dp,1e18); dp[0]=0;
        int[] back=new int[n+1];
        for(int i=0;i<n;i++){
            if(dp[i]>1e17)continue;
            for(int j=i+1;j<=Math.min(n,i+6);j++){
                if(!LEGAL.contains(py.substring(i,j)))continue;
                double c=-(j-i)*(j-i);
                if(dp[i]+c<dp[j]){dp[j]=dp[i]+c;back[j]=i;}
            }
        }
        if(dp[n]>1e17)return null;
        LinkedList<String> out=new LinkedList<>();
        for(int j=n;j>0;j=back[j])out.addFirst(py.substring(back[j],j));
        return out;
    }
    /** Unit sets for correction when the as-typed input does not
     *  decode: every way to keep ONE illegal chunk whole with legal
     *  syllables around it (wo'xang'ni and wo'x'ang'ni both), since
     *  only whole-sentence scoring can tell which cut was meant. */
    private static List<List<String>> segmentUnitsWithIllegal(String py){
        List<List<String>> sets=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        int n=py.length();
        for(int i=0;i<n;i++)for(int j=i+1;j<=Math.min(n,i+5);j++){
            String chunk=py.substring(i,j);
            if(LEGAL.contains(chunk))continue;
            List<String> pre=segmentLegal(py.substring(0,i));
            List<String> suf=segmentLegal(py.substring(j));
            if(pre==null||suf==null)continue;
            List<String> units=new ArrayList<>(pre);
            units.add(chunk); units.addAll(suf);
            if(seen.add(String.join("'",units)))sets.add(units);
        }
        if(sets.isEmpty())sets.add(Arrays.asList(py));
        return sets;
    }
    /** Resync sets (v2.7.22): damaged syllable may itself be legal
     *  （想->下） or merge with neighbours, cascading wrong cuts
     *  （今天->警惕啊）. Every chunk of 2-4 letters kept whole with
     *  legal syllables around it; whole-sentence scoring decides.
     *  Only run when as-typed decode is not fluent (see Inner). */
    private static List<List<String>> segmentUnitsDamaged(String py){
        List<List<String>> sets=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        int n=py.length();
        for(int i=0;i<n;i++)for(int j=i+2;j<=Math.min(n,i+4);j++){
            List<String> pre=segmentLegal(py.substring(0,i));
            List<String> suf=segmentLegal(py.substring(j));
            if(pre==null||suf==null)continue;
            List<String> units=new ArrayList<>(pre);
            units.add(py.substring(i,j)); units.addAll(suf);
            if(seen.add(String.join("'",units)))sets.add(units);
        }
        return sets;
    }
    public void setHotwords(Collection<String> h){hotwords.clear();if(h!=null)hotwords.addAll(h);clearDecodeCache();}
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
        r.close();bigram=m;bigramNext=nxt;clearDecodeCache();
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
        BufferedReader r=new BufferedReader(new InputStreamReader(new GZIPInputStream(gz),"UTF-8"),1<<16);
        String line;
        Map<String,String> intern=new HashMap<>();
        while((line=r.readLine())!=null){
            int t1=line.indexOf('\t'); if(t1<0)continue;
            int t2=line.indexOf('\t',t1+1); if(t2<0)continue;
            String sylStr=line.substring(t1+1,t2);
            String[] sy=sylStr.split(" ");
            for(int i=0;i<sy.length;i++){
                String in=intern.get(sy[i]);
                if(in==null){intern.put(sy[i],sy[i]);}else sy[i]=in;
            }
            Entry e=new Entry(line.substring(0,t1),sy,
                Double.parseDouble(line.substring(t2+1)));
            py.computeIfAbsent(e.py,k->new ArrayList<>()).add(e);
            word.putIfAbsent(e.word,e);
            for(String x:sy) syl.add(x);
        }
        r.close();
        addExtra(py,word,syl);
        addPolyphones(py,word,syl);
        for(List<Entry> l:py.values()) l.sort((a,b)->Double.compare(b.score+commonBoost(b.word),a.score+commonBoost(a.word)));
        // atomic publish: UI queries never see a half-built lexicon
        byPy=py; byWord=word; syllables=syl;
        synchronized(this){byFuzzy=null;byInitials=null;byCode=null;byInitials9=null;clearDecodeCache();strokeCodeByChar=null;neighborCache.clear();}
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
        "额度 e du -9.8","很好 hen hao -6.8","明天 ming tian -6.8","天气 tian qi -7.2","上班 shang ban -7.2","地 de -8.5","校长 xiao zhang -7.2","超市 chao shi -6.9","拼音 pin yin -7.6","隐私 yin si -7.8",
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
        // v2.7.7: common words the lexicon frequency cap dropped
        // （组词 jieba freq 3) + polyphonic-word readings; also in the
        // rebuilt lexicon file, repeated here so an older downloaded
        // lexicon cannot lose them
        "组词 zu ci -8.6","造句 zao ju -8.6","弹出 tan chu -8.4","弹出来 tan chu lai -8.6",
        "导弹 dao dan -8.4","词库 ci ku -8.6","字库 zi ku -9.0","热词 re ci -9.0",
        "选字 xuan zi -9.0","重选 chong xuan -9.0","高亮 gao liang -8.8",
        "候选词 hou xuan ci -9.0","候选字 hou xuan zi -9.0","验证码 yan zheng ma -8.4",
        "扫码 sao ma -8.6","收货 shou huo -8.6","邮箱 you xiang -8.2","后缀 hou zhui -9.2",
        "单字 dan zi -9.0","多音字 duo yin zi -9.0",
        "中华人民共和国 zhong hua ren min gong he guo -7.6","全国人民代表大会 quan guo ren min dai biao da hui -7.6",
        "全国人大常委会 quan guo ren da chang wei hui -7.6","最高人民检察院 zui gao ren min jian cha yuan -7.6",
        "最高人民法院 zui gao ren min fa yuan -9.2","中国人民解放军 zhong guo ren min jie fang jun -7.6",
        "第二次世界大战 di er ci shi jie da zhan -7.6","第一次世界大战 di yi ci shi jie da zhan -7.6",
        "中央军事委员会 zhong yang jun shi wei yuan hui -7.6","联合国教科文组织 lian he guo jiao ke wen zu zhi -7.6",
        "中国人民政治协商会议 zhong guo ren min zheng zhi xie shang hui yi -7.6","上海证券交易所 shang hai zheng quan jiao yi suo -7.6",
        "澳门特别行政区 ao men te bie xing zheng qu -7.6","香港特别行政区 xiang gang te bie xing zheng qu -7.6",
        "中共中央政治局 zhong gong zhong yang zheng zhi ju -7.6","抗日民族统一战线 kang ri min zu tong yi zhan xian -7.6",
        "马克思列宁主义 ma ke si lie ning zhu yi -7.6","新民主主义革命 xin min zhu zhu yi ge ming -7.6",
        "人民英雄纪念碑 ren min ying xiong ji nian bei -7.6","中华人民共和国宪法 zhong hua ren min gong he guo xian fa -7.6",
        "中华人民共和国国务院 zhong hua ren min gong he guo guo wu yuan -7.6",
        // v2.7.10 jianpin: common words/phrases the corpus lexicon
        // misses （中国人） or underweights （谢谢/你好）; in code so a
        // downloaded older lexicon cannot lose them. 谢谢你 already
        // above (-7.2): 996 / xxn must reach it.
        "中国人 zhong guo ren -7.4","谢谢 xie xie -7.6","你好 ni hao -7.4",
        "明天 ming tian -7.8","朋友 peng you -7.6","谢谢大家 xie xie da jia -8.2",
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

    /** All readings of every polyphonic single character in the
     *  lexicon (pypinyin heteronym, MIT; filtered to the 406 legal
     *  syllables), format char:reading1,reading2,... in reading-
     *  frequency order. v2.7.7 field bug: the lexicon carried one
     *  reading per character （弹 only dan), so tan never offered 弹
     *  and 弹出来 could not be typed. The rebuilt lexicon file now
     *  carries all readings too; this table guarantees them even if
     *  an older downloaded lexicon (Updater filesDir) overrides the
     *  bundled one. Index is by pinyin, so readings never overwrite
     *  each other. */
    private static final String POLY=
        "了:le,liao 是:shi,ti 和:he,hu,huo 有:you,wei 他:ta,tuo 不:bu,fou,fu 的:de,di 也:ye,yi 年:nian,ning 说:shuo,shui,yue "+
        "都:dou,du 着:zhe,zhao,zhuo 地:di,de 还:hai,huan,fu 大:da,dai,tai 而:er,neng 之:zhi,zhu 以:yi,si 得:de,dei "+
        "她:ta,jie,chi 个:ge,gan 将:jiang,qiang 那:na,nuo,nei,ne,nai 但:dan,tan,yan 从:cong,zong 月:yue,ru 把:ba,pa "+
        "被:bei,bi,pi 于:yu,wei,xu 可:ke,ge 能:neng,tai,nai,xiong 会:hui,kuai 或:huo,yu 由:you,yao 已:yi,si 其:qi,ji "+
        "给:gei,ji 前:qian,jian 它:ta,tuo,yi 最:zui,cuo 见:jian,xian 才:cai,zai 便:bian,pian 没:mei,mo,me 内:nei,na,rui "+
        "听:ting,yin,yi 事:shi,zi 号:hao,xiao 至:zhi,die 无:wu,mo 家:jia,jie,gu 长:zhang,chang 市:shi,fu 吃:chi,qi 比:bi,pi "+
        "副:fu,pi 省:sheng,xing,xian 万:wan,mo 曾:ceng,zeng 呢:ne,ni 达:da,ti,ta 女:nv,ru 路:lu,luo 约:yue,yao 称:cheng,chen "+
        "属:shu,zhu 谁:shui,shei 受:shou,dao 吧:ba,pa 占:zhan,tie 区:qu,ou 太:tai,ta 南:nan,na 共:gong,hong "+
        "行:xing,hang,heng 派:pai,mai,bai,pa 啊:a,e 找:zhao,hua 均:jun,yun 种:zhong,chong 干:gan,an 王:wang,yu 次:ci,zi "+
        "些:xie,suo 强:qiang,jiang 既:ji,xi 若:ruo,re 台:tai,yi,si 任:ren,lin 除:chu,zhu,shu 位:wei,li 明:ming,meng "+
        "越:yue,huo 身:shen,juan 重:zhong,chong,tong 声:sheng,qing 儿:er,ren 红:hong,gong 朝:chao,zhao,zhu 部:bu,pou "+
        "方:fang,pang,wang,feng 完:wan,kuan 涓:juan,yuan,xuan 式:shi,te 白:bai,bo 仅:jin,fu,nu 哪:na,ne,nuo,nai,nie,nei "+
        "平:ping,pian,bing,beng 转:zhuan,zhuai 跑:pao,bo 穿:chuan,yuan 众:zhong,yin 么:me,yao,mo,ma 怕:pa,bo 信:xin,shen "+
        "石:shi,dan 数:shu,shuo 亲:qin,qing 传:chuan,zhuan 接:jie,xie,sha,cha 且:qie,ju,cu 提:ti,di,chi,shi 系:xi,ji "+
        "喝:he,ye,kai 车:che,ju 离:li,chi 言:yan,yin 体:ti,ben,cui 呀:ya,xia 令:ling,lian 足:zu,ju 合:he,ge 刀:dao,diao "+
        "需:xu,nuo,ru,ruan 居:ju,ji 呈:cheng,kuang 眼:yan,wen 藏:cang,zang 落:luo,la,lao 土:tu,du,cha 率:lv,shuai,lve "+
        "古:gu,ku 跳:tiao,diao,tao 某:mou,mei 惊:jing,liang 搞:gao,qiao,kao 六:liu,lu 掉:diao,nuo 立:li,wei 承:cheng,zheng "+
        "半:ban,pan 活:huo,guo 余:yu,tu,xu 似:shi,si 调:diao,tiao 吴:wu,tun 英:ying,yang 血:xue,xie 治:zhi,chi 喜:xi,chi "+
        "游:you,liu 差:cha,chai,ci,cuo,jie 姓:xing,sheng 朱:zhu,shu 刺:ci,qi 化:hua,huo 浜:bang,bin 底:di,de 洞:dong,tong "+
        "机:ji,wei 色:se,shai 阿:a,e 块:kuai,yue 封:feng,bian 觉:jue,jiao 团:tuan,qiu 肉:rou,ru 期:qi,ji 敌:di,hua "+
        "件:jian,mou 脚:jiao,jue 房:fang,pang 殑:qing,jing 食:shi,si,yi 句:ju,gou,qu 胜:sheng,xing,qing 斗:dou,zhu "+
        "著:zhu,zhuo,chu,zhao,zhe 片:pian,pan 奔:ben,fen 抱:bao,pao,pou 拍:pai,bo 降:jiang,xiang 员:yuan,yun 解:jie,xie "+
        "草:cao,zao 单:dan,chan,shan 吨:dun,tun 弄:nong,long 列:lie,li 厂:chang,han,yan,an 暖:nuan,xuan 感:gan,han "+
        "追:zhui,dui,tui 读:du,dou 青:qing,jing 投:tou,dou 寺:si,shi 尚:shang,chang 末:mo,me 港:gang,hong 包:bao,pao,fu "+
        "司:si,ci 卷:juan,quan,gun,jun 旁:pang,peng,beng,bang 夏:xia,jia 招:zhao,qiao,shao 冒:mao,mo 族:zu,sou,cou,zou "+
        "硬:ying,geng 冷:leng,ling 假:jia,jie,xia,ge 御:yu,ya 度:du,duo,zhai 熟:shu,shou 射:she,ye,yi 乃:nai,ai "+
        "垸:yuan,huan 咱:zan,za 支:zhi,qi 苦:ku,gu,hu 奇:qi,ji,ai,yi 喊:han,kan,jian 份:fen,bin 广:guang,yan,an "+
        "坏:huai,pi,pei 叶:ye,xie 弹:dan,tan 扑:pu,pi 赶:gan,qian 果:guo,luo,guan 抬:tai,chi 齐:qi,ji 卒:zu,cu,cui "+
        "哩:li,mai,ying 客:ke,qia 折:zhe,she,ti 呆:dai,bao,ai 毒:du,dai 泥:ni,nie,ning 味:wei,mei 横:heng,guang,huang "+
        "倍:bei,pei 汗:han,gan 耳:er,reng 格:ge,luo,he 核:he,hu,gai,kai 盖:gai,ge 寨:zhai,se,qian 吓:xia,he,ha "+
        "乘:cheng,sheng 叹:tan,yi,you 祭:ji,zhai 屽:han,an 僭:jian,zen 斯:si,shi 汤:tang,shang 精:jing,qing 岂:qi,kai "+
        "奏:zou,cou 圣:sheng,ku 插:cha,zha 僧:seng,ceng 烟:yan,yin 超:chao,tiao 隔:ge,rong,ji 排:pai,bai 皇:huang,wang "+
        "脱:tuo,tui 波:bo,bei,bi 告:gao,ju,gu 绿:lv,lu 乐:le,yue 失:shi,yi 害:hai,he 致:zhi,zhui 丁:ding,zheng 炮:pao,bao "+
        "咬:yao,jiao 侧:ce,ze,zhai 寻:xun,xin 角:jiao,jue,lu,gu 哦:o,e 遇:yu,yong,ou 澶:chan,dan,zhan 谷:gu,lu,yu 印:yin,yi "+
        "拖:tuo,chi 查:cha,zha,chai 灯:deng,ding 抗:kang,gang 兄:xiong,kuang 百:bai,bo,mo 移:yi,chi 呼:hu,xiao,xu,he,xia "+
        "般:ban,pan,bo 盛:sheng,cheng 幺:yao,mi 吾:wu,yu,ya 弟:di,ti,tui 拱:gong,ju 洗:xi,xian 劲:jin,jing 恶:e,wu "+
        "术:shu,zhu 涔:cen,qian,zan 棣:di,ti,dai 搭:da,ta 扶:fu,pu 脉:mai,mo 佛:fu,fo,bo,bi 穴:xue,jue 虫:chong,hui 莫:mo,mu "+
        "价:jia,jie 造:zao,cao 登:deng,de 增:zeng,ceng 戏:xi,hu 鸟:niao,diao 切:qie,qi 踢:ti,die 卡:ka,qia 塔:ta,da 母:mu,wu "+
        "滑:hua,gu 沙:sha,suo 鍦:shi,she 扎:zha,za 许:xu,hu 捧:peng,feng 塞:sai,se 震:zhen,shen 尾:wei,yi 混:hun,gun,kun "+
        "累:lei,lv,lie 夹:jia,ga 搬:ban,su 跨:kua,ku 施:shi,yi 浅:qian,jian 参:can,cen,shen 斜:xie,xia,cha,ye "+
        "挑:tiao,tao,diao 露:lu,lou 注:zhu,zhou 温:wen,yun 识:shi,zhi 醒:xing,cheng,jing 例:li,lie 番:fan,pan,bo,po,pi "+
        "校:xiao,jiao,qiao 透:tou,shu 蓝:lan,la 薄:bao,bo,bu 狼:lang,hang 附:fu,bu 圈:quan,juan 容:rong,yong 思:si,sai "+
        "拔:ba,bo,bie,fa,bei 顿:dun,du 俺:an,yan 氏:shi,zhi,jing 歇:xie,ya 划:hua,guo,huai 俩:lia,liang 妖:yao,jiao "+
        "缺:que,kui 税:shui,tuo,tui,tuan 哈:ha,he,ta,sha 妃:fei,pei 堆:dui,zui 抵:di,zhi,qi 限:xian,wen 积:ji,zhi "+
        "蛇:she,yi,tuo,chi 呵:he,ha,a,ke,huo 埋:mai,man 探:tan,xian 垂:chui,zhui 幅:fu,bi 休:xiu,xu 矣:yi,xian 握:wo,ou "+
        "涌:yong,chong 抹:mo,ma 亡:wang,wu 冰:bing,ning 娶:qu,ju,shu 杂:za,duo 跌:die,tu 陆:lu,liu 搜:sou,xiao,shao "+
        "助:zhu,chu 鏉:shou,sou 壳:ke,qiao 租:zu,ju 奥:ao,yu,you 剅:lou,dou 缩:suo,su 巨:ju,qu 己:ji,qi 景:jing,ying "+
        "邪:xie,ya,ye,xu,she 盯:ding,cheng 净:jing,cheng 怀:huai,fu 担:dan,jie 园:yuan,wan 趁:chen,zhen,nian 猫:mao,miao "+
        "贾:jia,gu 肩:jian,xian 颈:jing,geng 榜:bang,beng,pang,peng 祝:zhu,zhou,chu 赚:zhuan,zuan 零:ling,lian 臭:chou,xiu "+
        "摩:mo,ma,mi 勒:lei,le 鹿:lu,lv 童:tong,zhong 宁:ning,zhu 免:mian,wen,wan 娃:wa,gui 尿:niao,sui 筋:jin,qian "+
        "拆:chai,che,chi,ca 狂:kuang,jue 肥:fei,bi 瀹:yue,yao 阻:zu,zhu 铅:qian,yan 堤:di,ti,shi,wei 寰:huan,xian "+
        "灌:guan,huan 盼:pan,fen 臂:bi,bei 埃:ai,zhi 颤:chan,zhan 液:ye,shi 槽:cao,zao 鏃:zu,chuo 察:cha,cui 窗:chuang,cong "+
        "款:kuan,xin 哨:shao,sao,xiao 辟:pi,bi,mi 洋:yang,xiang 辨:bian,ban,pian 柴:chai,ci,zhai,zi 湪:tuan,nuan "+
        "典:dian,tian 狠:hen,yan,ken,hang 惹:re,ruo 伯:bo,bai,mo,ba 庄:zhuang,peng 爆:bao,bo 祖:zu,jie 亏:kui,yu 鞋:xie,wa "+
        "珞:luo,li 伴:ban,pan 召:zhao,shao 仇:chou,qiu,ju 砌:qi,qie 乾:qian,gan 卵:luan,kun 胖:pang,pan 幕:mu,man "+
        "押:ya,xia,jia 桃:tao,tiao,zhao 堡:bao,bu,pu 扁:bian,pian 舍:she,shi 喀:ka,ke 野:ye,shu 檐:yan,dan 枝:zhi,qi "+
        "淡:dan,yan,tan 涂:tu,chu,ye 坑:keng,kang 庵:an,yan,e 俊:jun,shun,dun 削:xue,xiao,qiao,shao 咋:za,ze,zha 籍:ji,jie "+
        "肺:fei,pei 拾:shi,she,jie 怨:yuan,yun 抄:chao,suo 虾:xia,ha 磷:lin,ling 填:tian,chen,zhen 粘:zhan,nian "+
        "沈:shen,chen,tan 扭:niu,chou,zhou 傛:yong,rong 允:yun,yuan 溪:xi,qi 炕:kang,hang 掘:jue,ku 袍:pao,bao 汪:wang,hong "+
        "淑:shu,chu 姐:jie,ju,xu,zu 濂:lian,xian 兑:dui,rui,duo 焦:jiao,qiao 爪:zhao,zhua 蹲:dun,zun,cun,cuan,qun "+
        "耐:nai,neng 堝:guo,wo 池:chi,tuo,che 舌:she,gua 杭:hang,kang 册:ce,zha 鏂:ou,kou 卞:bian,pan 蔡:cai,sa,ca "+
        "砰:peng,ping 墨:mo,mei 激:ji,jiao 革:ge,ji 踩:cai,kui 什:shen,shi 筒:tong,dong 胆:dan,tan,da 牢:lao,lou 湴:ban,pan "+
        "谜:mi,mei 拌:ban,pan 堵:du,zhe 繁:fan,po,pan 腔:qiang,kong 仰:yang,ang 棋:qi,ji 撰:zhuan,xuan,suan 棍:gun,hun,ao "+
        "愁:chou,qiao,jiu 漆:qi,qie 遗:yi,wei 赦:she,ce 羽:yu,hu 陀:tuo,duo 魦:sha,suo 疑:yi,ning 拽:zhuai,ye "+
        "扒:ba,pa,bai,bie 泛:fan,feng,fa 技:ji,qi 粥:zhou,yu 苕:shao,tiao 郢:ying,cheng 吞:tun,tian 嗗:wa,gu 倚:yi,ji "+
        "耶:ye,xie 拼:pin,bing 服:fu,bi,bo 咽:yan,ye,yuan 盒:he,an 控:kong,qiang 揭:jie,qi,he 予:yu,zhu 梢:shao,xiao,sao "+
        "隋:sui,duo,tuo 娜:na,nuo 模:mo,mu 吵:chao,miao 哇:wa,gui,hua 荒:huang,kang 潵:sa,san 援:yuan,huan "+
        "彭:peng,pang,bang 洒:sa,xi,xian,sen,cui,xun 枯:ku,gu 硅:gui,he 沾:zhan,tian,dian,chan 泄:xie,yi 剥:bo,bao,pu "+
        "秘:mi,bi,bie 鎯:lang,luo 凿:zao,zuo 捐:juan,yuan 勿:wu,mo 否:fou,pi 董:dong,zhong 鼎:ding,zhen 逢:feng,peng,pang "+
        "扮:ban,fen,huo 碱:jian,xian 逐:zhu,di,zhou,tun 串:chuan,guan,quan 泊:po,bo 示:shi,qi,zhi 闂:hong,xiang,juan "+
        "拚:pan,bian,fen,fan,pin 乙:yi,jue 浩:hao,gao,ge 屏:ping,bing 氣:qi,xi 鑰:yao,yue 嵌:qian,han,kan 倘:tang,chang "+
        "胶:jiao,xiao 渠:qu,ju 逛:guang,kuang 迫:po,pai 奸:jian,gan 偅:zhong,chong,tong 熙:xi,yi 霍:huo,he,suo 撕:si,xi "+
        "虹:hong,jiang,gong 豫:yu,xie,shu 棱:leng,ling,cheng 宅:zhai,che,du 龟:gui,jun,qiu 斡:wo,guan 潭:tan,xun,yin,dan "+
        "脾:pi,pai,bi 撮:cuo,zuo,zui,zuan,chua 唇:chun,zhen 幸:xing,nie 煨:wei,yu 貌:mao,mo 枕:zhen,chen 宿:su,xiu,qi "+
        "尺:chi,che 禅:chan,shan 拂:fu,bi,pi,fei 敕:chi,sou 扛:kang,gang 幼:you,yao 咀:ju,zui 析:xi,si 杜:du,tu 傝:tan,ta "+
        "衰:shuai,suo,cui 焉:yan,yi 鎬:hao,gao 棵:ke,kuan 聊:liao,liu 咦:yi,xi 屯:tun,zhun 甘:gan,han 汁:zhi,xie,shi "+
        "邓:deng,shan 噢:o,yu,ao 伽:ga,jia,qie 卜:bo,bu,pu 霸:ba,po 巡:xun,yan,shun 盟:meng,ming 咳:ke,hai,gai 涉:she,die "+
        "窖:jiao,zao 售:shou,shu 荤:hun,xun 箢:yuan,wan 藉:ji,jie 徙:xi,si 嚼:jue,jiao 卤:lu,xi 揖:yi,ji 昆:kun,hun 逾:yu,dou "+
        "堪:kan,chen 适:shi,kuo 噷:xin,hen 滇:dian,tian,zhen 促:cu,chuo 繀:sui,cui 彦:yan,pan 醋:cu,zuo 耙:ba,pa "+
        "剿:jiao,chao 閬:lang,liang 暴:bao,pu,bo 捷:jie,qie,cha 炎:yan,tan 姥:lao,mu 陶:tao,yao,dao 羹:geng,lang 硫:liu,chu "+
        "簿:bu,bo 唬:hu,xiao,guo,xia,hao 塌:ta,da 捆:kun,hun 勭:tong,dong 彬:bin,ban 葱:cong,chuang 捎:shao,xiao,qiao "+
        "皖:wan,huan 杉:shan,sha 墮:duo,hui 挟:xie,jia 鐜:dui,dun 俞:yu,shu 堕:duo,hui 蒿:hao,gao 碟:die,she 栖:qi,xi "+
        "兔:tu,chan 莎:sha,suo,sui 澳:ao,yu 拴:shuan,quan 盾:dun,shun,yun 勤:qin,qi 择:ze,zhai 帕:pa,mo 嶄:zhan,chan "+
        "研:yan,xing 枉:wang,kuang 娉:ping,pin 柜:gui,ju 邑:yi,e 雇:gu,hu 滋:zi,ci,xuan 芒:mang,huang,wang 艾:ai,yi 凹:ao,wa "+
        "菑:zai,zi 畜:chu,xu 禰:mi,ni,xian 扳:ban,pan 育:yu,zhou,yo 鞘:qiao,shao 虑:lv,bi 佷:hen,heng 冯:feng,ping "+
        "丞:cheng,sheng,zheng 搓:cuo,chai 卑:bei,bi,pi,ban 磅:bang,pang 殷:yin,yan 趟:tang,zheng,cheng 庶:shu,zhu,zhe "+
        "腊:la,xi 映:ying,yang 獾:huan,quan 匪:fei,fen 餐:can,sun 澄:cheng,deng 挎:kua,ku,kou 癌:ai,yan 隶:li,dai,yi,di "+
        "澹:dan,tan,shan 刨:pao,bao 仿:fang,pang 吟:yin,jin 眠:mian,min 蕃:fan,bo,pi 邢:xing,geng 檀:tan,shan 芥:jie,gai "+
        "蒲:pu,bo 猎:lie,xi,que 忒:te,tui 捻:nian,nie 耗:hao,mao 乍:zha,zuo 棰:chui,duo 滀:chu,xu 屈:qu,jue,que,ju "+
        "昂:ang,yang 币:bi,yin 赫:he,shi 祠:ci,si 巷:xiang,hang 呰:zi,ci,ji,xi 潘:pan,bo,fan 褪:tui,tun 浸:jin,qin "+
        "踁:jing,keng 嗔:chen,tian 甫:fu,pu 簨:sun,zhuan 扰:rao,you 拎:lin,ling 捶:chui,duo 詹:zhan,dan 湅:lian,lan "+
        "濡:ru,ruan,er,nuan,nuo 聘:pin,ping 逮:dai,di 甭:beng,qi 揣:chuai,duo,zhui,tuan 瞥:pie,bi 契:qi,xie,qie,jie "+
        "庇:bi,pi 掀:xian,hen 梭:suo,xun 拈:nian,dian 踅:xue,chi 茬:cha,chi 忓:gan,han 札:zha,ya 烛:zhu,chong 屎:shi,xi "+
        "愬:su,se 淫:yin,yan,yao 驮:tuo,duo 亨:heng,xiang,peng 苑:yuan,yu,yun 尹:yin,yun 帘:lian,chen 镐:gao,hao 兹:zi,ci "+
        "券:quan,xuan 捋:lv,luo 渴:ke,jie,kai,he 柟:nan,ran 蚌:bang,beng,pi,feng 雀:que,qiao 仔:zai,zi 蜡:la,qu,zha,ji "+
        "嚜:me,mei,ma 肆:si,ti 舒:shu,yu 蛙:wa,jue 攒:zan,cuan 橙:cheng,deng,chen 揩:kai,jia 缴:jiao,zhuo 鍖:chen,zhen "+
        "麽:mo,ma,me 於:yu,wu 嘿:hei,mo,mu 溃:kui,hui 啄:zhuo,zhou 姚:yao,tiao,tao 俸:feng,beng 殖:zhi,shi 幢:chuang,zhuang "+
        "栎:li,yue 酮:tong,dong,chong 儴:rang,xiang 络:luo,lao 斥:chi,che,zhe 迭:die,yi,da 暨:ji,jie 昔:xi,cuo 斿:you,liu "+
        "蛾:e,yi 踱:duo,chuo 撇:pie,bie 冥:ming,mian 腌:yan,a,ang 胞:bao,pao 撩:liao,lao 肢:zhi,shi 痕:hen,gen 咸:xian,jian "+
        "挫:cuo,zuo 孴:ni,yi 椎:chui,zhui 龕:kan,ke 介:jie,ge 墠:shan,chan 概:gai,gui,jie 鑴:xi,hui 奲:duo,che 呐:na,ne,nuo "+
        "括:kuo,gua 诘:ji,jie 厘:li,chan 砥:di,zhi 吱:zhi,zi,qi 咯:ge,ka,luo 悗:man,men 慎:shen,zhen 幓:shan,shen,qiao "+
        "漂:piao,biao 逗:dou,zhu,tou,qi 阮:ruan,yuan 匀:yun,jun 狄:di,ti 鍊:lian,jian 氐:di,zhi 蹄:ti,di 肋:le,lei,jin "+
        "叱:chi,hua,e 咪:mi,mie,mai 傍:bang,pang,beng,peng 濆:fen,pen 衙:ya,yu 夕:xi,yi 忔:qi,yi 纤:xian,qian 戎:rong,reng "+
        "怠:dai,yi 淌:tang,chang 钀:nie,yi 簇:cu,chuo,cou 逞:cheng,ying 佃:dian,tian 裴:pei,fei 描:miao,mao 椾:jian,zhan "+
        "姣:jiao,xiao 栫:jian,zun 淖:nao,zhao,zhuo,chuo 紵:zhu,shu 募:mu,bo 蚕:can,tian 俏:qiao,xiao 钯:ba,pa 姬:ji,yi "+
        "昧:mei,wen,mo 燥:zao,sao 汵:gan,han,cen 奋:fen,kang 褚:chu,zhe,zhu 犵:ge,he 偕:xie,jie 嗨:hai,hei 佬:lao,liao "+
        "昙:tan,yu 欑:cuan,zuan 楂:zha,cha 嗙:pang,beng,bang 恃:shi,zhi 犺:kang,gang 舂:chong,chuang,zhong 魁:kui,kuai "+
        "洁:jie,ji 柑:gan,qian 螅:xi,ci 胺:an,e 婏:fan,fu 潰:kui,xie 倭:wo,wei 嬬:ru,nou 迦:jia,xie 骸:hai,gai 熜:cong,zong "+
        "欙:lei,luo 怜:lian,ling 勺:shao,shuo,zhuo,di 泣:qi,li,se 舔:tian,tan 颯:sa,li 巳:si,yi 眽:mo,mi 轧:ya,zha,ga "+
        "戚:qi,cu 邺:ye,qiu 稽:ji,qi 嗟:jie,jue 筽:ou,wu 荃:quan,chuo 婁:lou,lv,lei 汀:ting,ding 鑲:xiang,rang 秤:cheng,ping "+
        "蟒:mang,meng 葡:pu,bei 岋:e,ji 恍:huang,guang 尉:wei,yu,yun 烙:lao,luo 隘:ai,e 嗒:da,ta 喏:nuo,re 吁:xu,yu "+
        "恁:nen,ren,nin 撲:pu,bu 溴:xiu,chou 苻:fu,pu 茧:jian,chong 柏:bai,bo 溯:su,shuo 趣:qu,cu,cou,zou 跋:ba,bei "+
        "泵:beng,pin,liu 甸:dian,tian,sheng,ying 匡:kuang,wang 呮:qi,zhi 茫:mang,huang 踹:chuai,shuan,duan,chuan "+
        "碌:lu,liu,luo 暇:xia,jia 撅:jue,gui 妗:jin,xian 帧:zhen,zheng 嬭:nai,er,ni 淳:chun,zhun 俔:qian,xian 玹:xuan,xian "+
        "窒:zhi,die 俟:qi,si 峙:zhi,shi 崚:leng,ling 闆:ban,pan 叭:ba,pa 皓:hao,hui 鎮:zhen,tian 拘:ju,gou 苞:bao,pao,biao "+
        "郝:hao,shi 槌:chui,zhui,dui 嗛:qian,xian,qie 宪:xian,xiong 央:yang,ying 惰:duo,tuo 鍩:tian,nuo 鞈:ge,sa,ta "+
        "醛:quan,chuo 佚:yi,die 敞:chang,cheng,zheng 椹:shen,zhen 遁:dun,qun,xun 唆:suo,shua 緢:miao,mao 鲌:ba,bo 齹:ci,cuo "+
        "厦:sha,xia 喙:hui,zhou 稷:ji,ze 魄:po,bo,tuo 嗽:sou,shuo,shu 朴:pu,piao,po 眰:die,zhi 苛:ke,he 吭:keng,hang "+
        "唷:yo,yu 繘:yu,jue 婄:pou,pei,bu 珩:hang,heng 拗:ao,niu,yu 浚:jun,xun,cun 戯:hu,xi 垦:ken,yin 晁:chao,zhao "+
        "氽:tun,qiu 炖:dun,tun 箐:qing,jing,qiang 拓:tuo,ta,zhi 蝶:die,tie 郃:he,xia 靡:mi,ma 培:pei,pou,pi 嶉:cui,zui "+
        "愉:yu,tou 剖:pou,po 综:zong,zeng 闟:xi,se,ta 呗:bei,bai 夐:xiong,xuan 呬:xi,chi 夯:hang,ben 摺:zhe,la,xie "+
        "敦:dun,dui,tuan,diao,dao,zhun,tun 滈:hao,xue 孛:bei,bo 洿:wu,hu 栅:zha,shan,ce 絮:xu,chu,nv,na 稠:chou,tiao,diao "+
        "蕉:jiao,qiao 嘘:xu,shi 宛:wan,yuan,yun,yu 啐:cui,zu,za,e,chuai 壇:tan,shan,dan 侗:dong,tong 橈:rao,nao "+
        "欓:dang,tang 苫:shan,tian,chan 缉:ji,qi 斺:chan,jie 栗:li,lie 沸:fei,fu 盅:zhong,chong 艿:nai,reng 鹄:gu,hu "+
        "旇:pi,bi 噶:ga,ge 倪:ni,nie 刹:sha,cha 毋:wu,mou 褶:zhe,die,xi 揍:zou,cou 伎:ji,zhi,qi 俾:bi,bei,pi 铣:xi,xian "+
        "蝎:xie,he 牟:mou,mu,mao 圜:huan,yuan 蔽:bi,bie,pie 攘:rang,ning,xiang 叨:dao,tao 呷:ga,xia,jia 濈:ji,sha 忚:xi,lie "+
        "緰:tou,xu,yu 髻:ji,jie 渥:wo,ou,wu 猓:guo,luo 蔓:man,wan 叓:shi,li 燂:tan,xun,qian 豁:huo,hua 嗖:sou,su 鐖:ji,qi "+
        "噎:ye,yi,sha 措:cuo,ze,ci 掺:can,chan,shan 涡:wo,guo 旬:xun,jun 濞:bi,pi 弁:bian,pan 炰:pao,fou 迤:yi,tuo "+
        "堥:mao,mou,wu 妞:niu,hao 湍:tuan,zhuan 睢:sui,hui,wei 哧:chi,xia,he 劾:he,kai 圩:wei,xu,yu 忕:shi,tai "+
        "摧:cui,zui,cuo 翟:di,zhai 蹚:tang,cheng 沮:ju,jian,zu 跛:bo,bi,po 亥:hai,jie 膊:bo,po,lie 琢:zuo,zhuo 瞿:qu,ju,ji "+
        "雉:zhi,kai,yi,si 濊:hui,wei,huo 隽:juan,jun 彀:gou,kou 掸:dan,shan 斫:zhuo,chuo 澡:zao,cao 绰:chuo,chao "+
        "袷:jia,qia,jie 硝:xiao,qiao 匙:shi,chi 羡:xian,yan,yi 郅:zhi,ji 徊:huai,hui 茄:jia,qie 咎:jiu,gao 伺:ci,si "+
        "溺:ni,ruo,niao 亟:ji,qi 矜:jin,qin,guan 僚:liao,lao 呴:xu,hou,gou,gu 壑:he,huo 痋:teng,chong 桐:tong,dong "+
        "槛:kan,jian 狻:suan,xun,jun 颌:he,ge 沓:da,ta 僮:tong,zhuang,chong 嶏:pei,pi 冉:ran,nan,dan 桅:wei,gui "+
        "跤:jiao,qiao 哺:bu,fu 涎:xian,yan,dian 硥:mang,bang 呃:e,ai 洓:se,qi,suo,zi 蟆:ma,mo 涳:kong,nang 硌:ge,luo,li "+
        "蕊:rui,juan 厷:gong,hong 涣:huan,hui 畹:wan,yuan 莆:pu,fu 夭:yao,wo,wai 汽:qi,gai,yi 憿:jiao,ji "+
        "磺:huang,kuang,gong 蜕:tui,yue 棿:ni,nie 嫖:piao,biao 萌:meng,ming 蔚:wei,yu 耆:qi,zhi,shi 莉:li,chi 偈:ji,jie,qi "+
        "敱:ai,zhu 杠:gang,gong 沏:qi,qie 袜:wa,mo 嚓:ca,cha 埆:que,jue 峇:ba,ke 栓:shuan,quan 圪:ge,yi 孨:zhuan,ni "+
        "煇:hui,hun,yun,xun,xuan 糜:mi,mei 蛆:qu,ju 涑:su,sou,shu 祈:qi,gui 仛:tuo,duo,cha,zhe 瑗:yuan,huan "+
        "荼:tu,cha,ye,shu 奠:dian,ting,ding,zheng,zun 橐:tuo,du,luo 沂:yi,yin 洼:wa,gui 町:ting,ding,zheng,tian 嘀:di,zhe "+
        "淨:jing,cheng 膻:shan,dan 咔:ka,nong 傕:jue,que 畨:pan,fan 宓:mi,fu 杓:biao,shao,shuo,di,zhuo 蟠:pan,fan "+
        "哆:duo,chi,zha,die 巽:xun,zhuan 蛤:ha,ge,e 竻:le,jin 亢:kang,gang,geng 槾:man,wan 泌:mi,bi 眩:xuan,huan,juan "+
        "厕:ce,si 斁:yi,du,tu 桔:ju,jie,xie 芦:lu,hu 鑫:xin,xun 咭:ji,xi,qia 帴:san,jian 槭:qi,cu,zu,se 爿:pan,qiang "+
        "狡:jiao,xiao 臧:zang,cang 坯:pi,huai 硎:xing,keng 颉:jie,xie 飴:yi,si 慊:qian,qie,xian 潯:xun,yin 淬:cui,zu "+
        "闇:an,yin 瀑:pu,bao,bo 竵:wai,hua 裨:bi,pi 镦:dui,dun 仡:ge,yi,wu 瘟:wen,wo,yun 箸:zhu,zhuo 犻:bo,pei,fei "+
        "蓧:diao,tiao,di 蚴:you,niu 囤:dun,tun 婕:jie,qie 褥:ru,nu 茜:qian,xi 蛩:qiong,gong 螛:he,xia 硪:wo,e,yi "+
        "倞:jing,liang 哐:kuang,qiang 彷:pang,fang 睾:gao,hao 稹:zhen,bian 倩:qian,qing 坨:tuo,yi 畬:she,yu 艮:gen,hen "+
        "錯:cuo,cu,xi 喔:o,wo,wu 烻:yan,shan 掔:qian,wan 涮:shuan,shua 淙:cong,shuang 芟:shan,wei 匿:ni,te 洽:qia,he "+
        "髁:ke,kua 乇:tuo,zhe 匕:bi,pin 昕:xin,xuan 鞠:ju,qu,qiong 钥:yao,yue 憾:han,dan 汻:hu,huang 咣:guang,gong 悆:yu,shu "+
        "繚:liao,rao 蓼:liao,lu,lao,liu 叽:ji,jiao 呎:chi,ying 嗄:a,sha,xia 膀:bang,pang 卟:bu,ji 怵:chu,xu 跫:qiong,qiang "+
        "濺:jian,zan 皋:gao,hao,gu 酢:cu,zuo 醮:jiao,qiao,zhan 霾:mai,li 嵁:kan,zhan 汾:fen,pen 笮:ze,zuo,zha 彈:dan,tan "+
        "氶:zheng,cheng 犍:jian,qian 芋:yu,xu 蔪:jian,shan 遽:ju,qu 呶:nao,na,nu 掾:yuan,chuan 纛:dao,du 愠:yun,wen "+
        "殁:mo,wen 洩:xie,yi 盹:dun,zhun 苹:ping,peng 噫:yi,ai 棬:quan,juan 楷:kai,jie 蜷:quan,juan 痪:huan,tuan 秸:jie,ji "+
        "艽:jiao,qiu 掇:duo,zhuo 滂:pang,peng 牴:di,zhai 銐:chi,li 堋:peng,beng,ping 娍:cheng,sheng 鬴:fu,li 壅:yong,weng "+
        "徵:zheng,zhi,cheng 甄:zhen,juan 硶:chen,cen 豚:tun,dun 阇:du,she 嘁:qi,zu,za 悇:tu,yu 掞:shan,yan 蔫:nian,yan "+
        "螫:shi,zhe 踔:chuo,diao,zhuo,tiao 骰:tou,gu 沱:tuo,duo,chi 珲:hui,hun 硐:dong,tong,liu 穹:qiong,kong 芭:ba,pa "+
        "黾:min,mian,meng 嫢:gui,zui 歹:dai,e 獬:xie,ha,jie 叟:sou,xiao 恿:yong,tong 梧:wu,yu 甾:zai,zi 胍:gua,gu,hu "+
        "挝:wo,zhua 摢:hu,chu 櫨:lu,lv 蚤:zao,zhao 郴:chen,lan 鞫:ju,qu 鹘:gu,hu 嘲:chao,zhao 尌:shu,zhu 昢:po,pei "+
        "湟:huang,kuang 疹:zhen,chen 嚣:xiao,ao 菏:he,ge 惴:zhui,chuan,gua 獠:liao,lao 稱:cheng,chen 缪:mou,miao,miu "+
        "鲑:gui,xie 唑:zuo,shi 泯:min,mian 籴:di,za 鄱:po,pi,pan 匮:kui,gui 裳:shang,chang 踰:yu,yao,chu 悎:hao,jiao "+
        "熨:yun,yu,wei 芪:qi,chi 厭:yan,ya,yi 吡:bi,pi 淦:gan,han 濄:guo,wo 箴:zhen,jian 貉:hao,he,mo,ma 倓:tan,dan "+
        "爻:yao,xiao 壘:lei,lv 桁:heng,hang 炔:gui,que,xue 禨:ji,qi 戌:xu,qu 骱:jie,jia,xie 嗑:ke,he,xia 湫:jiao,qiu,jiu "+
        "窬:yu,dou 苤:pie,pi 呱:gu,gua 哕:hui,yue 枋:fang,bing 柚:you,zhou 焘:dao,tao 綅:qin,xian 觳:hu,que,jue "+
        "啜:chuai,chuo,zhuo 崛:jue,yu 搱:zhi,nai 焯:chao,zhuo,chuo 袒:tan,zhan 辗:nian,zhan 酪:lao,luo,lu 饧:tang,xing "+
        "亶:dan,chan,zhan 懊:ao,yu 戛:jia,ga 敊:chu,shou 笤:tiao,shao 鐓:dui,dun 嗍:suo,shuo 昵:ni,zhi 汶:wen,min,men "+
        "龈:ken,yin 嗻:zhe,zhu 脘:wan,huan 荨:xun,qian 哽:geng,ying 愩:gong,hong 憧:chong,zhuang 祁:qi,zhi 紕:pi,bi,chi "+
        "胂:shen,chen 芾:fei,fu 贲:ben,bi 厝:cuo,ji 喟:kui,huai 巿:fu,po 忱:chen,dan 洮:tao,yao,dao 蹴:cu,zu,jiu "+
        "嵊:sheng,cheng 綝:chen,shen 嘬:chuai,zuo 摑:guai,guo 頫:fu,tao,tiao 坳:ao,you 帑:tang,nu 昞:bing,fang 梩:li,si,qi "+
        "祇:qi,chi,zhi 菀:wan,yu,yun 隧:sui,zhui 厔:zhi,shi 妯:zhou,chou 崤:xiao,yao 擽:lve,li,yue 曝:pu,bao 汕:shan,shuan "+
        "潢:huang,guang 肮:ang,hang,gang 蚝:hao,ci 蜒:yan,dan 侥:jiao,yao 剳:da,zha 叚:jia,xia 埔:pu,bu 墿:yi,tu "+
        "笏:hu,wen,wu 紡:fang,bang 緟:chong,zhong 蠖:huo,yue 誰:shui,shei 叕:zhuo,yi,li,jue 抻:chen,shen 捍:han,xian,gan "+
        "棹:zhao,zhuo 樘:tang,cheng 涪:fu,pou 湮:yan,yin 枒:ya,ye 柢:di,chi 潦:lao,liao 竺:zhu,du 羧:suo,zui 蠡:li,luo "+
        "伃:yu,xu 嗌:ai,yi,wo 撱:wei,tuo 泚:ci,zi 瓿:bu,pou 畸:ji,qi 萒:yan,juan 鞴:bei,fu,bu,bai 喳:zha,cha 噌:ceng,cheng "+
        "崴:wai,wei 搷:tian,shen 疵:ci,zi,zhai,ji 睃:suo,jun,juan 蛑:mou,mao 崼:shi,die 旄:mao,wu 濯:zhuo,shuo,zhao "+
        "繇:yao,you,zhou 菩:pu,bei,bo 亹:wei,men 捌:ba,bie 湛:zhan,chen,dan,tan,jin,yin,shen 糁:san,shen 缏:bian,pian "+
        "芎:qiong,xiong 苴:ju,cha,zha,zu,jie,bao,xie 埄:beng,feng 帺:qi,ji 彊:jiang,qiang 歙:she,xi,xie 矖:xi,li "+
        "芍:shao,xiao,que,di 啻:chi,di 拊:fu,bu 纶:lun,guan 苣:ju,qu 吋:cun,dou,ying 嬷:ma,mo 彗:hui,sui 忏:chan,qian "+
        "怛:da,dan 枇:pi,bi 枈:bi,pi 珶:di,ti 跣:xian,sun 霰:xian,san 儗:ni,yi,ai 呫:tie,che 懔:lin,lan 淠:pi,pei 濬:jun,xun "+
        "膘:biao,piao 芫:yan,yuan 铊:ta,tuo 俶:chu,shu,ti 杌:wu,wo 櫎:huang,guang,guo,gu 洸:guang,huang 湃:pai,ba 焱:yan,yi "+
        "猗:yi,ji,e,wei 疋:pi,shu,ya 疟:nve,yao 窨:xun,yin 葉:ye,she 錞:chun,dui,duo 陂:bei,pi,bi,po 靓:jing,liang 呲:ci,zi "+
        "嘞:lei,le 屸:long,hong 崎:qi,yi 帓:mo,wa 瓟:bo,pao 蜱:pi,miao 蜹:rui,wei 髂:qia,ge 佗:tuo,yi 挈:qie,qi,jia,qia,shi "+
        "敺:qu,ou 樀:di,zhi,zhe 檻:kan,jian 甬:yong,dong 砩:fu,fei 鬩:xi,he 厖:pang,mang 薜:bi,bo,bai,pi 蛞:kuo,she "+
        "鬻:yu,zhou,ju 擭:wo,huo,hu 潪:zhe,zhi 紮:za,zha 蠼:qu,jue 阬:keng,kang,gang 夂:zhi,zhong 娩:mian,wan,wen "+
        "婺:wu,mou,mu 寘:zhi,tian 峤:jiao,qiao 戕:qiang,zang 溥:pu,fu,bu,bo,po 袂:mei,yi 鬲:ge,li,e 吇:zi,ji 怫:fu,fei,bei "+
        "愍:min,fen 晟:cheng,sheng,jing 暅:geng,xuan 桧:gui,hui 灄:she,ni 焣:chao,ju 煦:xu,xiu 鞔:man,men 骠:biao,piao "+
        "髟:biao,piao,shan 喋:die,zha,qie 嬗:shan,chan 曷:he,e 瀰:mi,ni 矸:gan,han 脯:pu,fu 靺:mo,wa 乜:mie,nie 咴:hui,hai "+
        "唏:xi,xie 晢:zhe,zhi 葭:jia,xia 適:shi,di,ti,zhe 鞨:he,she,mo 叻:le,li 啋:cai,xiao 喁:yong,yu 強:qiang,jiang "+
        "炪:zhuo,chu 碣:jie,ke,ya 穰:rang,reng 衿:jin,qin 貫:guan,wan 遺:yi,wei,sui 堇:jin,qin 槿:jin,qin 肷:qian,xu "+
        "逯:lu,dai 隹:zhui,cui,wei 厶:si,mou 啡:fei,pei,pai,bai 嶷:yi,ni 扠:cha,chai,zha 疔:ding,ne 硦:luo,long 紒:ji,jie "+
        "踒:wo,wei,rui 踦:yi,qi,ji 帹:sha,qie 隰:xi,xie 鶗:ti,chi 啘:ye,wa 荥:xing,ying 蹶:jue,gui 冼:xian,sheng "+
        "哱:bo,po,bei,ba 坶:mu,mei 臑:nao,ru,er,nen,nuan 萷:xiao,shao,shuo 蓑:suo,sui 趿:ta,sa,qi 钿:dian,tian 勖:xu,mao "+
        "墤:kuai,tui 姱:kua,hu 恂:xun,shun 捽:zuo,cu,su,zun 朐:qu,xu,chun 潚:su,xiao,sou 瓠:hu,huo,gu 箹:yue,yao,chuo "+
        "紬:chou,zhou 緷:yun,gun 縎:gu,hu 芩:qin,yin 鎝:da,sa 侔:mou,mao 嫨:han,nan 峒:dong,tong 揵:qian,jian 柞:zha,zuo,ze "+
        "蚰:you,zhu 鲭:qing,zheng 伒:jin,yin 艌:nian,qian 芮:rui,ruo 薟:xian,lian,yan,kan 阏:e,yan 懠:qi,ji 溉:gai,xie "+
        "溲:sou,shao 牠:ta,tuo 簻:zhua,ke 偌:ruo,re 吩:fen,pen 哮:xiao,xue 坢:ban,pan 埢:quan,juan 奤:ha,po,tai 彴:zhuo,bo "+
        "珵:cheng,ting 畝:mu,mou 蜚:fei,pei,bei 鐍:jue,yu 圻:qi,yin 妭:ba,bo 媪:ao,yun,wo 數:shu,shuo 暠:gao,hao 潬:shan,tan "+
        "砉:huo,hua,xu 裼:ti,xi 韹:huang,ying 偻:lou,lv 咖:ka,ga,jia 哌:pai,gu 啉:lin,lan 嚯:huo,xue 墽:qiao,ao 嵯:cuo,ci "+
        "枂:wo,yue 椆:chou,zhou,diao 琯:guan,gun 睫:jie,she 篦:bi,pi 綆:geng,bing 罷:ba,pi,bi,bai 袢:pan,fan 覃:tan,qin,yan "+
        "恫:dong,tong 爞:chong,tong 祓:fu,fei 菽:shu,jiao 蹠:zhi,zhuo 陼:zhu,du 佼:jiao,xiao 徬:pang,bang 忾:kai,qi "+
        "熀:huang,ye 猲:xie,he,ge,hai 瓨:xiang,hong 茤:ji,duo 蜓:ting,dian 踉:liang,lang 媿:kui,chou 嫚:man,yuan "+
        "拺:ce,se,chuo 敫:jiao,qiao 柙:xia,jia 槢:xi,die 氤:yin,yan 芴:wu,hu 蚣:gong,zhong 铛:dang,cheng 鬵:qin,xin "+
        "呔:dai,tai 弡:jue,zhang 樁:zhuang,chong 樆:li,chi 泺:luo,po 罱:lan,nan 肭:na,nu 蕈:xun,tan 藋:diao,di,zhuo "+
        "蟊:mao,meng 逿:dang,tang 邚:ru,fu 鲅:ba,bo 黐:chi,li 惌:yuan,wan,yu 朊:ruan,wan 棁:zhuo,tuo,rui 泧:sa,xue 纥:ge,he "+
        "莘:shen,xin 莞:guan,wan 踜:leng,cheng 剽:piao,biao 參:can,shen,san,cen 嘏:gu,jia 壹:yi,yin 奘:zang,zhuang 浒:hu,xu "+
        "矞:yu,jue,xu 粹:cui,sui 肫:zhun,chun,tun,zhuo 萁:qi,ji 薔:qiang,se 譺:ai,yi,ni 豳:bin,ban 鄗:hao,qiao,jiao "+
        "偢:chou,qiao,zou 孎:zhu,shu,chuo 尃:fu,bu,po 尥:liao,niao 嵒:yan,nie 朦:meng,mang 皻:zha,cu 瞠:cheng,zheng "+
        "縯:yan,yin 胬:nu,nv 腝:ni,ruan,nao,nen,er 陟:zhi,de 黝:you,yi 儋:dan,shan 厓:ya,ai 妳:ni,nai 姽:gui,wa 屹:yi,ge "+
        "恓:xi,qi,xu 惛:hun,men 懆:cao,sao 掴:guai,guo 瞑:ming,meng,mian 聒:gua,guo 胗:zhen,zhun 臢:za,zan "+
        "蹻:jue,qiao,jiao,ju,xue 逡:qun,xun,suo 酐:gan,hang 陬:zou,zhe 儭:chen,qin 凵:qian,kan 圳:zhen,quan,chou,huai "+
        "愀:qiao,qiu 扢:gu,qi,jie,ge 旰:gan,han 楯:dun,shun,chun 槁:gao,kao 檮:tao,chou,dao 獋:hao,gao 瘨:dian,chen "+
        "皿:min,ming 瞏:qiong,huan 砝:fa,jie,ge 祢:mi,ni 藿:huo,he 釐:li,xi,lai,tai 鑿:zao,zuo,zu 馗:kui,qiu 倗:peng,ping "+
        "倜:ti,diao,zhou 咻:xiu,xu,xiao 婼:chuo,ruo 擘:bai,bo 杅:yu,wu 枹:bao,fu 栩:xu,yu 欹:yi,qi 殗:ye,yan 氓:mang,meng "+
        "泫:xuan,juan 泷:long,shuang 溟:ming,mi 瘈:chi,zhi 絙:huan,geng 萑:huan,zhui 蓿:xu,su 靬:qian,jian,kan,han "+
        "哏:gen,hen 埅:fang,di 埡:ya,e,wu 廆:gui,wei,hui 彌:mi,ni 摷:jiao,chao 昰:shi,xia 暧:ai,nuan "+
        "橦:tong,chuang,zhong,chong 湞:zhen,cheng 潙:wei,gui 獏:mo,mu 盍:he,ke 箬:ruo,na 蘖:nie,bo 蛸:shao,xiao 谿:xi,ji "+
        "鄹:zou,ju 魟:hong,gong 亘:gen,xuan,geng 卬:ang,yang 噦:yue,hui 惆:chou,qiu,dao 浍:hui,kuai 湔:jian,zan,zhan,qian "+
        "炅:jiong,gui 腧:shu,yu 舳:zhu,zhou 菅:jian,guan 蕞:zui,jue,zhuo 藐:miao,mo 锬:tan,xian 馥:fu,bi 麇:jun,qun "+
        "剡:shan,yan 囱:cong,chuang 娊:xian,dan 帔:pei,pi 弇:yan,nan 拮:jie,jia 擿:ti,zhi,zhai 杼:zhu,shu 槟:bin,bing "+
        "檷:ni,mi 漯:luo,ta,lei 烜:xuan,hui 眈:dan,chen 粢:zi,ci,ji 裢:lian,shao 訢:xin,xi,yin 許:xu,hu "+
        "諎:ze,cuo,zuo,zha,jie 鏖:ao,biao 仠:gan,han 兒:er,ni 剢:du,zhuo 拶:za,zan 棓:bang,bei,pou,pei 洊:jian,cun "+
        "洵:xun,xuan 渑:mian,sheng 湝:jie,xie 潼:tong,chong,zhong 緝:ji,qi 耷:da,zhe 肜:rong,chen 荑:ti,yi 薙:ti,zhi "+
        "譕:wu,mo 跞:li,luo 鄜:fu,lu 隗:kui,wei,gui 丳:chan,chuan 嫈:ying,xing 宊:tu,jia 怙:hu,tie 惔:tan,dan 憞:dui,dun,tun "+
        "摽:biao,piao,pao 昫:xu,xiong 畤:zhi,chou,shi 胝:zhi,chi,di 胳:ge,ga 茭:jiao,xiao,qiao 菹:ju,zu 蚺:ran,tian "+
        "褊:bian,pian 伧:cang,chen 吖:ya,a 噣:zhou,zhuo,zhu,du 娾:ai,e 媲:pi,bi 巂:gui,xi,juan 彖:tuan,shi 徼:jiao,yao "+
        "挄:kuo,guang 攉:huo,que 梌:tu,cha 棙:li,lie 棯:ren,shen 檫:cha,sa 渫:xie,die,zha,yi,qie 湣:min,hun,mian 燉:dun,tun "+
        "睽:kui,ji 苓:ling,lian 蘋:ping,pin 贇:yun,bin 頞:e,an 吲:yin,shen 啁:zhao,zhou,dao,tiao,diao 坷:ke,jiong "+
        "憖:yin,xin 敄:wu,mou 杷:pa,ba 椻:yan,ya 渾:hun,gun 漊:lou,lv 療:liao,shuo 礊:ke,huo 秅:cha,na 茁:zhuo,zhu "+
        "莨:lang,liang 貊:mo,ma 逄:pang,feng 郄:qie,xi 剸:tuan,zhuan 夆:feng,pang 嵺:liao,jiao 扱:xi,cha,qi 挲:sa,suo,sha "+
        "捇:huo,chi 檞:jie,xie 檠:qing,jing 純:chun,zhun,tun,quan,zi 腱:jian,qian 萆:bi,pi,bei,ba 蕹:weng,yong 蕺:ji,qie "+
        "趼:jian,yan 铫:diao,yao 頃:qing,kui 鼂:chao,zhao 儻:tang,chang 墅:shu,ye 忐:tan,keng 怍:zuo,zha 慝:te,ni "+
        "懽:huan,guan 戆:gang,zhuang 戔:jian,can 揄:yu,chou,you,shu,yao 搛:jian,lian 楮:chu,zhu 泅:qiu,you 荠:ji,qi "+
        "荽:sui,wei 蚵:he,ke 衖:xiang,long 馇:cha,zha 佉:qu,qia 侉:kua,hua,e,wu 喦:nie,yi 墧:que,qiao 妧:wan,yuan 嵇:ji,xi "+
        "徍:wang,wa 攲:qi,ji 旮:ga,xu 梘:jian,xian 澍:shu,zhu 獞:tong,zhuang 笓:bi,pi 羸:lei,lian 膦:lin,lian 芘:pi,bi "+
        "軃:duo,tuo 圾:ji,jie 尐:jie,ji 徎:cheng,zheng 挼:rua,ruo,sui,luo 朷:dao,mu,tiao 涒:tun,yun 犴:an,han,jian "+
        "瓊:qiong,xuan 窀:zhun,tun 綖:yan,xian 舡:chuan,xiang 袼:ge,luo 襝:lian,chan 貀:na,duo 趵:bao,bo,zhuo,chuo,pao "+
        "跬:kui,xie 違:wei,hui 鎑:ye,ta,ge 題:ti,di 佝:gou,kou,ju 偬:zong,cong 唧:ji,jie 嚇:xia,he 囡:nan,nie 埥:qing,zheng "+
        "彳:chi,fu 戡:kan,zhen 摵:she,su,mi 朓:tiao,you 朾:cheng,zheng,ting 枘:rui,nen 柨:bu,pu 殕:fou,ye,bo 洀:pan,zhou "+
        "潎:pi,pie,piao 爾:er,mi,ni 瘕:jia,xia 蛖:mang,bang 蛡:yi,xu 躦:cuo,zuan 酡:tuo,duo 鉨:xi,ni,nie 丌:ji,qi 乂:yi,ai "+
        "剠:qing,lve 卻:que,jiao,xi 噱:jue,xue 嚌:ji,jie,zhai 媰:chu,zou 尢:you,wang 崒:zu,cui 幾:ji,qi 愘:qia,ke "+
        "揝:zan,zuan 搥:chui,dui 搫:pan,ban,po 搰:hu,ku 杚:gai,ge 柤:zha,zu 柭:ba,fu,bo,bie,pei 檜:gui,kuai,hui 櫡:zhuo,zhu "+
        "準:zhun,zhuo 漡:shang,tang 瀼:rang,nang 睪:yi,ze,du,gao 腄:chui,hou,chuai 莠:you,xiu 衯:fen,pen 袤:mao,mou "+
        "裒:pou,bao 襜:chan,dan 觜:zi,zui 詆:di,ti 钭:tou,dou 顒:yong,yu 亞:ya,e 侏:zhu,zhou 孱:can,chan,jian,zhan "+
        "屬:shu,zhu 幆:yi,kai 忊:ding,ting 扜:yu,wu 揲:die,she,ye 攼:gan,han 棽:shen,chen 洇:yin,yan,ye 痳:lin,ma 砟:zha,zuo "+
        "穇:can,shan,cen 箁:pou,bu,fu,pu 糸:mi,si 艟:chong,zhuang,tong 蜮:yu,guo 讉:yi,tui 驫:biao,piao 鮋:you,chou "+
        "倢:jie,qie 刳:ku,kou 匋:tao,yao 匼:ke,e,an 吽:hong,ou,hou 嘾:dan,tan 噁:e,wu,wo 噭:jiao,qiao,chi 埝:nian,dian,nie "+
        "嬛:huan,xuan,qiong 尨:mang,meng,pang 巜:kuai,huan 幹:gan,han,guan 憚:dan,da,chan 攽:ban,bin 敥:yan,jiao "+
        "棇:cong,song 槮:sen,shen 檽:nou,ruan,ru 汧:qian,yan 濩:huo,hu 煖:nuan,xuan 燔:fan,fen 瓕:mi,xi 瓩:qian,wa "+
        "眭:sui,hui,xie,wei 眴:xuan,shun,xun 睇:di,ti 矌:kuang,guo 絜:jie,xie,qia,jia,qi 緡:min,mian,hun 脥:qian,qu,jie "+
        "莩:fu,piao 鄤:man,wan 釪:hua,yu 鉻:ge,luo 錡:qi,yi 鎉:da,ta 開:kai,qian 鬾:ji,qi 鴢:yao,ao 鵣:lai,chi 鹹:xian,jian "+
        "仯:chao,miao 價:jia,qia,jie 姡:hua,huo 嫀:qin,shen 怘:hu,gu 慸:di,chi 挌:ge,he 杸:shu,dui 枞:cong,zong 枸:gou,ju,qu "+
        "柷:chu,zhu 柽:cheng,jue 棴:fu,su 泔:gan,han 浛:han,gan 砬:la,li 粣:ce,se 綏:sui,shuai,rui,tuo 耑:duan,zhuan "+
        "苾:bi,bie,mi 菥:xi,si 蔕:di,dai,chai 訬:chao,miao 釭:gang,gong 鈈:bu,pi 鈒:sa,xi 鐟:zan,ti 铻:wu,yu 雩:yu,xu "+
        "顆:ke,kuan 骯:ang,kang 黧:li,lai 傀:gui,kui,kuai 垩:e,sheng 報:bao,fu 忞:min,wen 惽:min,hun 擐:huan,juan,xuan "+
        "敩:xiao,xue 槯:cui,zui 汭:rui,tun 決:jue,que,xue 泃:ju,gou 泖:mao,liu 狢:he,mo 玢:bin,fen 砲:pao,bao,pu 箘:jun,qun "+
        "籔:sou,shu 纔:cai,shan 翮:he,li 脔:luan,ji 脩:xiu,you,tiao,xiao 舄:xi,que,tuo 菴:an,yan 蔟:cu,cou,chuo "+
        "蘘:rang,xiang,nang 蚳:chi,di 蜩:tiao,diao 蜻:qing,jing 蟦:fei,ben 謤:biao,piao 豊:li,feng 車:che,ju 鎗:qiang,cheng "+
        "骀:dai,tai 黚:qian,jian 並:bing,ban,bang 倉:cang,chuang 劘:mo,mi 啅:zhuo,zhao 啢:liang,ying 嘚:de,dei,dai "+
        "噍:jiao,jiu 噴:pen,fen 媠:tuo,duo,nuo 寽:lv,lve 嵑:ke,jie 嶒:ceng,zheng 嶡:gui,jue 捊:pou,fu 攣:luan,lian 敧:ji,qi "+
        "會:hui,kuai,kuo 梡:hun,kuan 楖:zhi,ji 歍:wu,yang 洴:ping,peng 焞:tun,tui,jun 熯:han,ran 燠:yu,ao 疴:ke,e,qia "+
        "瞋:chen,tian,shen 碂:zong,cong 碻:que,qiao 秴:he,ge 笍:zhui,rui 笚:da,xia,na 筠:yun,jun 箎:chi,hu 胵:chi,zhi "+
        "薳:wei,yuan 藨:biao,pao 蘧:qu,ju 蚫:bao,pao 蜋:lang,liang 蠀:ci,ji 裯:chou,dao 訇:hong,jun,heng 豉:shi,chi "+
        "踳:chuan,chun 躇:chu,chuo 邲:bi,bian 郇:huan,xun 鄫:zeng,ceng 鉩:xi,nie 鋆:yun,jun 鎚:chui,dui,zhui 麕:jun,qun "+
        "齍:zi,ji 伉:kang,gang 佻:tiao,diao,yao,dao,zhao 劋:jiao,chao 唲:er,wa 坆:mei,fen 坈:rong,keng 坫:dian,zhen "+
        "埉:jia,xia 奓:zha,she,chi 嫥:zhuan,tuan 廑:jin,qin 拃:zha,zhan 揌:sai,cai 朘:zui,juan 朮:shu,zhu 柠:ning,chu,zhu "+
        "柣:zhi,die 沌:dun,zhuan,tun,chun 潨:cong,zong 焃:he,huo 焄:xun,hun 皤:po,pan 盩:zhou,chou 碏:que,xi 磼:za,she "+
        "箑:sha,zha 箠:chui,zhui 簛:shai,si 緤:xie,ye 繑:qiao,jue 肄:yi,si 膭:gui,kui,dui 荖:lao,cha 葶:ting,ding "+
        "蔵:zang,cang 親:qin,qing 趄:ju,qie 踠:wan,wo 酂:cuo,zan 鉤:gou,qu 铤:ding,ting 阘:da,ta 鞸:bi,bing 鸂:xi,qi "+
        "點:dian,zhan,duo 黮:dan,tan,zhen,shen 齁:hou,ku 齣:chu,chi 佰:bai,mo 偲:cai,si 僜:cheng,deng,teng 厹:rou,qiu "+
        "咹:e,an 唼:sha,qie 垧:shang,jiong 媵:ying,sheng 嫎:pang,bang 嫧:ze,ce 專:zhuan,tuan,shuan 尋:xun,xin 岈:ya,xia "+
        "忬:yu,shu 惢:suo,rui 抨:peng,beng 摋:sa,shai,sha 栟:ben,bing 梣:cen,chen,qin 椯:duo,chuan 槱:you,chao "+
        "橚:su,xiao,qiu 毳:cui,qiao,xia 汙:wu,yu,wa 湯:tang,shang,yang 灒:zan,cuan,qian,za 煴:yun,wen 燾:dao,tao 猚:ya,wei "+
        "琿:hun,hui 皪:li,luo,bo 瞀:mao,wu 磃:si,ti 籓:fan,ban,pan 結:jie,ji 緶:bian,pian 繆:mou,jiu,miu,mu,miao,liao,lu "+
        "脞:cuo,qie 臾:yu,yong,kui 菸:yan,yu 蒐:sou,hui 蓨:tiao,xiu 蜍:chu,yu 豸:zhi,zhai 這:zhe,yan 選:xuan,suan,shua "+
        "阚:han,kan 靦:tian,mian 餘:yu,ye 饹:le,ge 馘:guo,xu 鮈:ju,qu,gou 鱓:shan,tuo 亝:qi,zhai 伋:ji,fan 偄:ruan,ru "+
        "剟:duo,chi 卙:ji,chi 啑:sha,za,jie,die,ti 嚊:pi,xi,xiu 坻:chi,di 垠:yin,ken 奡:ao,xiao 妶:xian,xuan,xu 姫:ji,zhen "+
        "孈:hui,xie 孖:ma,zi 學:xue,hua,jiao 惡:e,wu,hu 愒:kai,qi,he 慴:she,zhe 慹:zhi,zhe 抴:ye,she 掊:pou,fu,pei 揾:wen,wu "+
        "搨:ta,da 敠:duo,que 斀:zhuo,zhu 栝:gua,tian,kuo 棧:zhan,chen 槀:gao,kao 汩:gu,yu,hu 沬:mei,hui 溘:ke,kai 漷:huo,kuo "+
        "澉:gan,han 痷:an,ye,e 硾:zhui,duo 筩:tong,yong,dong 筴:ce,jia 縿:shan,xian,xiao,sao,can 蓁:zhen,qin 虩:xi,se "+
        "蛒:ge,luo 蝙:bian,pian 螃:pang,bang 褎:xiu,you 賁:bi,fen,ben,fei,ban,lu,pan 迮:ze,zuo 過:guo,huo 邋:la,lie "+
        "鄚:mao,mo 鈚:pi,bi 俍:liang,lang 倅:cui,zu 僥:jiao,yao 儠:lie,la 兓:jin,zan 吥:bu,pou 員:yuan,yun 唄:bei,bai "+
        "唸:nian,dian 嘯:xiao,chi 塙:que,qiao 壆:xue,jue,bo 峛:li,lie 峫:xie,ye 崥:pi,bi 嵪:qiao,kao 嶜:jin,qin 幵:jian,qian "+
        "庳:bi,pi 從:cong,zong 怗:tie,zhan 悂:pi,bi 惓:quan,juan 捩:lie,li 旲:tai,ying 朏:fei,ku 杻:chou,niu 枓:dou,zhu "+
        "柲:bi,bie 桲:po,bo 棖:cheng,chang 棷:zou,sou 楪:ye,die 檗:bo,bi 欄:lan,lian 歲:sui,suo 殽:xiao,yao 焻:chang,gua "+
        "煠:zha,ye 燭:zhu,kuo 疙:ge,yi 痭:beng,peng,bing 瘧:nve,yao 眊:mao,mei 眑:yao,ao 眜:mo,mie 睉:cuo,zhuai 窋:zhu,ku "+
        "箷:yi,shi 絺:chi,zhi 綉:tou,xiu 綮:qi,qing 總:zong,cong 肐:ge,qi 茛:gen,jian 莋:zuo,ji 菉:lu,lv 蠃:luo,guo 袓:ju,jie "+
        "費:fei,fu,bi 踣:bo,pou 鎈:suo,cha 鏐:liu,liao 長:zhang,chang 靸:sa,ta 鮊:ba,bo 黹:zhi,xian 仱:qian,jing 俥:che,ju "+
        "倕:chui,zhui 偒:tang,dang 偪:bi,fu 僑:qiao,jiao 儵:shu,tiao 厱:lan,qian 唪:feng,beng 喈:jie,xie 嚂:lan,han "+
        "圫:yu,tuo,zhun 垺:fu,fou,pei,pou 墥:dong,tuan 嬎:fan,fu 嵍:wu,mao 嵦:kai,ai 巙:kui,nao 忑:te,dao 忪:song,zhong "+
        "恆:heng,geng 悈:jie,ke 悛:quan,xun 悝:kui,li 惝:chang,tang 愾:kai,xi,qi 慺:lou,lv 懝:ai,ni 扺:zhi,qi "+
        "捒:shu,sou,song 揞:an,yan,ye 摓:feng,peng 撖:han,qian 擔:dan,shan 朣:tong,chuang 枻:yi,xie 柁:duo,tuo 梏:gu,jue "+
        "樚:lu,du 橏:zhan,jian 橑:lao,liao 橪:ran,yan 欻:chua,xu,hu 洫:xu,yi 淉:guo,guan 漴:zhuang,chong,shuang,chuang "+
        "潏:yu,jue,shu 潑:po,bo 灘:tan,han,nan 焌:jun,qu 熥:teng,tong 牞:jiu,le 獝:xu,yu 獦:ge,xie,lie 獪:kuai,hua 疸:dan,da "+
        "瘳:chou,lu 睄:shao,qiao,xiao 碡:du,zhou 磝:ao,qiao 稜:leng,ling 穉:zhi,chi,ti 箾:shuo,xiao,qiao "+
        "紅:hong,gong,jiang 翛:xiao,shu 莜:you,diao,di 蜎:yuan,xuan 蝕:shi,li,long 螲:zhi,die 蠠:min,mian 衕:tong,dong "+
        "訑:yi,dan,shi,tuo 識:shi,zhi 貇:kun,mao,ken 趙:zhao,diao 跼:ju,qu 蹊:qi,xi 躔:chan,zhan 酻:zui,fu 醎:xian,jian "+
        "鈶:si,ci,tai 鉏:chu,zu,zhu,ju,cha,xu 鑐:xu,ru,rou 顔:yan,ya 鳷:zhi,chi 仳:pi,bi 佮:ge,e 侲:zhen,chen 侸:shu,dou "+
        "傭:yong,chong 僄:piao,biao 僝:chan,zhuan 僢:chuan,chun 剹:lu,jiu 厲:li,lai 吅:xuan,song 呾:da,ya,ta,dan 咍:hai,tai "+
        "咷:tao,tiao 唫:jin,yin 唶:ze,jie 啙:zi,ci 圌:chuan,chui 坋:ben,fen 坥:qu,ju 埏:shan,yan 埐:jin,qin 娖:chuo,cu "+
        "嫅:jie,suo 嫗:yu,kou 孫:sun,xun 屟:xie,ti 嵽:die,di 弔:diao,di 彯:piao,miao 忮:zhi,qi 忼:kang,hang 怞:chou,you "+
        "怢:tu,die,tui 恔:jiao,xiao 悁:yuan,juan 惐:yu,xu 惙:chuo,chui 愢:sai,si 慥:zao,cao 掎:ji,yi 揳:xie,jia "+
        "搋:chuai,chi,yi 搳:hua,xia,qia 擣:dao,chou 攢:zan,cuan,zuan 晇:xu,kua 杔:tuo,zhe 柍:yang,ying 柮:duo,zuo,wu "+
        "棑:pai,bei,pei 榅:wen,yun 榑:fu,bo 構:gou,jue 樂:le,yue,yao,luo,liao 橔:dun,tui 檘:ping,bo 櫖:lv,chu 權:quan,guan "+
        "欸:ai,xie,ei 歃:sha,xia 歭:chi,zhi 歰:se,sha 歸:gui,kui 殨:hui,kui 毹:shu,yu 氂:mao,li 氜:yang,ri 氿:gui,jiu,qiu "+
        "汋:zhuo,yue,que,shuo 沑:nv,niu 洯:qie,jie 浥:yi,ya 浰:lian,li 溱:qin,zhen 漸:jian,qian,chan 澣:huan,han "+
        "灥:xun,quan 烴:ting,jing 爌:kuang,huang 犄:ji,yi 狤:ji,jie,kuai 玆:zi,xuan 玟:wen,min 琣:beng,pei 瑱:zhen,tian "+
        "癉:dan,tan 發:fa,bo 盧:lu,lv,lei 睖:leng,cheng 瞢:meng,mang 硔:hong,gong 秏:hao,mao 稞:ke,hua 笧:ce,shan 紲:xie,yi "+
        "紴:bo,bi 絃:xian,xuan 給:gei,ji,xia 絧:dong,tong 羛:yi,xi 職:zhi,te 肸:xi,bi 苽:gu,gua 茇:ba,pei,fei 萩:qiu,jiao "+
        "葴:zhen,qian 蝤:qiu,you,jiu 蟜:jiao,qiao 蟲:chong,zhong,tong 訄:qiu,kao 跂:qi,ji,zhi 轉:zhuan,zhuai 迆:yi,tuo "+
        "迋:wang,guang,kuang 達:da,ta 酖:zhen,dan 酾:shai,shi 銾:hong,gong 鋘:hua,wu,hu 鍉:di,chi,shi 鎩:sha,shi,se "+
        "镡:chan,tan,xin 關:guan,wan 離:li,chi,gu 難:nan,nuo 魣:xu,yu 鯈:tiao,you,chou 鸛:guan,huan,quan 黵:zhan,dan "+
        "齛:xie,shi 丂:kao,qiao,yu 伹:qu,zu 佔:zhan,chan,dian 俓:jing,ying 倀:chang,cheng,zheng 倈:lai,lie 倰:leng,ling "+
        "偞:xie,ye,zha 側:ce,ze,zhai 傢:jia,xiang 傪:can,san,ca,sen 僇:lu,liao 儔:chou,dao 凔:chuang,cang 剴:kai,ai "+
        "劦:xie,lie 咇:bie,bi 咥:xi,die,zhi 咶:huai,shi,guo,gua,hua 咼:guo,wai,he,wo,gua 喛:huan,yuan,xuan,he "+
        "嘼:chu,xu,shou 噲:kuai,guai,kuo,wei 嚗:bo,pao,bao 囗:wei,guo 囝:jian,nan,yue 團:tuan,chuan 坔:di,lan 埤:pi,bi,bei "+
        "埱:chu,tou 堨:ye,e,ai 場:chang,shang,dang 夬:guai,jue 夾:jia,xie,xia,ga 妎:hai,jie 姺:shen,xian 娭:ai,xi "+
        "孃:niang,rang 寠:ju,lv,lou 將:jiang,qiang,yang 尵:tui,zhuai 嵾:cen,can 巛:chuan,shun 帗:bo,fu 庉:dun,tun "+
        "廁:ce,ci,ze,si 廣:guang,kuang 廬:lu,lv 彵:tuo,yi 忹:kuang,wang 怶:bi,pi 惏:lan,lin 愖:chen,dan,xin 慀:xi,xie "+
        "慅:sao,cao 扞:gan,han 拵:cun,zun 搊:chou,zou,zhu 搕:ke,e 摲:chan,can 擊:ji,xi 擴:kuo,tang,guang 攠:mi,mo 攦:li,shai "+
        "攭:li,luo 晻:an,yan 朚:huang,mang,wang,meng 杫:si,zhi,xi 杮:fei,bei 杴:xian,qian 柸:pei,bei 栒:xun,sun "+
        "桯:ting,ying 梎:ao,you 棏:de,zhe 棲:qi,xi 椄:jie,qie 椊:zuo,cui 楇:huo,guo,kua 楬:jie,qia 楱:zou,cou 榗:jian,jin "+
        "槍:qiang,cheng 槷:nie,xie,yi 樓:lou,lv 橾:shu,qiao,sao 櫟:li,luo,yue 櫹:xiao,qiu,xiu 歘:chua,xu 氼:ni,mei "+
        "汎:fan,fa 汸:fang,pang 沰:tuo,duo 泑:you,ao 泞:ning,zhu 泬:jue,xue 浬:li,hai 淒:qi,qian 渞:qiu,wu 渹:hong,qing "+
        "溎:yan,gui 滲:shen,sen,qin,lin 潠:xun,sun 潳:tu,zha 澴:huan,xuan 灂:zhuo,ze,jiao 烏:wu,ya 無:wu,mo 焫:ruo,re "+
        "焸:xiong,ying,gu 煾:en,yun 熒:ying,xing,jiong 犛:mao,li 玚:chang,yang 玪:jian,yin,qian,lin 琗:se,cui "+
        "瓛:huan,ye,yan 瘵:zhai,ji 癿:qie,bie 皽:zhao,zhan,dan 監:jian,kan 盻:xi,pan 瞵:lin,lian 矻:ku,qia "+
        "矼:gang,kong,qiang 砵:bo,e 硞:que,ke,ku 硧:yong,tong 磹:tan,dian 礙:ai,yi 稌:tu,shu 稧:xi,qie 穋:lu,jiu "+
        "穜:zhong,tong 竘:qu,kou 筊:xiao,jiao 篔:yun,xun 篲:hui,sui 篴:di,zhu 紆:yu,ou 紗:sha,miao 絏:xie,yi "+
        "絩:tiao,diao,dao 絯:gai,hai 綃:xiao,shao 維:wei,yi 缲:qiao,sao 罝:ju,jie 羋:mi,mie 義:yi,xi 脧:juan,zui "+
        "腂:lei,guo,hua 膴:hu,wu,mei 臡:ni,luan 興:xing,xin 芣:fu,fou 茈:ci,zi,chai 茝:chai,zhi 莧:xian,wan 菍:nie,ren "+
        "蒍:wei,hua,kui,e 蒩:zu,ju,ji 蓂:ming,mi 蓋:gai,ge 蔨:juan,jun 薥:shu,zhu 藥:yao,shuo,lve 虠:jiao,hao 蚖:yuan,wan "+
        "蛪:qie,ni 蜴:yi,xi 蜾:guo,luo 袲:chi,nuo 裿:yi,qi 襬:bai,bei 觝:di,zhi 譔:zhuan,quan 跩:zhuai,shi 蹅:cha,zha "+
        "蹱:zhong,chong 躅:zhu,zhuo 躍:yue,ti 軋:ya,zha,ga 轑:lao,liao 連:lian,lan 醈:tan,dan 釿:jin,yin 銊:xu,hui "+
        "銿:zhong,yong 録:lu,lv 鍱:ye,xie 鎒:nou,hao 鎞:bi,pi 鐵:tie,die 閘:zha,ya,ge 閜:xia,e 阨:e,ai 阽:dian,yan "+
        "陁:tuo,zhi,yi 陰:yin,an 陴:pi,bi 隓:hui,duo 雱:pang,fang 霅:zha,sha,sa,yi 霿:meng,mao,wu 鞁:bei,bai,bi "+
        "鞞:bing,bi,pi,bei 顃:tan,shan 駃:jue,kuai 駔:zang,zu 騃:ai,si,tai 髳:mao,rou,meng 鮝:xiang,zhen 鮨:yi,qi 鵏:bu,pu "+
        "鷉:ti,si 鸊:pi,bi 龜:gui,qiu,jun";
    private void addPolyphones(Map<String,List<Entry>> py,Map<String,Entry> word,Set<String> syl){
        // readings used inside multi-character words are real common
        // readings （弹 tan in 弹出）; unused ones （但 tan) are rare
        Set<String> supported=new HashSet<>();
        for(List<Entry> es:py.values())for(Entry e:es)
            if(e.word.length()>1&&e.syl.length==e.word.length())
                for(int k=0;k<e.word.length();k++)
                    supported.add(e.word.charAt(k)+"\u0001"+e.syl[k]);
        for(String tok:POLY.split(" ")){
            int c=tok.indexOf(':');if(c!=1)continue;
            String ch=tok.substring(0,1);
            String[] readings=tok.substring(2).split(",");
            // base score = strongest existing entry for this character
            double base=Double.NaN;
            for(String r:readings){
                List<Entry> es=py.get(r);
                if(es!=null)for(Entry e:es)
                    if(e.word.equals(ch)&&(Double.isNaN(base)||e.score>base))base=e.score;
            }
            if(Double.isNaN(base))continue; // character not in lexicon
            for(int i=0;i<readings.length;i++){
                String r=readings[i];
                List<Entry> es=py.computeIfAbsent(r,k->new ArrayList<>());
                boolean have=false;
                for(Entry e:es)if(e.word.equals(ch)){have=true;break;}
                if(have)continue;
                // alternate reading penalised by list order, same as
                // the lexicon build; rare readings no word uses are
                // penalised far more （但 tan must not beat 谈）
                double pen=supported.contains(ch+"\u0001"+r)
                    ?0.6+0.5*i:5.5+0.5*i;
                es.add(new Entry(ch,new String[]{r},base-pen));
                syl.add(r);
            }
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
    public void setUserCount(Map<String,Integer> m){userCount.clear();userCount.putAll(m);clearDecodeCache();}
    public void learn(String w){
        userCount.merge(w,1,(a,b)->Math.min(999,a+b));clearDecodeCache();}
    public Map<String,Integer> userCounts(){return new HashMap<>(userCount);}
    public boolean hasUserCount(String w){return userCount.containsKey(w);}

    // ---- candidate governance (v2.7.36, local only) ----
    // Three explicit user signals, all stored on-device in their
    // own preference keys (existing personal-data formats are
    // untouched, so an upgrade keeps every learned word/setting):
    //  * correction ledger: the user replaced a committed word A
    //    with B for the same typed code in the same context ->
    //    B leads next time that code+context is typed (user-taught
    //    outranks exact/fuzzy/prefix layers);
    //  * pin: long-press a candidate -> 置顶， it leads whenever it
    //    is among the candidates for the typed code;
    //  * demote: long-press -> 减少推荐， pushed out of the front
    //    four and penalised in scoring, still findable by scroll;
    //  * forget: long-press -> 删除学习记录， drops every local
    //    learned trace of that word (counts/phrase/ledger/pin).
    private final Map<String,String> ledger=new LinkedHashMap<>(); // code|ctx2 -> word
    private final Map<String,Integer> ledgerCount=new HashMap<>();
    private final Set<String> candPins=new LinkedHashSet<>();
    private final Map<String,Integer> candDemotes=new HashMap<>();
    private static String ctxTail(String prev){
        if(prev==null)return "";
        String t=stripSentencePunct(prev);
        return t.length()<=2?t:t.substring(t.length()-2);
    }
    public synchronized void noteCorrection(String code,String prev,
                                            String rejected,String chosen){
        if(code==null||code.isEmpty()||chosen==null||chosen.isEmpty()
           ||chosen.equals(rejected))return;
        String core=stripSentencePunct(chosen);
        if(core.isEmpty()||!allHan(core))return;
        String key=code.replace("'","")+"|"+ctxTail(prev);
        ledger.remove(key);ledger.put(key,core); // refresh recency
        ledgerCount.merge(key,1,Integer::sum);
        while(ledger.size()>500){
            String eldest=ledger.keySet().iterator().next();
            ledger.remove(eldest);ledgerCount.remove(eldest);
        }
        clearDecodeCache();
    }
    public synchronized void pinCandidate(String w){
        if(w==null||w.isEmpty())return;
        String core=stripSentencePunct(w);
        candDemotes.remove(core);candPins.add(core);clearDecodeCache();
    }
    public synchronized void demoteCandidate(String w){
        if(w==null||w.isEmpty())return;
        String core=stripSentencePunct(w);
        candPins.remove(core);
        candDemotes.merge(core,1,(a,b)->Math.min(3,a+b));
        clearDecodeCache();
    }
    public synchronized void forgetLearning(String w){
        if(w==null||w.isEmpty())return;
        String core=stripSentencePunct(w);
        userCount.remove(core);
        phraseCount.remove(core);phrasePy.remove(core);
        phraseSeen.remove(core);phraseWhole.remove(core);
        userWordPy.remove(core);
        candPins.remove(core);candDemotes.remove(core);
        ledger.entrySet().removeIf(en->en.getValue().equals(core));
        phraseVersion++;predMemo.clear();clearDecodeCache();
    }
    /** Weekly decay tick: compress runaway personal counts toward
     *  a soft cap so one ancient habit cannot dominate forever.
     *  Small counts (including a phrase's 2nd-occurrence activation)
     *  are never touched, so nothing the user relies on vanishes. */
    public synchronized boolean decayTick(){
        boolean changed=false;
        for(Map.Entry<String,Integer> en:userCount.entrySet())
            if(en.getValue()>24){en.setValue(24+(en.getValue()-24)/2);changed=true;}
        for(Map.Entry<String,Integer> en:phraseCount.entrySet())
            if(en.getValue()>24){en.setValue(24+(en.getValue()-24)/2);changed=true;}
        if(changed){phraseVersion++;predMemo.clear();clearDecodeCache();}
        return changed;
    }
    // persistence: plain-text encodings, han/alnum fields only
    public synchronized String encodeLedger(){
        StringBuilder sb=new StringBuilder();
        for(Map.Entry<String,String> en:ledger.entrySet())
            sb.append(en.getKey()).append('|').append(en.getValue())
              .append('|').append(ledgerCount.getOrDefault(en.getKey(),1)).append(';');
        return sb.toString();
    }
    public synchronized String encodePins(){return String.join(";",candPins);}
    public synchronized String encodeDemotes(){
        StringBuilder sb=new StringBuilder();
        for(Map.Entry<String,Integer> en:candDemotes.entrySet())
            sb.append(en.getKey()).append('=').append(en.getValue()).append(';');
        return sb.toString();
    }
    public synchronized void setGovernance(String led,String pins,String demotes){
        ledger.clear();ledgerCount.clear();candPins.clear();candDemotes.clear();
        if(led!=null)for(String kv:led.split(";")){
            String[] p=kv.split("\\|");
            if(p.length!=4||p[2].isEmpty())continue;
            ledger.put(p[0]+"|"+p[1],p[2]);
            try{ledgerCount.put(p[0]+"|"+p[1],Integer.parseInt(p[3]));}
            catch(Exception ignored){}
        }
        if(pins!=null)for(String w:pins.split(";"))if(!w.isEmpty())candPins.add(w);
        if(demotes!=null)for(String kv:demotes.split(";")){
            String[] p=kv.split("=");
            if(p.length!=2)continue;
            try{candDemotes.put(p[0],Integer.parseInt(p[1]));}
            catch(Exception ignored){}
        }
        clearDecodeCache();
    }
    /** Does this word's reading match the typed code (full pinyin,
     *  initials, or either in 9-key digits)? Ledger insertion is
     *  only allowed on a match, so a taught word can never be
     *  offered for a code it does not spell. */
    private boolean wordMatchesCode(String word,String code,boolean nine){
        String[] syl=syllablesOf(word);
        if(syl==null)return false;
        String full=String.join("",syl);
        StringBuilder ini=new StringBuilder();
        for(String sy:syl)ini.append(sy.charAt(0));
        if(nine)return digitCode(full).equals(code)
                      ||digitCode(ini.toString()).equals(code);
        return full.equals(code)||ini.toString().equals(code);
    }
    /** Final governance pass over a candidate list (v2.7.36):
     *  demoted out of the front four, then pinned to the front,
     *  then the correction-ledger word for this code+context to
     *  the very front. Layering below this (exact complete >
     *  exact tolerant > incomplete exact > incomplete tolerant,
     *  fuzzy/jianpin never burying an exact match) is unchanged. */
    private List<Cand> applyGovernance(List<Cand> out,String code,
                                       String prev,boolean nine){
        if(out.size()<2||code==null||code.isEmpty())return out;
        String clean=code.replace("'","");
        if(!candDemotes.isEmpty()&&out.size()>4){
            List<Cand> front=new ArrayList<>(),held=new ArrayList<>(),
                       rest=new ArrayList<>();
            for(int i=0;i<out.size();i++){
                Cand c=out.get(i);
                if(i<4&&candDemotes.containsKey(stripSentencePunct(c.text)))
                    held.add(c);
                else if(front.size()<4)front.add(c);
                else rest.add(c);
            }
            if(!held.isEmpty()){
                List<Cand> next=new ArrayList<>(front);
                next.addAll(held);next.addAll(rest);out=next;
            }
        }
        if(!candPins.isEmpty()){
            for(int i=1;i<out.size();i++){
                if(candPins.contains(stripSentencePunct(out.get(i).text))){
                    Cand c=out.remove(i);out.add(0,c);break;
                }
            }
        }
        String taught=ledger.get(clean+"|"+ctxTail(prev));
        if(taught!=null){
            int at=-1;
            for(int i=0;i<out.size();i++)
                if(stripSentencePunct(out.get(i).text).equals(taught)){at=i;break;}
            if(at>0){Cand c=out.remove(at);out.add(0,c);}
            else if(at<0&&wordMatchesCode(taught,clean,nine))
                out.add(0,new Cand(taught,clean.length()));
        }
        return out;
    }
    /** User-created words (picked character by character, e.g. 组+词
     *  when 组词 was not in the lexicon): learn() alone only counts,
     *  and a word with no lexicon entry can never become a candidate,
     *  so the word is inserted as a real entry keyed by its pinyin.
     *  Next time its pinyin is typed it appears directly, ranked by
     *  personal memory like any learned word. Copy-on-write maps:
     *  candidate computation reads them on a background thread. */
    private volatile Map<String,List<Entry>> userByPy=Collections.emptyMap();
    private final Map<String,String> userWordPy=new java.util.concurrent.ConcurrentHashMap<>();
    public Map<String,String> userWordPinyin(){return new HashMap<>(userWordPy);}
    public synchronized void addUserWord(String word,String[] syl){
        if(word==null||word.length()<2||syl==null||syl.length!=word.length())return;
        String py=String.join("",syl);
        if(userWordPy.containsKey(word))return;
        // already a lexicon word with this reading: counting is enough
        List<Entry> es=byPy.get(py);
        if(es!=null)for(Entry e:es)if(e.word.equals(word))return;
        Entry e=new Entry(word,syl,-8.8);
        Map<String,List<Entry>> next=new HashMap<>(userByPy);
        List<Entry> l=new ArrayList<>(next.getOrDefault(py,Collections.emptyList()));
        l.add(e);next.put(py,Collections.unmodifiableList(l));
        userByPy=next;
        userWordPy.put(word,String.join("'",syl)); // syllable-separated: joined form is ambiguous （西安 xian)
        if(byCode!=null){
            String code=digitCode(py);
            List<Entry> cl=new ArrayList<>(byCode.getOrDefault(code,Collections.emptyList()));
            cl.add(e);byCode.put(code,cl);
        }
        // personal words must be reachable by jianpin too
        if(byInitials!=null){addInitials(e);
            StringBuilder sb=new StringBuilder();
            for(String sy:syl)sb.append(sy.charAt(0));
            byInitials.get(sb.toString()).sort((a,b)->Double.compare(b.score,a.score));}
        if(byInitials9!=null)addInitials9(e,true);
        clearDecodeCache();
    }
    private List<Entry> userEntries(String py){
        List<Entry> l=userByPy.get(py);
        return l==null?Collections.emptyList():l;
    }

    // ---- sentence punctuation + symbol candidates (v2.7.12) ----
    // Personal phrases and whole-sentence decodes are offered WITH
    // the sentence-final punctuation their makeup calls for
    // (question -> ？, exclamation/imperative -> ！, statement ->
    // 。), punctuated variant first, plain variant right after;
    // Settings can turn it off (autoPunct, default on). Only
    // sentence-like candidates (>=4 chars, or >=3 ending in a
    // question particle) get a variant, so short words and the
    // 996 谢谢你 jianpin order are untouched. Learning always
    // counts the bare text: with/without punctuation is ONE phrase.
    public boolean autoPunct=true;
    private static final String SENT_PUNCT="。！？；…";
    public static String stripSentencePunct(String t){
        if(t==null)return null;
        int n=t.length();
        while(n>0&&SENT_PUNCT.indexOf(t.charAt(n-1))>=0)n--;
        return t.substring(0,n);
    }
    /** Sentence-final punctuation for a bare Han text, "" if none
     *  should be added (already punctuated / too short / not Han). */
    public static String sentencePunct(String t){
        if(t==null||t.isEmpty()||!allHan(t))return "";
        String[] qEnd={"吗","呢","么","嘛"};
        String[] qWord={"为什么","怎么","什么","谁","哪里","哪儿","哪个","哪位",
            "是不是","有没有","能不能","好不好","对不对","行不行","要不要",
            "会不会","可不可以","难道","何时","多少","几岁","几点","几个","几次"};
        for(String q:qEnd)if(t.endsWith(q))return t.length()>=3?"？":"";
        for(String q:qWord)if(t.contains(q))return t.length()>=4?"？":"";
        // strong exclamations count from 3 chars （太好了/真好）;
        // 谢谢你 stays plain so the 996 jianpin order is untouched
        String[] exStrong={"太好了","太棒了","真好","好极了","恭喜","加油","救命"};
        if(t.length()>=3)for(String x:exStrong)if(t.contains(x))return "！";
        if(t.length()<4)return "";
        String[] exWord={"谢谢","一定要","千万","快点","别","不要",
            "不许","生日快乐","新年快乐","欢迎"};
        for(String x:exWord)if(t.contains(x))return "！";
        if(t.endsWith("啊")||t.endsWith("呀")||t.endsWith("哇")||t.endsWith("啦"))return "！";
        if((t.startsWith("太")||t.startsWith("真")||t.startsWith("好"))&&t.endsWith("了"))return "！";
        if(t.startsWith("快")||t.startsWith("请勿"))return "！";
        return "。";
    }
    /** Punctuated variant of a candidate, or null if none applies. */
    public String punctVariant(String t){
        if(!autoPunct)return null;
        String p=sentencePunct(t);
        return p.isEmpty()?null:t+p;
    }
    // Symbol-by-name candidates: typing the name (jianpin or full
    // pinyin, 9-key initials/full digit code) offers the symbol
    // itself. Symbol use counts live in userCount under the symbol
    // text (persisted with personal words, local only), so a
    // symbol the user just used ranks earlier next time.
    // name, full pinyin, symbol, jianpin initials. Exhaustive
    // common-name table (v2.7.14): currency / punctuation / math /
    // units / greek / everyday marks -- typing the Chinese name
    // (jianpin, full pinyin, or 9-key code) offers the symbol.
    static final String[][] SYMBOLS={
        {"美元","meiyuan","$","my"},
        {"美金","meijin","$","mj"},
        {"欧元","ouyuan","€","oy"},
        {"英镑","yingbang","£","yb"},
        {"日元","riyuan","¥","ry"},
        {"人民币","renminbi","¥","rmb"},
        {"人民币","renminbi","￥","rmb"},
        {"韩元","hanyuan","₩","hy"},
        {"卢布","lubu","₽","lb"},
        {"卢比","lubi","₹","lb"},
        {"泰铢","taizhu","฿","tz"},
        {"越南盾","yuenandun","₫","ynd"},
        {"比特币","bitebi","₿","btb"},
        {"美分","meifen","¢","mf"},
                {"通用货币","tongyonghuobi","¤","tyhb"},
        {"货币符号","huobifuhao","¤","hbfh"},
        {"新台币","xintaibi","NT$","xtb"},
        {"港币","gangbi","HK$","gb"},
        {"港元","gangyuan","HK$","gy"},
        {"澳元","aoyuan","A$","ay"},
        {"加元","jiayuan","C$","jy"},
        {"瑞郎","ruilang","CHF","rl"},
        {"里拉","lila","₺","ll"},
        {"谢克尔","xiekeer","₪","xke"},
        {"格里夫纳","gelifuna","₴","glfn"},
        {"坚戈","jiange","₸","jg"},
        {"基普","jipu","₭","jp"},
        {"图格里克","tugelike","₮","tglk"},
        {"比索","bisuo","₱","bs"},
        {"瓜拉尼","gualani","₲","gln"},
        {"塞地","saidi","₵","sd"},
        {"澳币","aobi","₳","ab"},
        {"克鲁赛罗","kelusailuo","₢","klsl"},
        {"法郎","falang","₣","fl"},
        {"里弗尔","lifuer","₤","lfe"},
        {"米尔","mier","₥","me"},
        {"奈拉","naila","₦","nl"},
        {"比塞塔","bisaita","₧","bst"},
        {"卢比符号","lubifuhao","₨","lbfh"},
        {"韩元符号","hanyuanfuhao","₩","hyfh"},
        {"德拉克马","delakema","₯","dlkm"},
        {"芬尼","fenni","₰","fn"},
        {"埃斯库多","aisikuduo","₶","aiskd"},
        {"感叹号","gantanhao","！","gth"},
        {"问号","wenhao","？","wh"},
        {"句号","juhao","。","jh"},
        {"逗号","douhao","，","dh"},
        {"冒号","maohao","：","mh"},
        {"分号","fenhao","；","fh"},
        {"顿号","dunhao","、","dh"},
        {"省略号","shengluehao","……","slh"},
        {"破折号","pozhehao","——","pzh"},
        {"引号","yinhao","“”","yh"},
        {"双引号","shuangyinhao","“”","syh"},
        {"单引号","danyinhao","‘’","dyh"},
        {"括号","kuohao","（）","kh"},
        {"圆括号","yuankuohao","（）","ykh"},
        {"左括号","zuokuohao","（","zkh"},
        {"右括号","youkuohao","）","ykh"},
        {"书名号","shuminghao","《》","smh"},
        {"方括号","fangkuohao","【】","fkh"},
        {"中括号","zhongkuohao","[]","zkh"},
        {"大括号","dakuohao","{}","dkh"},
        {"花括号","huakuohao","{}","hkh"},
        {"尖括号","jiankuohao","<>","jkh"},
        {"斜杠","xiegang","/","xg"},
        {"反斜杠","fanxiegang","\\","fxg"},
        {"竖线","shuxian","|","sx"},
        {"波浪号","bolanghao","~","blh"},
        {"波浪线","bolangxian","～","blx"},
        {"间隔号","jiangehao","·","jgh"},
        {"连接号","lianjiehao","-","ljh"},
        {"下划线","xiahuaxian","_","xhx"},
        {"着重号","zhuozhonghao","·","zzh"},
        {"专名号","zhuanminghao","＿","zmh"},
        {"加号","jiahao","+","jh"},
        {"减号","jianhao","-","jh"},
        {"乘号","chenghao","×","ch"},
        {"除号","chuhao","÷","ch"},
        {"等号","denghao","=","dh"},
        {"约等于","yuedengyu","≈","ydy"},
        {"不等于","budengyu","≠","bdy"},
        {"大于","dayu",">","dy"},
        {"小于","xiaoyu","<","xy"},
        {"大于号","dayuhao",">","dyh"},
        {"小于号","xiaoyuhao","<","xyh"},
        {"大于等于","dayudengyu","≥","dydy"},
        {"小于等于","xiaoyudengyu","≤","xydy"},
        {"百分号","baifenhao","%","bfh"},
        {"千分号","qianfenhao","‰","qfh"},
        {"万分号","wanfenhao","‱","wfh"},
        {"平方","pingfang","²","pf"},
        {"立方","lifang","³","lf"},
        {"根号","genhao","√","gh"},
        {"立方根","lifanggen","∛","lfg"},
        {"无穷","wuqiong","∞","wq"},
        {"无穷大","wuqiongda","∞","wqd"},
        {"正负","zhengfu","±","zf"},
        {"正负号","zhengfuhao","±","zfh"},
                {"摄氏度","sheshidu","℃","ssd"},
        {"华氏度","huashidu","℉","hsd"},
        {"求和","qiuhe","∑","qh"},
        {"积分","jifen","∫","jf"},
        {"乘积","chengji","∏","cj"},
        {"属于","shuyu","∈","sy"},
        {"不属于","bushuyu","∉","bsy"},
        {"垂直","chuizhi","⊥","cz"},{"角度","jiaodu","∠","jd"},
        {"平行","pingxing","∥","px"},
                {"三角形","sanjiaoxing","△","sjx"},
        {"倒三角形","daosanjiaoxing","▽","dsjx"},
        {"圆圈","yuanquan","○","yq"},
        {"方块","fangkuai","□","fk"},
        {"菱形","lingxing","◇","lx"},
        {"实心菱形","shixinlingxing","◆","sxlx"},
        {"子集","ziji","⊂","zj"},
        {"并集","bingji","∪","bj"},
        {"交集","jiaoji","∩","jj"},
        {"空集","kongji","∅","kj"},
        {"因为","yinwei","∵","yw"},
        {"所以","suoyi","∴","sy"},
        {"比例","bili","∝","bl"},
        {"相似","xiangsi","∽","xs"},
        {"全等","quandeng","≌","qd"},
        {"偏导","piandao","∂","pd"},
        {"梯度","tidu","∇","td"},
        {"任意","renyi","∀","ry"},
        {"存在","cunzai","∃","cz"},
        {"逻辑与","luojiyu","∧","ljy"},
        {"逻辑或","luojihuo","∨","ljh"},
                {"推出","tuichu","⇒","tc"},
        {"等价","dengjia","⇔","dj"},
        {"星号","xinghao","*","xh"},
        {"五角星","wujiaoxing","★","wjx"},
        {"星星","xingxing","☆","xx"},
        {"井号","jinghao","#","jh"},
        {"艾特","aite","@","at"},
        {"与号","yuhao","&","yh"},
        {"和号","hehao","&","hh"},
        {"箭头","jiantou","→","jt"},
        {"右箭头","youjiantou","→","yjt"},
        {"左箭头","zuojiantou","←","zjt"},
        {"上箭头","shangjiantou","↑","sjt"},
        {"下箭头","xiajiantou","↓","xjt"},
        {"双向箭头","shuangxiangjiantou","↔","sxjt"},
        {"爱心","aixin","♥","ax"},
        {"红心","hongxin","❤","hx"},
        {"黑桃","heitao","♠","ht"},
        {"红桃","hongtao","♥","ht"},
        {"梅花","meihua","♣","mh"},
        {"方片","fangpian","♦","fp"},
        {"对号","duihao","✓","dh"},
        {"错号","cuohao","✗","ch"},
        {"叉号","chahao","✕","ch"},
        {"版权","banquan","©","bq"},
        {"注册商标","zhuceshangbiao","®","zcsb"},
        {"商标","shangbiao","™","sb"},
        {"段落","duanluo","§","dl"},
        {"段落符号","duanluofuhao","§","dlfh"},
        {"圆圈一","yuanquanyi","①","yqy"},
        {"圆圈二","yuanquaner","②","yqe"},
        {"圆圈三","yuanquansan","③","yqs"},
        {"音符","yinfu","♪","yf"},
        {"太阳","taiyang","☀","ty"},
        {"云朵","yunduo","☁","yd"},
        {"雨伞","yusan","☂","ys"},
        {"雪人","xueren","☃","xr"},
        {"雪花","xuehua","❄","xh"},
        {"电话","dianhua","☎","dh"},
        {"邮件","youjian","✉","yj"},
        {"剪刀","jiandao","✂","jd"},
        {"铅笔","qianbi","✎","qb"},
        {"警告","jinggao","⚠","jg"},
        {"回收","huishou","♻","hs"},
        {"男性","nanxing","♂","nx"},
        {"女性","nvxing","♀","nvx"},
        {"太极","taiji","☯","tj"},
        {"和平","heping","☮","hp"},
        {"飞机","feiji","✈","fj"},
        {"闪电","shandian","⚡","sd"},
        {"火焰","huoyan","🔥","hy"},
        {"礼物","liwu","🎁","lw"},
        {"毫米","haomi","㎜","hm"},
        {"厘米","limi","㎝","lm"},
        {"千米","qianmi","㎞","qm"},
        {"平方米","pingfangmi","㎡","pfm"},
        {"立方米","lifangmi","㎥","lfm"},
        {"千克","qianke","㎏","qk"},
        {"毫升","haosheng","㎖","hs"},
                {"分钟","fenzhong","′","fz"},
                {"公斤","gongjin","㎏","gj"},
        {"公里","gongli","㎞","gl"},
        {"阿尔法","aerfa","α","aef"},
        {"贝塔","beita","β","bt"},
        {"伽马","jiama","γ","jm"},
        {"德尔塔","deerta","δ","det"},
                {"圆周率","yuanzhoulv","π","yzl"},
        {"西格玛","xigema","σ","xgm"},
        {"欧米伽","oumijia","ω","omj"},
        {"兰姆达","lanmuda","λ","lmd"},
                        {"塞塔","saita","θ","st"},
        {"艾普西龙","aipuxilong","ε","apxl"},
        {"泽塔","zeta","ζ","zt"},
        {"伊塔","yita","η","yt"},
        {"约塔","yueta","ι","yt"},
        {"卡帕","kapa","κ","kp"},
                {"克西","kexi","ξ","kx"},
        {"奥密克戎","aomikerong","ο","amkr"},
                        {"宇普西龙","yupuxilong","υ","ypxl"},
                {"普赛","pusai","ψ","ps"}};
    /** Symbol name table (audit/tests): name,py,symbol,initials. */
    public static String[][] symbolTable(){return SYMBOLS;}
    public void learnSymbol(String sym){
        if(sym==null||sym.isEmpty())return;
        for(String[] x:SYMBOLS)if(x[2].equals(sym)){
            userCount.merge(sym,1,Integer::sum);return;}
        if(sym.length()==1&&"，。？！；：、".contains(sym))
            userCount.merge(sym,1,Integer::sum);
    }
    public int symbolCount(String sym){return userCount.getOrDefault(sym,0);}
    /** Symbols matching the typed key: exact name/initials first
     *  (front=true), then prefix matches. Ordered by personal
     *  symbol use count, then table order. */
    private List<String[]> symbolMatches(String key,boolean nine,boolean exact){
        List<String[]> hits=new ArrayList<>();
        if(key==null||key.length()<2)return Collections.emptyList();
        // prefix matches need enough key to mean it: a 2-digit
        // 9-key code prefixes dozens of symbol names and pushed
        // 中国/谢谢/今天 out of the jianpin front (v2.7.12 test)
        // 9-key 2-digit initials exact (69=my 美元） is allowed in
        // prefix position (after the front block, so 没有 keeps
        // the front at 69 while $ is still reachable)
        if(!exact&&key.length()<(nine?2:3))return Collections.emptyList();
        for(String[] x:SYMBOLS){
            String ini=x[3];
            boolean hit;
            if(nine){
                String ini9=digitCode(ini),full9=digitCode(x[1]);
                // 2-digit initials code collides with common
                // jianpin (94=中国 and wh/yh/xg): exact initials
                // need >=3 digits on 9-key, full code always ok
                hit=exact?((key.length()>=3&&key.equals(ini9))||key.equals(full9))
                         :key.length()<4?key.equals(ini9)
                         :(ini9.startsWith(key)||full9.startsWith(key));
            }else{
                hit=exact?(key.equals(ini)||key.equals(x[1]))
                         :(ini.startsWith(key)||x[1].startsWith(key));
            }
            // exact single syllable typed (jin/chen/shu): initials-only
            // symbol hits must not sit at #2 ahead of common chars;
            // only a full symbol-name match survives
            if(hit&&(nine?LEGAL_CODES.contains(key):LEGAL.contains(key))
               &&!(nine?key.equals(digitCode(x[1])):key.equals(x[1])))hit=false;
            if(hit)hits.add(x);
        }
        hits.sort((a,b)->Integer.compare(symbolCount(b[2]),symbolCount(a[2])));
        List<String[]> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(String[] x:hits){
            if(seen.add(x[2]))out.add(x);
            if(!exact&&out.size()>=3)break; // prefix symbols: cap flood
        }
        return out;
    }
    /** Exact symbol-name candidates (v2.7.15, user rule: first
     *  place stays with a Han word, symbol second/third). Full
     *  pinyin / full 9-key code and 3+ letter initials promote
     *  the symbol's Han name to first （美元->$ second, 感叹号->！
     *  second); 2-letter initials keep the natural Han word
     *  first (my -> 没有， $ second). Long initials with no Han
     *  decode at all (tyhb) get the name word first too, so a
     *  symbol never leads the list. */
    private boolean insertExactSymbols(LinkedHashMap<String,Cand> cand,
                                       List<String[]> pairs,int consumed,
                                       String key,boolean nine){
        if(pairs.isEmpty())return true;
        List<String> names=new ArrayList<>(),syms=new ArrayList<>();
        boolean promote=false;
        for(String[] x:pairs){
            boolean full=nine?key.equals(digitCode(x[1])):key.equals(x[1]);
            if(full||x[3].length()>=3)promote=true;
            if(!names.contains(x[0]))names.add(x[0]);
            if(!syms.contains(x[2]))syms.add(x[2]);
        }
        List<Map.Entry<String,Cand>> rest=new ArrayList<>(cand.entrySet());
        // v2.7.27 field bug: a full 9-key code is NOT an exact name
        // match -- keyi and kexi share code 5394, so promoting the
        // symbol name put 克西/ξ ahead of 可以. On 9-key promote
        // only when the natural decode already IS the symbol name
        // （美元/感叹号） or the user personally uses the symbol;
        // otherwise the common Han word keeps first place and the
        // symbol sits second, still one tap away.
        if(nine&&promote&&!rest.isEmpty()
           &&!names.contains(rest.get(0).getKey())){
            boolean personal=false;
            for(String sym:syms)if(symbolCount(sym)>=2)personal=true;
            // only demote when the natural decode is FAR commoner
            // than the symbol name （可以 -6.7 vs 克西 -14.2);
            // near-ties keep promotion （问号 -13.0 vs 问好 -13.2:
            // typing wenhao means the symbol name)
            Entry firstE=byWord.get(rest.get(0).getKey());
            double firstScore=firstE==null?-99:firstE.score;
            double nameScore=-99;
            for(String n:names){Entry ne=byWord.get(n);
                if(ne!=null)nameScore=Math.max(nameScore,ne.score);}
            if(!personal&&firstScore-nameScore>4.0)promote=false;
        }
        cand.clear();
        if(promote||rest.isEmpty()){
            for(String n:names)cand.putIfAbsent(n,new Cand(n,consumed));
            for(String sym:syms)cand.putIfAbsent(sym,new Cand(sym,consumed));
        }else{
            Map.Entry<String,Cand> first=rest.remove(0);
            cand.put(first.getKey(),first.getValue());
            for(String sym:syms)cand.putIfAbsent(sym,new Cand(sym,consumed));
        }
        for(Map.Entry<String,Cand> e:rest)cand.putIfAbsent(e.getKey(),e.getValue());
        return true;
    }
    /** Append prefix-symbol candidates; false if no Han candidate
     *  yet (a symbol must never lead the list). */
    private boolean appendSymbols(LinkedHashMap<String,Cand> cand,
                                  List<String[]> pairs,int consumed){
        if(pairs.isEmpty())return true;
        if(cand.isEmpty())return false;
        for(String[] x:pairs)cand.putIfAbsent(x[2],new Cand(x[2],consumed));
        return true;
    }
    /** Punctuation for the association row after committed text:
     *  mood of the sentence first （？ for questions, ！ for
     *  exclamations, 。 otherwise), personal symbol frequency
     *  breaks ties / lifts a just-used symbol. */
    public List<String> assocPunct(String prev){
        String mood=sentencePunct(stripSentencePunct(prev==null?"":prev));
        List<String> base=new ArrayList<>(Arrays.asList("。","？","！","，","、","；","："));
        base.sort((a,b)->{
            int sa=(a.equals(mood)?100:0)+symbolCount(a)*3
                  +("，。？！".contains(a)?2:0);
            int sb=(b.equals(mood)?100:0)+symbolCount(b)*3
                  +("，。？！".contains(b)?2:0);
            return Integer.compare(sb,sa);
        });
        return base;
    }

    // ---- personal phrase jianpin learning (v2.7.11) ----
    // EVERY repeated Chinese sequence the user commits is learned,
    // no whitelist: commits accumulate into a run (punctuation /
    // newline / app switch / >30s gap breaks it); on break the
    // whole run (3-12 chars) is counted once, longer runs count
    // their 6-12 char substrings so repeated chunks inside long
    // sentences are learned too. The run is a plain char+syllable
    // sequence, so the same sentence committed whole, word by
    // word or char by char merges into ONE counter. A phrase
    // becomes a jianpin candidate only from its 2nd occurrence;
    // readings are the syllables actually typed/committed, never
    // re-guessed. Local only, never uploaded; password fields
    // never feed this (ImeService gates it).
    public static final int PHRASE_MIN=3,PHRASE_MAX=12,PHRASE_CAP=2000;
    private final Map<String,Integer> phraseCount=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,String> phrasePy=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,Long> phraseSeen=new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<String> phraseWhole=Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private final Map<String,Entry> phraseEntries=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,List<String>> phraseByInitials=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,List<String>> phraseByCode9=new java.util.concurrent.ConcurrentHashMap<>();
    // v2.7.16 perf: per-phrase precomputed codes {ini,ini9,full,full9}
    // + prediction memo; phrasePredict used to recompute codes for
    // every phrase on every keystroke, several times per query.
    private final Map<String,String[]> phraseCodes=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,List<Entry>> predMemo=new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int phraseVersion=0;
    private final Map<String,String[]> sylCache=new java.util.concurrent.ConcurrentHashMap<>();
    // top single chars per initial letter, built once (v2.7.16:
    // single-key exact match used to scan all 387k lexicon entries
    // AND call phrasePredict inside the loop: 30-50ms desktop,
    // worse on phone -- the fast-typing lag the user felt)
    private volatile Map<Character,List<Entry>> topSingles=null;
    /** Prebuild lazy indexes on the loader thread so the first
     *  keystroke never pays index construction (v2.7.16: first
     *  9/w key spiked 80-170ms building them on demand). */
    public void warmUp(){
        try{
            ensureByCode();topSingles();initialsIndex();fuzzyIndex();wordPrefixIdx();associate("你好",5);
            buildNeighborMaps();
            // run both decode paths once so first real keystroke does
            // not pay class-loading/JIT/index cold costs
            candidates9C("64426","",5,null);
            candidatesC("nihao","",5);
        }catch(Throwable ignored){}
    }
    /** Instant approximate 9-key pinyin display from the static legal
     *  syllable table only (greedy longest code match, most common
     *  syllable per code). No lexicon access, safe before load and on
     *  the UI thread; the real decode display replaces it. */
    private static final Map<String,String> CODE_TO_SYL=new HashMap<>();
    static{
        // common syllable first per digit code (display only)
        String[] pref={"de","le","shi","wo","ni","ta","men","zhe","na","you","ren","zai","bu","yi","ge","shang","lai","dao","shuo","xiang","hao","ma","ne","ba","a","er","san","si","wu","liu","qi","ba","jiu","shi","tian","nian","yue","ri","jin","ming","zuo","xian","hou","qian","li","wai","da","xiao","duo","shao","hen","dou","ye","hai","jiu","hui","neng","ke","yi","yao","xiang","kan","ting","chi","he","mai","qu","hui","jia","xue","sheng","lao","shi","peng","you","zhong","guo","han","yu","ying","wen"};
        for(String sy:pref)CODE_TO_SYL.putIfAbsent(digitCode(sy),sy);
        for(String sy:LEGAL)CODE_TO_SYL.putIfAbsent(digitCode(sy),sy);
    }
    public static String quickPy9(String code){
        if(code==null||code.isEmpty())return "";
        StringBuilder out=new StringBuilder();
        int i=0;
        while(i<code.length()){
            String best=null;int bl=0;
            for(int j=Math.min(code.length(),i+6);j>i;j--){
                String sy=CODE_TO_SYL.get(code.substring(i,j));
                if(sy!=null&&j-i>=2){best=sy;bl=j-i;break;}
            }
            if(best==null){ // single digit / tail: show as-is chunk
                if(out.length()>0)out.append('\'');
                out.append(code.substring(i));break;
            }
            if(out.length()>0)out.append('\'');
            out.append(best);i+=bl;
        }
        return out.toString();
    }
    private Map<Character,List<Entry>> topSingles(){
        Map<Character,List<Entry>> m=topSingles;
        if(m!=null)return m;
        synchronized(this){
            if(topSingles!=null)return topSingles;
            Map<Character,List<Entry>> mm=new HashMap<>();
            for(Entry e:byWord.values()){
                if(e.word.length()!=1||e.syl.length!=1||e.syl[0].isEmpty())continue;
                mm.computeIfAbsent(e.syl[0].charAt(0),k->new ArrayList<>()).add(e);
            }
            for(List<Entry> l:mm.values()){
                l.sort((a,b)->Double.compare(b.score+commonBoost(b.word),
                                              a.score+commonBoost(a.word)));
                if(l.size()>80)l.subList(80,l.size()).clear();
            }
            topSingles=mm;return mm;
        }
    }
    private long phraseSeq=0;
    private final StringBuilder runText=new StringBuilder();
    private final List<String> runSyl=new ArrayList<>();
    private long runLastAt=0;
    private static boolean allHan(String t){
        if(t==null||t.isEmpty())return false;
        for(int i=0;i<t.length();i++){char c=t.charAt(i);if(c<0x4e00||c>0x9fff)return false;}
        return true;
    }
    /** Syllables for a committed text with no typed code
     *  (handwriting/voice/association): lexicon reading of the
     *  word itself, else per-character primary reading. */
    public String[] syllablesOf(String text){
        if(!allHan(text))return null;
        String[] cached=sylCache.get(text);
        if(cached!=null)return cached.clone();
        Entry e=byWord.get(text);
        if(e!=null&&e.syl.length==text.length())return e.syl.clone();
        String up=userWordPy.get(text);
        if(up!=null){String[] a=up.split("'");if(a.length==text.length())return a;}
        String[] out=new String[text.length()];
        for(int i=0;i<text.length();i++){
            Entry c=byWord.get(text.substring(i,i+1));
            if(c==null||c.syl.length!=1)return null;
            out[i]=c.syl[0];
        }
        if(sylCache.size()>4096)sylCache.clear();
        sylCache.put(text,out.clone());
        return out;
    }
    public synchronized void noteCommittedPhrase(String text,String[] syl,long now){
        if(!allHan(text)||syl==null||syl.length!=text.length()||text.length()>24)return;
        for(String sy:syl)if(sy==null||!LEGAL.contains(sy))return;
        if(runText.length()>0&&now-runLastAt>30000)breakPhraseRun();
        runText.append(text);runSyl.addAll(Arrays.asList(syl));runLastAt=now;
        if(runText.length()>48)breakPhraseRun(); // bound the buffer
    }
    public synchronized void breakPhraseRun(){
        int n=runText.length();
        if(n>=PHRASE_MIN){
            if(n<=PHRASE_MAX)countPhrase(runText.toString(),
                runSyl.toArray(new String[0]),true);
            else{
                Set<String> done=new HashSet<>();
                for(int len=PHRASE_MAX;len>=6;len--)
                    for(int i=0;i+len<=n;i++){
                        String w=runText.substring(i,i+len);
                        if(done.add(w))countPhrase(w,
                            runSyl.subList(i,i+len).toArray(new String[0]),false);
                    }
            }
        }
        runText.setLength(0);runSyl.clear();
    }
    private void countPhrase(String w,String[] syl,boolean whole){
        phraseVersion++;predMemo.clear();
        int c=phraseCount.merge(w,1,Integer::sum);
        phrasePy.put(w,String.join("'",syl));
        phraseSeen.put(w,++phraseSeq);
        if(whole)phraseWhole.add(w);
        if(c>=2)activatePhrase(w,syl);
        if(phraseCount.size()>PHRASE_CAP)evictPhrases();
    }
    private void activatePhrase(String w,String[] syl){
        addUserWord(w,syl); // real entry: byPy/byCode/initials indexes
        if(phraseEntries.containsKey(w))return;
        Entry e=new Entry(w,syl.clone(),-8.8);
        phraseEntries.put(w,e);
        StringBuilder ini=new StringBuilder(),code=new StringBuilder();
        for(String sy:syl){ini.append(sy.charAt(0));code.append(KEY_OF[sy.charAt(0)-'a']);}
        phraseByInitials.computeIfAbsent(ini.toString(),
            k->Collections.synchronizedList(new ArrayList<>())).add(w);
        phraseByCode9.computeIfAbsent(code.toString(),
            k->Collections.synchronizedList(new ArrayList<>())).add(w);
        phraseCodes.put(w,new String[]{ini.toString(),code.toString(),
            String.join("",syl),digitCode(String.join("",syl))});
        phraseVersion++;predMemo.clear();
    }
    /** Cap 2000: evict lowest-frequency first (substring chunks
     *  before whole sentences, oldest first); a phrase used >=3
     *  times is only evicted when everything is that frequent. */
    private void evictPhrases(){
        List<String> ws=new ArrayList<>(phraseCount.keySet());
        ws.sort((a,b)->{
            int ca=phraseCount.getOrDefault(a,0),cb=phraseCount.getOrDefault(b,0);
            if(ca!=cb)return Integer.compare(ca,cb);
            boolean wa=phraseWhole.contains(a),wb=phraseWhole.contains(b);
            if(wa!=wb)return wa?1:-1;
            return Long.compare(phraseSeen.getOrDefault(a,0L),
                                phraseSeen.getOrDefault(b,0L));
        });
        int target=PHRASE_CAP-200;
        for(String w:ws){
            if(phraseCount.size()<=target)break;
            phraseCount.remove(w);phrasePy.remove(w);phraseSeen.remove(w);
            phraseWhole.remove(w);userWordPy.remove(w);
            // in-memory index entries stay this session (harmless,
            // score boost gone with the counter); not persisted
        }
    }
    public Map<String,Integer> phraseCounts(){return new HashMap<>(phraseCount);}
    public Map<String,String> phrasePinyin(){return new HashMap<>(phrasePy);}
    public synchronized void setPhrases(Map<String,Integer> counts,Map<String,String> py){
        phraseCount.clear();phrasePy.clear();
        if(counts==null||py==null)return;
        for(Map.Entry<String,Integer> e:counts.entrySet()){
            String p=py.get(e.getKey());
            if(p==null||!allHan(e.getKey()))continue;
            String[] syl=p.split("'");
            if(syl.length!=e.getKey().length())continue;
            boolean ok=true;for(String sy:syl)if(!LEGAL.contains(sy))ok=false;
            if(!ok)continue;
            phraseCount.put(e.getKey(),e.getValue());phrasePy.put(e.getKey(),p);
            phraseSeen.put(e.getKey(),++phraseSeq);phraseWhole.add(e.getKey());
            if(e.getValue()>=2)activatePhrase(e.getKey(),syl);
        }
        if(phraseCount.size()>PHRASE_CAP)evictPhrases();
    }
    private double phraseBoost(String w){
        Integer c=phraseCount.get(w);
        if(c==null||c<2)return 0;
        return 1.6+Math.min(6.5,2.0*Math.log(c)); // v2.7.22 habit/frequency PRIMARY tier
    }
    /** Prefix prediction (v2.7.11): learned phrases whose jianpin
     *  code (nine=true) or initials (nine=false) start with the
     *  typed prefix, or whose full pinyin starts with it (9-key:
     *  full digit code, >=4 digits; 26-key: >=4 letters, so one
     *  syllable never triggers it). Most frequent first. */
    // mode: 0 any, 1 strong (full-pinyin prefix of >=2 syllables:
    // wodao/wodaojia/96326 -- phrase beats the half-sentence
    // decode, that IS the requested completion), 2 weak (initials
    // prefix 93/wd, or one syllable of full pinyin wo/96 -- phrase
    // sits right after the whole decode, front and visible)
    private List<Entry> phrasePredict(String key,boolean nine,int mode){
        if(key==null||key.isEmpty())return new ArrayList<>(); // 1 key already predicts
        String memoKey=phraseVersion+"|"+(nine?1:0)+"|"+mode+"|"+key;
        List<Entry> memo=predMemo.get(memoKey);
        if(memo!=null)return memo;
        List<Entry> out=new ArrayList<>();
        for(Entry e:phraseEntries.values()){
            if(phraseCount.getOrDefault(e.word,0)<2)continue;
            String[] codes=phraseCodes.get(e.word);
            if(codes==null){ // phrase activated before this cache existed
                StringBuilder ini=new StringBuilder(),ini9=new StringBuilder();
                for(String sy:e.syl){ini.append(sy.charAt(0));ini9.append(KEY_OF[sy.charAt(0)-'a']);}
                codes=new String[]{ini.toString(),ini9.toString(),e.py,digitCode(e.py)};
                phraseCodes.put(e.word,codes);
            }
            boolean strong=false,weak=false;
            if(nine){
                if(codes[1].length()>key.length()&&codes[1].startsWith(key))weak=true;
                if(codes[3].length()>key.length()&&codes[3].startsWith(key)){
                    if(key.length()>=4)strong=true;else weak=true;
                }
            }else{
                if(!LEGAL.contains(key)&&codes[0].length()>key.length()
                   &&codes[0].startsWith(key))weak=true;
                if(codes[2].length()>key.length()&&codes[2].startsWith(key)){
                    if(key.length()>=4)strong=true;else weak=true;
                }
            }
            if(mode==1?strong:mode==2?(weak&&!strong):(strong||weak))out.add(e);
        }
        out.sort((a,b)->{
            int c=Integer.compare(phraseCount.getOrDefault(b.word,0),
                                  phraseCount.getOrDefault(a.word,0));
            return c!=0?c:Integer.compare(a.word.length(),b.word.length());
        });
        if(predMemo.size()>512)predMemo.clear();
        predMemo.put(memoKey,out);
        return out;
    }
    /** Front ordering (v2.7.12 final spec, supersedes pure
     *  unified frequency): the char/word EXACTLY matching what
     *  was typed comes FIRST (wo -> 我, wodao -> 我到, 93/wd ->
     *  exact-initials word, 9/w -> top char of that initial);
     *  after it, the associated personal phrases/sentences and
     *  personal words by use count, most-used first. Front block
     *  capped at 5 (exact + <=3 phrases + words). */
    private String exactMatch(String key,boolean nine,String decode){
        // a predicted phrase whose head spells the key exactly
        // (96326 -> 我到 heading 我到家了, beating same-code decode
        // 我犯； ncflm -> the phrase itself) is the exact match
        List<Entry> pred0=phrasePredict(key,nine,0);
        if(!pred0.isEmpty()){
            Entry he=pred0.get(0);
            StringBuilder acc=new StringBuilder(),ini=new StringBuilder();
            for(int i=0;i<he.syl.length;i++){
                acc.append(he.syl[i]);
                ini.append(nine?""+KEY_OF[he.syl[i].charAt(0)-'a']
                                :""+he.syl[i].charAt(0));
                if((nine?digitCode(acc.toString()).equals(key)
                        :acc.toString().equals(key))
                   ||(ini.toString().equals(key)
                       &&!(nine?LEGAL_CODES.contains(key):LEGAL.contains(key))))
                    return he.word.substring(0,i+1);
            }
        }
        // full-pinyin exact decode (wo/wodao/wodaojiale, 96/96326):
        // decode syllables spell exactly the typed key
        boolean jianpinKey=nine?(key.length()<=3&&!phrasePredict(key,true,0).isEmpty())
                               :(key.length()<=3&&!LEGAL.contains(key));
        if(decode!=null&&!decode.isEmpty()&&!jianpinKey){
            String[] syl=syllablesOf(decode);
            if(syl!=null){
                String py=String.join("",syl);
                if(nine?digitCode(py).equals(key):py.equals(key))return decode;
            }
        }
        // decode longer than typed key: exact word is the decode
        // prefix whose syllables spell the key (wodao -> 我到 out
        // of decode 我到家了, 96 -> 我)
        if(decode!=null&&!decode.isEmpty()&&!jianpinKey){
            String[] syl=syllablesOf(decode);
            if(syl!=null){
                StringBuilder acc=new StringBuilder();
                for(int i=0;i<syl.length;i++){
                    acc.append(syl[i]);
                    if(nine?digitCode(acc.toString()).equals(key)
                           :acc.toString().equals(key))
                        return decode.substring(0,i+1);
                    if(acc.length()>key.length()&&!nine)break;
                }
            }
        }
        if(key.length()==1){
            // top single char whose initial is on this key (9/w -> 我）.
            // Cached top-80 per initial (v2.7.16 perf fix; was a full
            // 387k-entry scan with phrasePredict inside the loop).
            List<Entry> pred1=phrasePredict(key,nine,0);
            String head=pred1.isEmpty()?null:pred1.get(0).word;
            Entry best=null;double bs=-1e18;
            for(Map.Entry<Character,List<Entry>> en:topSingles().entrySet()){
                char ini=en.getKey();
                if(nine?KEY_OF[ini-'a']!=key.charAt(0):ini!=key.charAt(0))continue;
                for(Entry e:en.getValue()){
                    double sc=e.score+commonBoost(e.word)
                        +Math.min(20,userCount.getOrDefault(e.word,0))*0.5
                        +(head!=null&&head.startsWith(e.word)?8.0:0);
                    if(sc>bs){bs=sc;best=e;}
                }
            }
            return best==null?null:best.word;
        }
        if(nine?LEGAL_CODES.contains(key):LEGAL.contains(key))return decode; // exact syllable: never initials word
        if(key.length()>3)return null; // long key: exact phrase/decode already in pool
        // exact-initials word (93/wd -> 我到）, personal use lifts it;
        // a word that heads the top predicted phrase wins ties
        List<Entry> cand=new ArrayList<>();
        if(nine)cand.addAll(jianpin9(key,""));
        else{
            List<Entry> ini=initialsIndex().get(key);
            if(ini!=null)cand.addAll(ini.subList(0,Math.min(40,ini.size())));
        }
        List<Entry> pred=phrasePredict(key,nine,0);
        String head=pred.isEmpty()?null:pred.get(0).word;
        // the exact word heading the top phrase （我到） may sit below
        // the jianpin index truncation; offer it explicitly
        if(head!=null&&head.length()>=3){
            Entry he=pred.get(0);
            cand.add(new Entry(head.substring(0,2),
                new String[]{he.syl[0],he.syl[1]},-9.0));
        }
        Entry best=null;double bs=-1e18;
        for(Entry e:cand){
            if(e.word.length()>4)continue;
            double sc=score(e,"")+jpBoost(e.word)
                +Math.min(20,userCount.getOrDefault(e.word,0))*1.0
                +(head!=null&&head.startsWith(e.word)?30.0:0);
            if(sc>bs){bs=sc;best=e;}
        }
        if(best!=null)return best.word;
        return decode;
    }
    private List<String> frontBlock(String key,boolean nine,String decode){
        Map<String,int[]> pool=new LinkedHashMap<>(); // text -> {count,class}
        if(!(nine?LEGAL_CODES.contains(key)
                  :LEGAL.contains(key))){ // exact syllable: common char first, phrases after
            int n=0;
            for(Entry e:phrasePredict(key,nine,0)){
                if(n++>=3)break;
                pool.put(e.word,new int[]{phraseCount.getOrDefault(e.word,0),0});
            }
            for(Entry e:phraseEntriesFor(nine?phraseByCode9:phraseByInitials,key))
                pool.put(e.word,new int[]{phraseCount.getOrDefault(e.word,0),-1}); // exact initials first on ties
            // personal words matching the prefix
            List<Object[]> words=new ArrayList<>();
            for(Map.Entry<String,Integer> en:userCount.entrySet()){
                String w=en.getKey();
                if(en.getValue()<2||!allHan(w)||pool.containsKey(w))continue;
                String[] syl=syllablesOf(w);if(syl==null)continue;
                boolean hit=false;
                if(nine){
                    StringBuilder ini=new StringBuilder();
                    for(String sy:syl)ini.append(KEY_OF[sy.charAt(0)-'a']);
                    if(ini.toString().startsWith(key))hit=true;
                    else if(digitCode(String.join("",syl)).startsWith(key))hit=true;
                }else{
                    StringBuilder ini=new StringBuilder();
                    for(String sy:syl)ini.append(sy.charAt(0));
                    if(!LEGAL.contains(key)&&ini.toString().startsWith(key))hit=true;
                    else if(String.join("",syl).startsWith(key))hit=true;
                }
                if(hit)words.add(new Object[]{w,en.getValue()});
            }
            words.sort((a,b)->Integer.compare((Integer)b[1],(Integer)a[1]));
            for(int i=0;i<Math.min(3,words.size());i++)
                pool.putIfAbsent((String)words.get(i)[0],
                    new int[]{(Integer)words.get(i)[1],1});
        }
        if(decode!=null&&!decode.isEmpty()){
            int c=Math.max(userCount.getOrDefault(decode,0),
                           phraseCount.getOrDefault(decode,0));
            int[] old=pool.get(decode);
            if(old==null)pool.put(decode,new int[]{c,2});
            else old[0]=Math.max(old[0],c);
        }
        List<Map.Entry<String,int[]>> list=new ArrayList<>(pool.entrySet());
        list.sort((a,b)->{
            if(a.getValue()[0]!=b.getValue()[0])
                return Integer.compare(b.getValue()[0],a.getValue()[0]);
            if(a.getValue()[1]!=b.getValue()[1])
                return Integer.compare(a.getValue()[1],b.getValue()[1]);
            return Integer.compare(b.getKey().length(),a.getKey().length());
        });
        // exact typed char/word first, phrases after by count
        String exact=exactMatch(key,nine,decode);
        List<String> out=new ArrayList<>();
        if(exact!=null&&!exact.isEmpty())out.add(exact);
        for(Map.Entry<String,int[]> e:list){
            if(e.getKey().equals(exact))continue;
            out.add(e.getKey());if(out.size()>=5)break;
        }
        return out;
    }
    private List<Entry> phraseEntriesFor(Map<String,List<String>> idx,String key){
        List<String> ws=idx.get(key);
        if(ws==null||ws.isEmpty())return Collections.emptyList();
        List<Entry> out=new ArrayList<>();
        synchronized(ws){for(String w:ws){
            Entry e=phraseEntries.get(w);
            if(e!=null&&phraseCount.getOrDefault(w,0)>=2)out.add(e);
        }}
        return out;
    }

    private double score(Entry e,String prev){
        double s=e.score+commonBoost(e.word);
        Integer u=userCount.get(e.word);
        if(u!=null) s+=2.0+Math.min(7.0,2.2*Math.log1p(u)); // v2.7.22 personal habit PRIMARY: dominates ties/near-ties
        s+=phraseBoost(e.word); // personal phrase, from 2nd occurrence
        Integer dm=candDemotes.get(e.word);
        if(dm!=null)s-=6.0*Math.min(3,dm); // 减少推荐: penalised, still findable
        if(hotwords.contains(e.word)) s+=0.25; // online hotwords: capped, never override user habit
        if(prev!=null&&!prev.isEmpty()){
            // v2.7.22: context LM is AUXILIARY tier -- collocation +
            // bigram + context rules share one cap (4.6), same nominal
            // tier as habit/frequency but never stacking past it;
            // it breaks ambiguity for unseen/context-dependent picks
            // while learned habit and usage frequency lead.
            double ctx=0;
            for(int k=Math.min(3,prev.length());k>=1;k--){
                String combo=prev.substring(prev.length()-k)+e.word;
                Entry c=byWord.get(combo);
                if(c!=null){ ctx+=3.2+0.6*k; break; }
            }
            // strongest bigram over all prev-tail lengths, capped: the
            // raw 0.7*log1p(count) weight (up to ~5.5) swamped unigram
            // frequency and flipped common words to corpus strangers
            double bestBg=0;
            for(int k=Math.min(4,prev.length());k>=1;k--){
                Double bg=bigram.get(prev.substring(prev.length()-k)+"\u0001"+e.word);
                if(bg!=null&&bg>bestBg)bestBg=bg;
            }
            ctx+=Math.min(4.8,bestBg);
            // collocation+bigram capped together; grammar context
            // rules （的/地/得、在/再） count separately -- they are
            // the auxiliary signal that must stay decisive, and
            // capping them with bigram flattened 不要再 vs 不要在
            s+=Math.min(9.5,ctx)+contextRule(prev,e.word); // v2.7.25 context association FIRST tier
        }
        // prefer longer words slightly (fewer segments = more coherent)
        s+=1.3*(e.word.length()-1);
        return s;
    }
    private double contextRule(String prev,String w){
        char last=prev.charAt(prev.length()-1);
        // 的/地/得
        if(w.equals("的")){ if("我你他她它这那谁好大小新旧".indexOf(last)>=0) return 1.6; }
        if(w.equals("地")){ if("慢慢快好好轻轻悄悄渐渐".indexOf(last)>=0) return 4.5; }
        if(w.equals("得")){ if("跑走说做看听写打吃喝玩累忙".indexOf(last)>=0) return 3.0; }
        // 在/再
        if(w.equals("再")){ if("不没别要想会能请".indexOf(last)>=0) return 3.4; }
        if(w.equals("在")&&"不没别".indexOf(last)>=0) return -2.0;
        if(w.equals("在")){ if("正现存放坐站躺".indexOf(last)>=0) return 1.2; }
        // 他/她/它 after verbs of saying etc. keep neutral; 她 boosted after 女/姐/妹/妈/姑娘
        if(w.equals("她")&&"女姐妹妈婆姨".indexOf(last)>=0) return 2.0;
        if(w.equals("它")&&"猫狗鸟鱼车书手机电脑".indexOf(last)>=0) return 1.5;
        // pronoun + 是 (他是我的朋友, not 他试...) v2.7.28
        if(w.equals("是")&&"他她它这那我你谁".indexOf(last)>=0) return 3.5;
        if(w.equals("叫")&&"你他她我请".indexOf(last)>=0) return 2.5;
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
                    double sc=dp[i]+score(e,curPrev)-4.2-0.25*e.syl.length-(e.py.length()==1?2.6:0)-(fuzzyEntries.contains(e)?5.5:0); // single-letter syllable heavily penalised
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
    /** Exact full-input multi-syllable words （额度 under 338/edu)
     *  right after the front block, before jianpin reserved slots
     *  and prefix tiers: a word whose full pinyin IS the typed
     *  input must not be buried under first-syllable tiers and
     *  initials associations (v2.7.13 field bug: 额度 was #11
     *  under 338 although its score nearly ties 恶毒 #1). */
    private void addExactFullWords(LinkedHashMap<String,Cand> cand,String input,
                                   String prev,boolean nine,Map<Integer,String> forced){
        // one whole syllable typed alone (94264=xiang): same-code
        // multi-syllable words （虾米） must not bury syllable chars
        if(nine?LEGAL_CODES.contains(input):LEGAL.contains(input))return;
        List<Entry> es=nine?(byCode==null?null:byCode.get(input)):byPy.get(input);
        if(es==null||es.isEmpty())return;
        List<Entry> exact=new ArrayList<>();
        for(Entry e:es){
            if(e.syl.length<2||e.word.length()!=e.syl.length)continue;
            if(!entryRespectsForced(e,input.length(),forced))continue;
            exact.add(e);
        }
        exact.sort((a,b)->Double.compare(score(b,prev),score(a,prev)));
        for(int i=0;i<Math.min(6,exact.size());i++)
            cand.putIfAbsent(exact.get(i).word,new Cand(exact.get(i).word,input.length()));
    }
    private static String[] sylsOf(List<Entry> entries){
        List<String> out=new ArrayList<>();
        for(Entry e:entries)out.addAll(Arrays.asList(e.syl));
        return out.toArray(new String[0]);
    }
    /** Sentence candidate order (v2.7.31, user spec): typing a
     *  whole sentence must NOT put the whole decoded sentence
     *  first -- one wrong character anywhere makes it useless
     *  and forces re-picking everything. Instead the front of
     *  the bar is the first word/char chunk AS DECODED IN THE
     *  WHOLE-SENTENCE CONTEXT (entries until >=2 syllables:
     *  他是 / 我今天 / 今天 / 谢谢）, then the first entry and
     *  first character alone, then alternatives for those front
     *  spans, and only then the whole sentence (still reachable
     *  for space-commit when it happens to be right). Picking a
     *  front chunk consumes only its syllables; the rest stays
     *  composing and re-decodes in context, front to back.
     *  Applies to sentence-like input only (>=4 syllables, >=2
     *  decoded entries): single words/idioms and 2-3 syllable
     *  phrases keep the whole candidate first. A personal
     *  phrase the user actually repeats is high-confidence
     *  habit and also keeps the front. */
    private List<Cand> reorderSentence(List<Cand> out,List<Entry> bestE,
                                       String decodeText,int fullLen,
                                       String corrected){
        if(out.size()<2||bestE==null||bestE.size()<2||decodeText==null)
            return out;
        // missing-letter correction whose front differs from the
        // as-typed decode front chunk （警惕 for jintia...): the
        // as-typed chunk is the damaged reading, so the corrected
        // sentence keeps the front. When both agree on the front
        // chunk （今天晴天 vs 今天七天）, reorder as usual and the
        // corrected sentence is demoted with the other wholes.
        int syl=0;for(Entry e:bestE)syl+=e.syl.length;
        if(syl<4)return out;
        if(phraseCount.getOrDefault(decodeText,0)>=2)return out;
        StringBuilder chunk=new StringBuilder();
        int chunkLen=0,chunkSyl=0;
        for(Entry e:bestE){
            if(chunkSyl>=2)break;
            chunk.append(e.word);chunkSyl+=e.syl.length;
            for(String sy:e.syl)chunkLen+=sy.length();
        }
        if(chunkLen>=fullLen)return out;
        if(corrected!=null&&!corrected.equals(decodeText)
           &&!corrected.startsWith(chunk.toString()))return out;
        Entry first=bestE.get(0);
        int firstLen=0;for(String sy:first.syl)firstLen+=sy.length();
        int firstSylLen=first.syl[0].length();
        List<Cand> personal=new ArrayList<>(),whole=new ArrayList<>(),
                   rest=new ArrayList<>();
        for(Cand c:out){
            String core=stripSentencePunct(c.text);
            boolean isWhole=c.consumed>=fullLen&&core.length()>=4
                &&allHan(core);
            if(isWhole&&phraseCount.getOrDefault(core,0)>=2)personal.add(c);
            else if(isWhole)whole.add(c);
            else rest.add(c);
        }
        if(whole.isEmpty())return out;
        LinkedHashMap<String,Cand> res=new LinkedHashMap<>();
        for(Cand c:personal)res.putIfAbsent(c.text,c);
        res.putIfAbsent(chunk.toString(),new Cand(chunk.toString(),chunkLen));
        if(!first.word.equals(chunk.toString()))
            res.putIfAbsent(first.word,new Cand(first.word,firstLen));
        String firstChar=decodeText.substring(0,1);
        res.putIfAbsent(firstChar,new Cand(firstChar,firstSylLen));
        int alt=0;
        for(Cand c:rest){
            if(alt>=3)break; // front alternatives, whole sentence stays in reach
            if(c.consumed==firstLen||c.consumed==firstSylLen
               ||c.consumed==chunkLen){
                if(res.putIfAbsent(c.text,c)==null)alt++;
            }
        }
        for(Cand c:whole)res.putIfAbsent(c.text,c);
        for(Cand c:rest)res.putIfAbsent(c.text,c);
        return new ArrayList<>(res.values());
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
            // forced-boundary input: first-chunk candidates, then
            // the whole-sentence candidate -- demoted behind the
            // front chunk for sentence-like input (v2.7.31, same
            // rule as reorderSentence), first for short phrases
            // (hao'de -> 好的）. Consumed includes the separator
            // when the chunk is done.
            LinkedHashMap<String,Cand> out=new LinkedHashMap<>();
            List<Entry> best=decodeBestEntries(py,prev);
            String whole=null;int syl=0;
            if(!best.isEmpty()){
                StringBuilder sb=new StringBuilder();
                for(Entry e:best){sb.append(e.word);syl+=e.syl.length;}
                whole=sb.toString();
            }
            boolean sentence=best.size()>=2&&syl>=4&&whole!=null
                &&phraseCount.getOrDefault(whole,0)<2;
            int sep=py.indexOf('\'');
            String first=py.substring(0,sep);
            List<Cand> firstCands=new ArrayList<>();
            if(!first.isEmpty())
                for(Cand c:candidatesC(first,prev,limit)){
                    int consumed=c.consumed>=first.length()?sep+1:c.consumed;
                    firstCands.add(new Cand(c.text,consumed));
                }
            if(sentence){
                for(int i=0;i<Math.min(5,firstCands.size());i++)
                    out.putIfAbsent(firstCands.get(i).text,firstCands.get(i));
                out.putIfAbsent(whole,new Cand(whole,py.length()));
                for(Cand c:firstCands){
                    out.putIfAbsent(c.text,c);
                    if(out.size()>=limit)break;
                }
            }else{
                if(whole!=null)out.put(whole,new Cand(whole,py.length()));
                for(Cand c:firstCands){
                    out.putIfAbsent(c.text,c);
                    if(out.size()>=limit)break;
                }
            }
            return new ArrayList<>(out.values());
        }
        List<Cand> rust=rustCandidates(py,prev,limit,false);
        if(rust!=null)return rust;
        LinkedHashMap<String,Cand> cand=new LinkedHashMap<>();
        List<Entry> bestE=decodeBestEntries(py,prev);
        List<String> best=new ArrayList<>();
        for(Entry e:bestE)best.add(e.word);
        String decodeText=best.isEmpty()?null:String.join("",best);
        int decodeConsumed=py.length();
        if(best.isEmpty()&&py.length()>2){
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
                if(comp!=null)decodeText=head+comp.word;
                else{decodeText=head;decodeConsumed=cut;}
                break;
            }
        }
        // symbol by name, exact jianpin/full pinyin (gth/wenhao):
        // Han word first, symbol second (v2.7.15)
        List<String[]> exactSyms=symbolMatches(py,false,true);
        List<String[]> prefixSyms=symbolMatches(py,false,false);
        // unified front block: phrases + personal words + decode,
        // one sequence by personal use count; sentence-like items
        // lead with their punctuated variant, plain right after
        List<String> front26=frontBlock(py,false,decodeText);
        for(String t:front26){
            int cons=t.equals(decodeText)?decodeConsumed:py.length();
            // bare sentence first, punctuated variant second
            // (v2.7.14: punctuated first got in the way of
            // continuing to type / space-committing plain text)
            cand.putIfAbsent(t,new Cand(t,cons));
            String pv=punctVariant(t);
            if(pv!=null)cand.putIfAbsent(pv,new Cand(pv,cons));
        }
        // missing-letter correction (v2.7.17): corrected sentence
        // just before the as-typed decode, after personal phrases;
        // never a forced replacement
        boolean personal26=false;
        String corrected26=null;
        for(String t:front26)if(!t.equals(decodeText))personal26=true;
        if(!personal26&&py.length()>=4&&py.length()<=40&&!LEGAL.contains(py)){ // exact single syllable: no correction ahead
            // junk decode carved into single letters (wo'x'a'n'g'ni)
            // counts as no decode: resegment keeping the bad chunk whole
            boolean junk=bestE.isEmpty();
            if(!junk)for(String s:sylsOf(bestE))
                if(!LEGAL.contains(s)){junk=true;break;}
            List<List<String>> units=new ArrayList<>();
            if(junk)units.addAll(segmentUnitsWithIllegal(py));
            else{units.add(Arrays.asList(sylsOf(bestE)));
                 units.addAll(segmentUnitsDamaged(py));}
            corrected26=correctedSentence(units,prev,false,decodeText);
            insertCorrected(cand,corrected26,py.length(),decodeText,byPy.containsKey(py));
        }
        addExactFullWords(cand,py,prev,false,null);
        boolean exactSymPlaced=insertExactSymbols(cand,exactSyms,py.length(),py,false);
        boolean prefixSymPlaced=appendSymbols(cand,prefixSyms,py.length());
        // tiers: front half, then first 3/2/1 syllables (screenshot order)
        addPrefixTiers(cand,py,prev,false,null,
            bestE.isEmpty()?segmentDisplay(py).split("'"):sylsOf(bestE),bestE);
        // first-word candidates (exact span prefixes that are valid words)
        List<Object[]> scored=new ArrayList<>();
        // span cap 40: long proper nouns (zhongyangjunshiweiyuanhui=25)
        for(int j=1;j<=Math.min(py.length(),40);j++){
            List<Entry> es=byPy.get(py.substring(0,j));
            List<Entry> user=userEntries(py.substring(0,j));
            if(!user.isEmpty()){
                List<Entry> merged=new ArrayList<>(user);
                if(es!=null)merged.addAll(es);
                es=merged;
            }
            if(es==null) continue;
            boolean full=(j==py.length());
            for(int t=0;t<Math.min(es.size(),full?80:8);t++){
                Entry e=es.get(t);
                // A shorter span is a DIFFERENT syllable: when the whole
                // input is one complete syllable (jin), ji-syllable
                // characters must not bury jin characters. In a
                // multi-syllable sentence first-word candidates stay
                // available with a mild penalty.
                double partPen=full?0:(LEGAL.contains(py)?-10.0-0.5*(py.length()-j):-1.5-0.1*(py.length()-j));
                double s=score(e,prev)-0.4*(e.word.length()-1)+partPen
                    +(full&&LEGAL.contains(py)&&e.syl.length==1&&e.word.length()==1?1.2:0); // exact-reading common char first
                scored.add(new Object[]{e.word,s,j});
            }
        }
        // prefix (incomplete syllable) matches: words whose py starts with input.
        // When the input already IS a complete syllable, completions
        // (de->deng 等/灯, ma->mai 买不到, chen->cheng 城市) must not
        // bury the exact-reading common characters: heavy demotion.
        // While still typing an incomplete syllable they stay useful.
        double prefixPenalty=LEGAL.contains(py)?14.0:5.0;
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
            if(ini!=null)for(int t=0;t<Math.min(ini.size(),40);t++){Entry e=ini.get(t);scored.add(new Object[]{e.word,score(e,prev)+jpBoost(e.word)-3.6,py.length()});} // jianpin below full pinyin
            // personal phrases: explicit merge (index truncation
            // must never hide a phrase the user actually repeats)
            for(Entry e:phraseEntriesFor(phraseByInitials,py))
                scored.add(new Object[]{e.word,score(e,prev)+2.0,py.length()});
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
        // Single-character fallback (v2.7.7): after whole sentence /
        // words, list ALL single characters of the first syllable,
        // not just the first few dozen the limit kept -- a character
        // that exists must be findable by scrolling （弹 under tan).
        String firstSyl=segmentDisplay(py).split("'")[0];
        if(LEGAL.contains(firstSyl))
            for(String ch:charsForSyllable(firstSyl,300))
                cand.putIfAbsent(ch,new Cand(ch,firstSyl.length()));
        // single letter: common characters starting with it, so
        // phrase prediction never squeezes single chars out (w -> 我/无/五...)
        if(py.length()==1){
            // cached top singles for this initial (v2.7.16 perf fix;
            // was a full tailMap scan of every word starting with
            // the letter, tens of thousands of entries per keystroke)
            List<Entry> singles=topSingles().getOrDefault(py.charAt(0),
                Collections.emptyList());
            List<Object[]> scoredSingles=new ArrayList<>();
            for(Entry e:singles)
                scoredSingles.add(new Object[]{e.word,
                    e.score+commonBoost(e.word)+userCount.getOrDefault(e.word,0)*0.5});
            scoredSingles.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
            Set<String> seen=new HashSet<>();
            for(Object[] o:scoredSingles){
                if(!seen.add((String)o[0]))continue;
                cand.putIfAbsent((String)o[0],new Cand((String)o[0],1));
                if(seen.size()>=60)break;
            }
        }
        // symbols deferred because no Han candidate existed early:
        // place them second now that tiers/scored produced one
        if(!exactSymPlaced)insertExactSymbols(cand,exactSyms,py.length(),py,false);
        if(!prefixSymPlaced&&!appendSymbols(cand,prefixSyms,py.length()))
            for(String[] x:prefixSyms)cand.putIfAbsent(x[2],new Cand(x[2],py.length()));
        List<Cand> out=applyGovernance(reorderSentence(
            new ArrayList<>(cand.values()),bestE,decodeText,py.length(),
            corrected26),py,prev,false);
        int cap=Math.max(limit+4,320); // yi alone has 260 single chars; cap must not truncate rare chars (audit 2026-12-16)
        return out.size()>cap?out.subList(0,cap):out;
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
    /** 9-key jianpin index: initials digit code -> multi-char words
     *  (996 -> 谢谢你 xie'xie'ni, 64 -> 你好， 947 -> 中国人）. Built
     *  over the WHOLE lexicon (every multi-char word is reachable
     *  by its initials), but each code keeps only its highest-
     *  frequency entries (2-key codes are the most crowded, so
     *  they keep more): references only, no copied strings, so
     *  heap growth stays a few MB even on the 387k-entry lexicon
     *  (measured in data/JianpinTest.java). */
    private Map<String,List<Entry>> byInitials9;
    private static final char[] KEY_OF=new char[26];
    static{for(char c='a';c<='z';c++)KEY_OF[c-'a']=digitCode(""+c).charAt(0);}
    private static String initialsCode9(Entry e){
        StringBuilder sb=new StringBuilder();
        for(String sy:e.syl){if(sy.isEmpty())return null;sb.append(KEY_OF[sy.charAt(0)-'a']);}
        return sb.toString();
    }
    private void addInitials9(Entry e,boolean front){
        if(e.syl.length<2||e.word.length()!=e.syl.length)return;
        // Build-time/memory guard: in crowded 2-3 key codes an entry
        // this far down the frequency list can never reach the
        // per-code cap anyway; skipping it halves index build time
        // on the 387k-entry lexicon. 4+ char codes are sparse, keep
        // (almost) everything. Personal words always kept.
        if(!front){
            double s=e.score+jpBoost(e.word);
            if(e.syl.length<=3&&s<-14.0)return;
            if(e.syl.length==4&&s<-15.5)return;
        }
        String code=initialsCode9(e); if(code==null)return;
        List<Entry> l=byInitials9.computeIfAbsent(code,k->new ArrayList<>());
        if(front)l.add(0,e); else l.add(e);
    }
    private synchronized void ensureByCode(){
        if(byCode!=null)return;
        byCode=new TreeMap<>();
        for(List<Entry> es:byPy.values()) for(Entry e:es)
            byCode.computeIfAbsent(digitCode(e.py),k->new ArrayList<>()).add(e);
        for(List<Entry> es:userByPy.values()) for(Entry e:es)
            byCode.computeIfAbsent(digitCode(e.py),k->new ArrayList<>()).add(e);
        for(List<Entry> l:byCode.values()) l.sort((a,b)->Double.compare(b.score+commonBoost(b.word),a.score+commonBoost(a.word)));
        byInitials9=new HashMap<>();
        for(Entry e:byWord.values())addInitials9(e,false);
        for(List<Entry> es:userByPy.values())for(Entry e:es)addInitials9(e,false);
        for(Map.Entry<String,List<Entry>> en:byInitials9.entrySet()){
            List<Entry> l=en.getValue();
            l.sort((a,b)->Double.compare(b.score+jpBoost(b.word),a.score+jpBoost(a.word)));
            int cap=en.getKey().length()<=2?200:(en.getKey().length()==3?100:60);
            if(l.size()>cap)l.subList(cap,l.size()).clear();
        }
    }
    /** Jianpin entries for a digit code, best first under the
     *  current context (personal memory / bigram included). */
    private List<Entry> jianpin9(String code,String prev){
        ensureByCode();
        List<Entry> l=byInitials9.get(code);
        if(l==null||l.isEmpty()){
            List<Entry> ph=phraseEntriesFor(phraseByCode9,code);
            if(ph.isEmpty())return Collections.emptyList();
            l=ph;
        }
        int take=code.length()<=2?100:(code.length()==3?60:40);
        List<Entry> out=new ArrayList<>(l.subList(0,Math.min(l.size(),take)));
        for(Entry e:phraseEntriesFor(phraseByCode9,code)){
            boolean have=false;
            for(Entry x:out)if(x.word.equals(e.word)){have=true;break;}
            if(!have)out.add(e);
        }
        out.sort((a,b)->Double.compare(jianpinScore9(b,prev,code),jianpinScore9(a,prev,code)));
        return out;
    }
    private double jianpinScore9(Entry e,String prev,String code){
        // Below full-pinyin candidates, and far below when the code
        // IS one complete syllable (94264=xiang, 826=tan, 748=shu:
        // single-syllable characters must stay in front; a 5-char
        // initials phrase must never steal the syllable). Longer
        // codes penalised more: they are usually sentences typed
        // in full, not initials.
        double pen=1.8+(LEGAL_CODES.contains(code)?4.8:0)
                  +Math.max(0,code.length()-3)*1.2;
        return score(e,prev)+jpBoost(e.word)-0.7*(e.word.length()-1)-pen;
    }
    /** A common jianpin word earns a reserved slot right after the
     *  whole-sentence decode (996 -> 谢谢你 first, 64 -> 你好 second
     *  after 你， 947 -> 中国人 before prefix associations). Only
     *  for short codes or codes that are not one whole syllable:
     *  826/748/94264 keep their syllable characters in front. */
    private boolean jianpinReserveOk(String code,Entry e){
        if(LEGAL_CODES.contains(code)&&code.length()>=3)return false;
        return e.score+jpBoost(e.word)>=-8.8||userCount.containsKey(e.word);
    }
    /** Jianpin-only boost for everyday greeting/common words whose
     *  corpus frequency understates how often they are typed by
     *  initials （谢谢/你好/手机）. Applied ONLY to initials ranking
     *  (9-key and 26-key), never to full-pinyin sentence decoding,
     *  so whole-sentence behaviour is untouched. The two lexicons
     *  use different score scales; a relative boost works on both
     *  where an absolute EXTRA score cannot. */
    private static final Map<String,Double> JP_BOOST=new HashMap<>();
    static{
        Object[][] b={{"谢谢",4.2},{"你好",3.6},{"手机",3.0},{"朋友",1.8},
            {"怎么",1.6},{"现在",1.6},{"学习",1.4},{"谢谢你",1.0},{"中国",0.9},
            {"知道",0.9},{"时间",0.8},{"工作",0.8},{"明天",0.8},{"今天",0.8},
            {"中国人",0.8},{"没有",0.6},{"什么",0.6},{"可以",0.6},{"我们",0.6},{"他们",0.6},
            {"希望",1.4}};
        for(Object[] o:b)JP_BOOST.put((String)o[0],(Double)o[1]);
    }
    private static double jpBoost(String w){Double v=JP_BOOST.get(w);return v==null?0:v;}
    /** 9-key sentence decoding: Viterbi over digit-code segments, so a long
     *  continuous code (whole sentence typed without picking words) still
     *  yields candidates instead of an empty bar. Returns best entries. */
    // Multi-entry decode memo: bestPy9 + candidates9C + prefix tiers
    // + first-syllable fallback each re-ran the full Viterbi for the
    // same code within one keystroke (single-entry cache was evicted
    // by every prefix decode). 128 entries, cleared on learn/load.
    private final LinkedHashMap<String,Object[]> decodeMemo=new LinkedHashMap<String,Object[]>(128,0.75f,true){
        protected boolean removeEldestEntry(Map.Entry<String,Object[]> e){return size()>128;}
    };
    private void clearDecodeCache(){synchronized(decodeMemo){decodeMemo.clear();}}
    private double lastDecode9Score=-1e18;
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
        boolean noCache=!bounds.isEmpty();
        String memoKey=noCache?null:code+"\u0001"+(prev==null?"":prev)
            +(hasForced?"\u0001"+forced.toString():"");
        if(memoKey!=null){
            Object[] hit;
            synchronized(decodeMemo){hit=decodeMemo.get(memoKey);}
            if(hit!=null){lastDecode9Score=(Double)hit[1];return (List<Entry>)hit[0];}
        }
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
                    // whole input IS one everyday word （谢谢/可以/你好）:
                    // corpus frequency understates spoken greetings
                    // （谢谢 -10.9 lost to 这些 -7.1 on shared code
                    // 943943); jpBoost applies only whole-code, never
                    // inside a sentence （这些东西 stays 这些东西）
                    double sc=dp[i]+score(e,ctx[i])-13.0-1.0*e.syl.length-(e.py.length()==1?2.6:0)
                        +(i==0&&j==n?jpBoost(e.word):0);
                    if(sc>dp[j]){dp[j]=sc;back[j]=i;bw[j]=e;ctx[j]=ctx[i]+e.word;}
                }
            }
        }
        lastDecode9Score=dp[n];
        if(dp[n]<=-1e17){
            if(memoKey!=null)synchronized(decodeMemo){
                decodeMemo.put(memoKey,new Object[]{Collections.emptyList(),dp[n]});}
            return Collections.emptyList();
        }
        LinkedList<Entry> out=new LinkedList<>();
        for(int j=n;j>0;j=back[j]) out.addFirst(bw[j]);
        if(memoKey!=null)synchronized(decodeMemo){
            decodeMemo.put(memoKey,new Object[]{out,dp[n]});}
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
            // same sentence rule as 26-key separator input
            // (v2.7.31): front chunk first, whole demoted
            LinkedHashMap<String,Cand> out=new LinkedHashMap<>();
            StringBuilder wholeSb=new StringBuilder();
            List<Entry> part=decodeBest9(code,prev,null);
            int syl=0;
            for(Entry e:part){wholeSb.append(e.word);syl+=e.syl.length;}
            String whole=wholeSb.length()>0?wholeSb.toString():null;
            boolean sentence=part.size()>=2&&syl>=4&&whole!=null
                &&phraseCount.getOrDefault(whole,0)<2;
            int sep=code.indexOf('\'');
            String first=code.substring(0,sep);
            List<Cand> firstCands=new ArrayList<>();
            if(!first.isEmpty())
                for(Cand c:candidates9C(first,prev,limit,null)){
                    int consumed=c.consumed>=first.length()?sep+1:c.consumed;
                    firstCands.add(new Cand(c.text,consumed));
                }
            if(sentence){
                for(int i=0;i<Math.min(5,firstCands.size());i++)
                    out.putIfAbsent(firstCands.get(i).text,firstCands.get(i));
                out.putIfAbsent(whole,new Cand(whole,code.length()));
                for(Cand c:firstCands){
                    out.putIfAbsent(c.text,c);
                    if(out.size()>=limit)break;
                }
            }else{
                if(whole!=null)out.put(whole,new Cand(whole,code.length()));
                for(Cand c:firstCands){
                    out.putIfAbsent(c.text,c);
                    if(out.size()>=limit)break;
                }
            }
            return new ArrayList<>(out.values());
        }
        if(forced==null||forced.isEmpty()){
            List<Cand> rust=rustCandidates(code,prev,limit,true);
            if(rust!=null)return rust;
        }
        ensureByCode();
        LinkedHashMap<String,Cand> cand=new LinkedHashMap<>();
        // best whole-sentence decode first (long continuous 9-key input)
        List<Entry> best=decodeBest9(code,prev,forced);
        // jianpin (initials): every multi-char word by first-letter
        // keys (996=谢谢你）. Forced syllable = user tapped the left
        // column, initials must not fight that explicit choice.
        List<Entry> jp=(forced==null||forced.isEmpty())&&code.length()>=2
            ?jianpin9(code,prev):Collections.emptyList();
        String decodeText=null;
        if(!best.isEmpty()){
            StringBuilder sb=new StringBuilder();
            for(Entry e:best)sb.append(e.word);
            decodeText=sb.toString();
        }
        // unified front block (forced syllable = explicit choice,
        // personal prediction must not fight it)
        List<String[]> exactSyms=(forced==null||forced.isEmpty())
            ?symbolMatches(code,true,true):Collections.emptyList();
        List<String[]> prefixSyms=(forced==null||forced.isEmpty())
            ?symbolMatches(code,true,false):Collections.emptyList();
        List<String> front9=Collections.emptyList();
        if(forced==null||forced.isEmpty()){
            front9=frontBlock(code,true,decodeText);
            for(String t:front9){
                cand.putIfAbsent(t,new Cand(t,code.length()));
                String pv=punctVariant(t);
                if(pv!=null)cand.putIfAbsent(pv,new Cand(pv,code.length()));
            }
        }else if(decodeText!=null)
            cand.put(decodeText,new Cand(decodeText,code.length()));
        // missing-key correction (v2.7.17), same rule as
        // 26-key; forced syllable = explicit choice, never correct it
        boolean personal9=false;
        String corrected9=null;
        for(String t:front9)if(!t.equals(decodeText))personal9=true;
        if(!personal9&&(forced==null||forced.isEmpty())
           &&code.length()>=6&&code.length()<=40&&!LEGAL_CODES.contains(code)){
            List<String> base9=best.isEmpty()
                ?Arrays.asList(bestPy9(code,prev,forced)
                    .replaceAll("[0-9]","").split("'"))
                :Arrays.asList(sylsOf(best));
            List<List<String>> units=new ArrayList<>();
            units.add(base9);
            // resync: merge adjacent syllables into one damaged chunk
            // (dropped keys cascade wrong cuts, same as 26-key)
            for(int i=0;i<base9.size();i++)for(int k=2;k<=3&&i+k<=base9.size();k++){
                List<String> u=new ArrayList<>(base9.subList(0,i));
                u.add(String.join("",base9.subList(i,i+k)));
                u.addAll(base9.subList(i+k,base9.size()));
                units.add(u);
            }
            corrected9=correctedSentence(units,prev,true,decodeText);
            insertCorrected(cand,corrected9,code.length(),decodeText,byCode!=null&&byCode.containsKey(code));
        }
        addExactFullWords(cand,code,prev,true,forced);
        if(best.isEmpty()||code.length()<=3){
            int reserved=0;
            for(Entry e:jp){
                if(reserved>=3)break;
                if(!jianpinReserveOk(code,e))continue;
                if(cand.putIfAbsent(e.word,new Cand(e.word,code.length()))==null)reserved++;
            }
        }
        // exact symbol second, Han word first (v2.7.15);
        // symbol-name prefix/2-digit initials after jianpin reserve:
        // reachable, never pushes 你好/中国 out of the front
        boolean exactSymPlaced=insertExactSymbols(cand,exactSyms,code.length(),code,true);
        boolean prefixSymPlaced=appendSymbols(cand,prefixSyms,code.length());
        if(best.isEmpty()&&code.length()>2){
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
                double partPen=full?0:(LEGAL_CODES.contains(code)?-10.0-0.5*(code.length()-j):-1.5-0.1*(code.length()-j));
                scored.add(new Object[]{e.word,score(e,prev)-0.4*(e.word.length()-1)+partPen
                    +(full&&LEGAL_CODES.contains(code)&&e.syl.length==1&&e.word.length()==1?1.2:0),j});
            }
        }
        // jianpin alternatives (scrollable): consumed = whole code,
        // selecting one leaves no residual composing digits
        for(Entry e:jp)
            scored.add(new Object[]{e.word,jianpinScore9(e,prev,code),code.length()});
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
        // Single-character fallback (9-key): all single characters
        // of the first decoded syllable, scrollable （弹 under 826=tan)
        String firstSyl=bestPy9(code,prev,forced).replaceAll("[0-9]","").split("'")[0];
        if(LEGAL.contains(firstSyl))
            for(String ch:charsForSyllable(firstSyl,300))
                cand.putIfAbsent(ch,new Cand(ch,firstSyl.length()));
        if(!exactSymPlaced)insertExactSymbols(cand,exactSyms,code.length(),code,true);
        if(!prefixSymPlaced&&!appendSymbols(cand,prefixSyms,code.length()))
            for(String[] x:prefixSyms)cand.putIfAbsent(x[2],new Cand(x[2],code.length()));
        List<Cand> out=applyGovernance(reorderSentence(
            new ArrayList<>(cand.values()),best,decodeText,code.length(),
            corrected9),code,prev,true);
        int cap=Math.max(limit+4,320); // yi alone has 260 single chars; cap must not truncate rare chars (audit 2026-12-16)
        return out.size()>cap?out.subList(0,cap):out;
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
        // incomplete-tail DP display must not override a complete
        // decode whose word crosses the tail cut (same rule as 9-key)
        String[] dpSegs=dpDisp.split("'");
        if(!LEGAL.contains(dpSegs[dpSegs.length-1])
           &&wordCrosses(dec,py.length()-dpSegs[dpSegs.length-1].length()))
            return decDisp;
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
    // Lazily built once lexicon is ready (sylScore needs byPy);
    // previously both scanned all 410 syllables + digitCode per call.
    private volatile Map<String,String> bestSylByCode=null,tailCompletionMap=null;
    private void ensureSylMaps(){
        if(bestSylByCode!=null||!ready)return;
        synchronized(this){
            if(bestSylByCode!=null)return;
            Map<String,String> a=new HashMap<>(),b=new HashMap<>();
            for(String sy:LEGAL){
                String c=digitCode(sy);
                String cur=a.get(c);
                if(cur==null||sylScore(sy)>sylScore(cur))a.put(c,sy);
                for(int l=1;l<c.length();l++){
                    String pre=c.substring(0,l);
                    String cur2=b.get(pre);
                    if(cur2==null||sylScore(sy)>sylScore(cur2))b.put(pre,sy);
                }
            }
            tailCompletionMap=b; bestSylByCode=a;
        }
    }
    private String bestSameCodeSyllable(String code){
        ensureSylMaps();
        return bestSylByCode==null?null:bestSylByCode.get(code);
    }
    private String tailCompletion(String tailCode){
        ensureSylMaps();
        return tailCompletionMap==null?null:tailCompletionMap.get(tailCode);
    }
    public String bestPy9(String code,String prev,Map<Integer,String> forced){
        return bestPy9(code,prev,forced,null);
    }
    /** A multi-syllable lexicon word in the decode spans the
     *  given code offset: word evidence that the boundary there
     *  is wrong （额度/恶毒 e'du crossing the old de| boundary in
     *  338). Complete coverage with word evidence beats keeping
     *  an incomplete tail segment (de't); without word evidence
     *  the tail stays (ming't while typing 明天）. */
    private static boolean wordCrosses(List<Entry> dec,int cut){
        int off=0;
        for(Entry e:dec){
            int end=off+e.py.length();
            if(e.syl.length>=2&&off<cut&&end>cut)return true;
            off=end;
        }
        return false;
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
            // v2.7.28: default syllable = the habit/context decode's
            // own syllable, so bubble pinyin always matches the
            // first candidate (static most-common-syllable pick
            // disagreed with candidates and looked like a random
            // default). Fall back to static pick only if no decode.
            List<Entry> dec1=decodeBest9(code,prev,forced);
            if(!dec1.isEmpty()&&dec1.get(0).syl.length==1)return dec1.get(0).syl[0];
            String bs=bestSameCodeSyllable(code);
            if(bs!=null)return bs;
        }
        // Jianpin display: no whole decode and the code cannot be
        // an unfinished syllable (996 starts no syllable), but a
        // common initials word matches -> bubble shows its initials
        // (x'x'n for 谢谢你）, one letter per key so offsets align.
        // Without this the bubble showed key letters w'w'm.
        if((forced==null||forced.isEmpty())&&code.length()>=2&&code.length()<=4
           &&decodeBest9(code,prev,null).isEmpty()){
            boolean tailPossible=false;
            for(String sy:LEGAL)if(digitCode(sy).startsWith(code)){tailPossible=true;break;}
            if(!tailPossible)
                for(Entry e:jianpin9(code,prev))
                    if(jianpinReserveOk(code,e)){
                        StringBuilder sb=new StringBuilder();
                        for(String sy:e.syl){if(sb.length()>0)sb.append('\'');sb.append(sy.charAt(0));}
                        return sb.toString();
                    }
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
                    // Tail preservation is for a substantial completed
                    // syllable + new initial (ming't, jin't). A short
                    // 1-2 letter previous segment (de/ne/ba) is just
                    // one ambiguous reading of its keys: when a
                    // complete decode covers the whole code, it wins
                    // (338 e'du not de't, 633 o'de not ne'd).
                    int prevLastLen=0;
                    if(prevDisp!=null&&!prevDisp.isEmpty()){
                        String[] pp=prevDisp.split("'");
                        prevLastLen=pp[pp.length-1].length();
                    }
                    if(prevLen9>0&&prevLen9<code.length()
                       &&prevBounds.contains(prevLen9)&&!decBounds.contains(prevLen9)
                       &&prevLastLen>=3
                       &&(!wordCrosses(dec,prevLen9)||prevLastLen>=4))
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
            List<String> bestTailSyl=null;double bestTailScore=-1e18;int bestTailCut=-1;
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
                    bestTailScore=total;bestTailCut=cut;
                    bestTailSyl=new ArrayList<>();
                    for(Entry e:pre)bestTailSyl.addAll(Arrays.asList(e.syl));
                    bestTailSyl.add(completeTail?comp:comp.substring(0,tailLen));
                }
            }
            // incomplete tail segment must not override a complete
            // decode whose word crosses the tail cut (de't vs e'du)
            boolean tailIncomplete=bestTailSyl!=null
                &&!LEGAL.contains(bestTailSyl.get(bestTailSyl.size()-1));
            if(tailIncomplete&&bestTailCut>0&&wordCrosses(best,bestTailCut))
                bestTailSyl=null;
            // A 4+ letter completed syllable + new initial
            // (ming't) keeps its tail outright -- score scales
            // differ between lexicons and must not re-carve it.
            // 3-letter prev (lei'b vs le'ha) goes to score below.
            String[] prevParts=(prevDisp==null?"":prevDisp).split("'");
            if(tailTriggered&&prevParts[prevParts.length-1].length()>=4){
                // keep the shown syllable + incomplete tail as-is:
                // bestTailSyl may re-carve it (ni'niu) on score
                String tailCode=code.substring(prevLen9);
                String comp=LEGAL_CODES.contains(tailCode)
                    ?bestSameCodeSyllable(tailCode):tailCompletion(tailCode);
                String seg=comp!=null&&comp.length()>=tailCode.length()
                    ?comp.substring(0,tailCode.length()):keyLetter(tailCode.charAt(0));
                return prevDisp+"'"+seg;
            }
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
    private double sylScore(String sy){return sylScoreCtx(sy,"");}
    /** Syllable likelihood: best single char by full score() --
     *  personal habit (userCount/phrase) + commonness + context
     *  (prev bigram/collocation), NOT raw corpus top entry alone.
     *  Left-column / default-syllable ordering uses this so the
     *  first pinyin follows habit/common/context (v2.7.28). */
    private double sylScoreCtx(String sy,String prev){
        List<Entry> es=byPy.get(sy);
        if(es==null||es.isEmpty())return -99;
        double b=-1e18;
        for(int t=0;t<Math.min(es.size(),40);t++){
            Entry e=es.get(t);
            if(e.syl.length==1&&e.word.length()==1)b=Math.max(b,score(e,prev));
        }
        if(b<-1e17)b=score(es.get(0),prev);
        return b;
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
    private volatile Map<String,List<Entry>> wordPrefixIdx=null;
    private Map<String,List<Entry>> wordPrefixIdx(){
        Map<String,List<Entry>> idx=wordPrefixIdx;
        if(idx!=null)return idx;
        synchronized(this){
            if(wordPrefixIdx!=null)return wordPrefixIdx;
            idx=new HashMap<>();
            for(Entry e:byWord.values()){
                if(e.score<-11.5||e.word.length()<2||e.word.length()>5)continue;
                for(int k=1;k<=2&&k<e.word.length();k++)
                    if(e.word.length()<=k+3)
                        idx.computeIfAbsent(e.word.substring(0,k),x->new ArrayList<>()).add(e);
            }
            for(List<Entry> l:idx.values()){
                l.sort((a,b)->Double.compare(b.score,a.score));
                if(l.size()>200)l.subList(200,l.size()).clear();
            }
            wordPrefixIdx=idx;return idx;
        }
    }
    public List<String> associate(String prev,int limit){
        if(!ready||prev==null||prev.isEmpty())return Collections.emptyList();
        char last=prev.charAt(prev.length()-1);
        if("。！？；\n".indexOf(last)>=0)
            return new ArrayList<>(Arrays.asList("我","你","这","那","好","谢谢","好的","没问题","在吗","集合","走","来")
                .subList(0,Math.min(limit,12)));
        Map<String,Double> best=new HashMap<>();
        // (0) personal phrase completion: committed tail is the
        // start of a learned phrase -> offer its remainder first
        // （选了「我到」-> 联想「家了」补全整句）
        for(Entry e:phraseEntries.values()){
            int c=phraseCount.getOrDefault(e.word,0);
            if(c<2)continue;
            for(int k=Math.min(6,Math.min(prev.length(),e.word.length()-1));k>=1;k--){
                if(e.word.startsWith(prev.substring(prev.length()-k))){
                    String suf=e.word.substring(k);
                    best.merge(suf,12.0+2.0*Math.log(c)+0.3*k,Math::max);
                    break;
                }
            }
        }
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
            for(Entry e:wordPrefixIdx().getOrDefault(tail,Collections.emptyList())){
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
            if(w.isEmpty()||w.length()>10)continue; // phrase remainders can be long
            boolean han=true;
            for(char c:w.toCharArray())if(c<0x4e00||c>0x9fff){han=false;break;}
            if(!han)continue;
            if(prev.endsWith(w)&&w.length()>1)continue; // don't repeat what was just typed
            scored.add(new Object[]{w,en.getValue()});
        }
        scored.sort((a,b)->Double.compare((Double)b[1],(Double)a[1]));
        List<String> out=new ArrayList<>();
        for(Object[] o:scored){out.add((String)o[0]);if(out.size()>=limit)break;}
        // short-candidate protection (v2.7.36): a long learned-phrase
        // remainder must not swallow the short continuation -- the
        // best <=2-char association sits second, right behind it
        if(out.size()>2&&out.get(0).length()>4&&out.get(1).length()>2){
            for(int i=2;i<out.size();i++)if(out.get(i).length()<=2){
                out.add(1,out.remove(i));break;}
        }
        // punctuation candidates in the association row (v2.7.12,
        // purified v2.7.36): mood punctuation sits behind the first
        // two Han associations, never in the front slots.
        if(autoPunct&&limit>=4){
            List<String> puncts=assocPunct(prev);
            boolean sentenceLike=prev.length()>=4
                ||!sentencePunct(stripSentencePunct(prev)).isEmpty()
                   &&prev.length()>=3;
            // v2.7.36 purification: punctuation/emoji/hotwords never
            // occupy the first two association slots; Han word
            // associations lead, mood punctuation follows behind them
            int at=Math.min(Math.max(2,sentenceLike?2:3),out.size());
            int add=sentenceLike?3:2;
            for(int i=0;i<add&&i<puncts.size();i++){
                String pu=puncts.get(i);
                if(!out.contains(pu))out.add(Math.min(at+i,out.size()),pu);
            }
            while(out.size()>limit)out.remove(out.size()-1);
        }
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
        // v2.7.28: habit/common likelihood order, current first
        r.sort((a,b)->Double.compare(sylScore(b),sylScore(a)));
        if(r.contains(syl)){r.remove(syl);r.add(0,syl);}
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
        return syllableColumnOptions(syls,idx,nine,"");
    }
    public List<String> syllableColumnOptions(String[] syls,int idx,boolean nine,String prev){
        if(syls==null||idx<0||idx>=syls.length||!ready)return new ArrayList<>();
        String cur=syls[idx];
        if(cur.isEmpty())return new ArrayList<>();
        if(!LEGAL.contains(cur)&&idx==syls.length-1){
            // still-typing tail: completions ranked by habit/common/
            // context likelihood, never length/alphabet (v2.7.28)
            List<String> out=syllableOptionsOrCompletions(cur);
            out.sort((a,b)->Double.compare(sylScoreCtx(b,prev),sylScoreCtx(a,prev)));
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
        // v2.7.28: column order = likelihood, not length/alphabet.
        // The decoder's current syllable (already habit+context
        // scored over the whole sentence) is FIRST -- the default
        // the user sees selected. The rest rank by contextual
        // syllable score plus word evidence with the next syllable,
        // so common/habitual readings sit right under the default
        // instead of alphabetical strangers (hao before gan/gao
        // noise for 42633, mie/nie only when context wants them).
        String next=idx+1<syls.length?syls[idx+1]:null;
        java.util.function.ToDoubleFunction<String> rank=sy->{
            double sc=sylScoreCtx(sy,prev);
            if(next!=null){
                List<Entry> exact=byPy.get(sy+next);
                if(exact!=null)for(int t=0;t<Math.min(exact.size(),20);t++)
                    sc=Math.max(sc,score(exact.get(t),prev)+1.5);
                if(nine){ensureByCode();
                    List<Entry> coded=byCode.get(digitCode(sy)+digitCode(next));
                    if(coded!=null)for(int t=0;t<Math.min(coded.size(),40);t++){
                        Entry e=coded.get(t);
                        if(e.syl.length>=2&&e.syl[0].equals(sy))
                            sc=Math.max(sc,score(e,prev)+0.8);
                    }}
            }
            return sc;
        };
        List<String> r=new ArrayList<>(out);
        r.sort((a,b)->Double.compare(rank.applyAsDouble(b),rank.applyAsDouble(a)));
        if(LEGAL.contains(cur)){r.remove(cur);r.add(0,cur);}
        // confusable swaps (da/ta) stay reachable below, also ranked
        List<String> swaps=new ArrayList<>();
        for(String o:syllableOptions(cur))if(!out.contains(o))swaps.add(o);
        swaps.sort((a,b)->Double.compare(rank.applyAsDouble(b),rank.applyAsDouble(a)));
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
