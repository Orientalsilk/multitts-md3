package org.nobody.multitts.cloud;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.cloud.core.CoreKernel;
import org.nobody.multitts.cloud.core.VoicePoolStore;

/**
 * 后台边读边静默自动分析器（按性别写入锁定分组 男性配角/女性配角/配角，与手动角色严格隔离）：
 * - 在 TTSService.onSynthesizeText 触发时零阻塞追加滑动窗口（最多 3500 字）。
 * - 优先 AI 提取（有 Key 时），无 Key 或超时时使用严格本地规则（宁缺毋滥，过滤动作/修饰短语）。
 */
public final class BackgroundRoleAnalyzer {

    public static final String AUTO_PREFIX = "自动";
    private static final int MAX_BUFFER_CHARS = 12000;
    private static final int MIN_TRIGGER_LEN = 300;
    private static final int STEP_CHARS_NORMAL = 700;
    private static final int STEP_CHARS_DIALOGUE = 260;
    private static final long COOLDOWN_MS = 15_000L;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final StringBuilder BUFFER = new StringBuilder();
    private static int sCharsSinceLast = 0;
    private static long sLastRunMs = 0L;
    private static long sLastUtteranceMs = 0L;
    private static volatile long sBookEpoch = 0L;

    public static void clearPendingBuffer() {
        synchronized (BUFFER) {
            BUFFER.setLength(0);
            sCharsSinceLast = 0;
            sLastRunMs = 0L;
            sLastUtteranceMs = 0L;
        }
    }

    /** Must be called while holding BackgroundRoleAnalyzer.class when the active book changes. */
    public static void onActiveBookChanged() {
        synchronized (BackgroundRoleAnalyzer.class) {
            sBookEpoch++;
            clearPendingBuffer();
        }
    }

    private static boolean isBookContextCurrent(Context ctx, String expectedBook, long expectedEpoch) {
        synchronized (BackgroundRoleAnalyzer.class) {
            return sBookEpoch == expectedEpoch
                    && AudioPostProcessCallback.cleanBookName(AudioPostProcessCallback.getActiveBookName(ctx))
                    .equals(AudioPostProcessCallback.cleanBookName(expectedBook));
        }
    }

    private static final String LEADING_MODIFIERS =
            "(?:轻声|低声|大声|冷声|沉声|笑着|冷笑|苦笑|微笑|怒|叹|急忙|连忙|赶忙|突然|忽然|当即|立刻|马上|顿时|随即|当下|登时|立时|旋即|厉色|正色|冷色|沉色|变色|附耳|咬牙|切齿|拱手|抱拳|回身|转身|起身|低头|抬头|摇头|点头|满脸|满心|惊奇地|愤怒地|无奈地|淡淡地|缓缓地|冷冷地|轻轻地|默默地)?";
    private static final String RAN_ADVERBS =
            "(?:谦然|淡然|默然|冷然|毅然|决然|陡然|骤然|欣然|惨然|惘然|黯然|愕然|茫然|骇然|凛然|肃然|傲然|泰然|安然|悠然|飘然|悄然|勃然|愤然|颓然|恍然|悚然|凄然|怅然|粲然|怡然|坦然|断然|幡然|哑然|木然|哂然|嫣然|莞尔|微笑|轻笑|冷笑|苦笑|大笑|一笑|一愣|一怔|一叹|微怔|微愣|皱眉|挑眉|拱手|抱拳|点头|摇头|起身|转身|沉吟|冷哼)";
    private static final String SPEECH_MANNER_OR_ACTION_TAILS =
            "(?:听到这(?:里)?|看到这(?:里)?|说到这(?:里)?|想[到起]这(?:里)?|闻言|见状|见此|听罢|说罢|言罢|话落|感慨|感叹|叹息|唏嘘|猜测|猜想|推测|揣测|思忖|暗忖|思索|琢磨|盘算|迟疑|犹豫|附和|解释|辩解|反驳|追问|质问|反问|询问|提醒|叮嘱|吩咐|命令|禀报|回禀|汇报|安慰|劝说|劝慰|试探|打趣|调侃|嘲讽|讥讽|抱怨|嘟囔|嘀咕|喃喃|惊呼|痛呼|怒斥|厉斥|呵斥|训斥|求饶|赔罪|道歉|谢罪|发誓|附耳|变色|失声|厉色|正色|冷色|沉色|跪头|磕头|叩首|下跪|跪下|跪倒|跪地|俯首|作揖|行礼)";
    private static final String ADV_MOD =
            "(?:(?:[\\u4e00-\\u9fa5]{1,2}[地着]|" + RAN_ADVERBS + "|" + SPEECH_MANNER_OR_ACTION_TAILS + "|又|也|却|便|就|还|都)(?:[地着])?){0,2}";
    private static final String SPEECH_VERBS = "(?:" + ChineseSpeechCue.nameCueRegex() + ")";

    private static final Pattern DIALOGUE_CUE_BEFORE = Pattern.compile(
            "(?:^|[，。！？；：\\s”\"」])" + LEADING_MODIFIERS + "([\\u4e00-\\u9fa5]{2,4}?)" + LEADING_MODIFIERS + ADV_MOD + SPEECH_VERBS + "[：:，,。]?\\s*[“\"「]"
    );
    private static final Pattern DIALOGUE_CUE_AFTER = Pattern.compile(
            "[”\"」]\\s*[，,]?" + LEADING_MODIFIERS + "([\\u4e00-\\u9fa5]{2,4}?)" + LEADING_MODIFIERS + ADV_MOD + SPEECH_VERBS
    );
    private static final Pattern LEADING_MODIFIER_PREFIX = Pattern.compile(
            "^(?:只见|但见|却见|只听|听到|听见|这时|此时|然后|随后|接着|于是|那个|这个|那名|这名|一名|一位|那位|这位|当即|立刻|马上|顿时|随即|当下|登时|立时|旋即|厉色|正色|冷色|沉色|变色|和颜|悦色|怒容|笑容|冷眼|斜眼|横眉|咬牙|切齿|拍案|拍桌|附耳|凑近|俯身|轻声|低声|大声|冷声|沉声|笑着|冷笑|苦笑|微笑|急忙|连忙|赶忙|突然|忽然|回身|转身|起身|低头|抬头|摇头|点头|满脸|满心)+");
    private static final Pattern TRAILING_ADVERB_TAIL = Pattern.compile(
            "(?:" + RAN_ADVERBS + "|" + SPEECH_MANNER_OR_ACTION_TAILS + "|一边|一面|一旁|在旁|接口|苦笑|冷笑|奇怪|笃定|商量|随口|回头|轻轻|缓缓|淡淡|冷冷|幽幽|默默|静静|沉沉|低声|沉声|轻声|大声|微微|连忙|急忙|忽然|突然|禁不住|忍不住|不由得|情不自禁|下意识|也不禁|却不禁|竟不禁|也不|却不|竟不|还不|都不|亦不|终不|也是|也就|也都|苦涩|悲凉|凄凉|沧桑|沙哑|干涩|嘶哑|沉重|凝重|严肃|正色|冷峻|阴沉|平静|淡定|从容|温和|温柔|欣慰|开心|高兴|兴奋|激动|惊恐|惊讶|诧异|疑惑|好奇|无奈|得意|尴尬|羞涩|羞恼|恼怒|委屈|愧疚|心虚|紧张|担忧|担心|害怕|恐惧|吃惊|震惊|纳闷|不解|困惑|迷茫|嘲讽|讥讽|戏谑|调侃|诚恳|恭敬|谦虚|客气|冷漠|淡漠|镇定|烦躁|郁闷|沮丧|失落|愤怒|气愤|生气|欢喜|惊喜|狂喜|哀伤|悲伤|忧伤|凄楚|幽怨|继续|接着|随后|随即|当即|立刻|马上|顿时|连忙|急忙|赶忙|赶紧|赶快|缓缓|慢慢|重重|默默|静静|暗暗|悄悄|偷偷|颇为|甚为|极为|大为|尤为|十分|非常|极其|无比|格外|异常|相当|稍微|略微|有些|多少|更加|越发|愈发)$");
    private static final String TRAILING_ADVERB_CHARS = "又也却便就还都更忙才只再仍忽遂竟地没回慢";
    private static final Pattern PHRASE_OR_RANK_BLOCK = Pattern.compile(
            ".*(?:口中|之中|之内|之外|眼里|心里|手中|身边|身旁|面前|身后|头顶|脚下|身上|旁边|第[一二三四五六七八九十百千万0-9]+[子女人个位名房室]|身影|背影|人影|面孔|脸庞|面容).*|^[\u4e00-\u9fa5]家$");
    private static final Pattern RAN_SUFFIX_BLOCK = Pattern.compile(
            "^[\\u4e00-\\u9fa5]{1,3}(?:谦然|淡然|默然|冷然|毅然|决然|陡然|骤然|欣然|惨然|惘然|黯然|愕然|茫然|骇然|凛然|肃然|傲然|泰然|安然|悠然|飘然|悄然|勃然|愤然|颓然|恍然|悚然|凄然|怅然|粲然|怡然|坦然|断然|幡然|哑然|木然|哂然|嫣然|莞尔)$");
    private static final Pattern STOP_NAMES = Pattern.compile(
            "^(?:他们|她们|我们|你们|自己|众人|大家|别人|有人|无人|此时|这时|那人|此人|对方|什么|怎么|为什么|因为|所以|但是|可是|不过|然而|如果|虽然|已经|正在|忽然|突然|只是|还是|就是|却是|正是|倒也|罢了|其实|原本|本来|仿佛|似乎|好像|大概|或许|也许|恐怕|只怕|眼看|眼见|连忙|立刻|马上|顿时|只见|听见|看见|说道|问道|笑道|冷笑|一声|片刻|随后|接着|低声|大声|轻声|冷声|沉声|回身|转身|满心|抱怨|招呼|招乎|的人|自圆自说|骂骂咧咧|头盖脸地|劈头盖脸|存心逗|见状乐|惊奇的反|继续|声音|嗓音|话音|语调|语气|神色|脸色|面色|神情|表情|眼神|目光|视线|心里|心中|脑海|耳边|身后|身旁|门口|门外|窗外|屋里|殿内|堂上|帐内|群臣|百官|大臣|侍卫|太监|宫女|丫鬟|下人|奴才|百姓|路人|旁人|来人|某人|建议|提议|质疑|负手|背手|袖手|叉腰|抱臂|抱胸|和稀|颇为|甚为|尤为|极度|十分|非常|很是|实在|着实|略微|稍微|不禁|不由|禁不住|忍不住|不由得|情不自禁|下意识|哂然|嫣然|莞尔|幽幽|多少|有些|更加|越发|愈发|甚至|反而|倒是|究竟|到底|难道|莫非|岂非|多半|大致|几乎|差点|险些|勉强|索性|干脆|故意|刻意|迫不及待|笑嘻嘻|乐呵呵|冷冰冰|气冲冲|急匆匆|慢吞吞|喜滋滋|恶狠狠|怯生生|呆愣愣|傻乎乎|急吼吼|阴沉沉|战兢兢|颤巍巍|若有所思|无可奈何|哭笑不得|义愤填膺|面无表情|父亲|母亲|爹爹|娘亲|爷爷|奶奶|外公|外婆|伯父|伯母|叔父|婶婶|姑姑|姑父|舅舅|舅妈|哥哥|姐姐|弟弟|妹妹|夫君|娘子|相公|媳妇|孩子|孩儿|儿子|女儿|小子|丫头|家伙|冷意|笑意|杀意|敌意|寒意|暖意|醉意|睡意|倦意|醋意|善意|恶意|怒意|战意|凉意|惬意|满意|注意|愿意|同意|随意|任意|迫切|急切|关切|一脸|满脸|满面|一旁|一边|一连|一齐|一同|一起|一直|一向|一味|一再|说话人|头疼|头痛|艰难|困难|径直|笔直|自感|自顾|忙劝|怒吼|咆哮|低吼|大吼|嘶吼|身影)$"
    );
    private static final Pattern BAD_PARTICLES = Pattern.compile(".*[的得地着了过么呢吧啊呀哦吗].*");
    private static final Pattern FAMILIAL_DE_NAME = Pattern.compile("^[\u4e00-\u9fa5]{1,3}家的$");
    private static final Pattern FAMILIAL_DE_STOP = Pattern.compile("^(?:大家|人家|自家|别家|谁家|哪家|老家|娘家|婆家|东家|西家|左家|右家|上家|下家|两家|三家|万家|千家|百家|他家|她家|我家|你家|这家|那家|各家|每家)的$");

    static boolean isFamilialDeName(String n) {
        return n != null && FAMILIAL_DE_NAME.matcher(n).matches() && !FAMILIAL_DE_STOP.matcher(n).matches();
    }
    private static final Pattern BAD_SUFFIXES = Pattern.compile(".*(?:笑|问|喊|叫|骂|说|道|反|逗|乐|叹|喝|哭|嚷|喃|语|言|声|气|味|斥|跪|叩|磕|回|吼|哮)$");
    /**
     * 物件/处所名尾：动作尾进表后（"柳树冷笑：‘…’"）会把前半截当成说话人。
     * 只收几乎不会出现在真名末尾的字，避开 云/月/雪/星/海/花/玉/琴/门/马 这类真名常用尾字。
     */
    private static final Pattern OBJECT_TAIL_BLOCK = Pattern.compile(
            "^[\\u4e00-\\u9fa5]{1,2}(?:树|草|石|墙|屋|房|店|桌|椅|床|灯|河|湖|桥|船|梯|窗|院|街|巷|楼)$");
    private static final Pattern BAD_PREFIXES = Pattern.compile("^(?:他|她|它|我|你|您|这|那|每|某|众|诸|各|有|无|不|没|别|再|又|还|也|都|就|才|却|把|将|被|朝|向|对|给|跟|和|与|看|望|盯|瞅|瞪|忙|自).*");
    private static final Pattern CONTAINS_ACTION_VERB = Pattern.compile("(?:看向|看着|望着|盯住|盯着|瞅着|瞪着|扫了|看了|望了|听见|听到|看见|看到|想起|想到|说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|怒道|骂道|哭道|乐道)");
    // 形态学脏词正则（替代无限堆词）：数词/半+量词/时间/方向，程度/连词虚词开头，叠词拟声。
    private static final Pattern MORPH_NUMERAL_MEASURE_BLOCK = Pattern.compile(
            "^[一二三四五六七八九十半每各数几][面边天晌会次下声口气眼脸番个名位].*$");
    private static final Pattern MORPH_DEGREE_CONJ_PREFIX_BLOCK = Pattern.compile(
            "^(?:微|略|而|但|可|却|虽|因|所|若|或|且|既|除|并|直|竟|终|随|主|继|正)[\u4e00-\u9fa5]{1,3}$");
    private static final Pattern MORPH_REDUPLICATED_ONOMATOPOEIA = Pattern.compile(
            "^([\u4e00-\u9fa5])\\1$");
    private static final Pattern MORPH_KINSHIP_REDUPLICATED_ALLOW = Pattern.compile(
            "^(?:爸爸|妈妈|哥哥|姐姐|弟弟|妹妹|爷爷|奶奶|外公|外婆|伯伯|叔叔|姑姑|舅舅|婶婶|姥姥|公公|婆婆|囡囡|宝宝|雯雯|西西|笑笑|乐乐|安安|圆圆|朵朵|果果|糖糖)$");
    // 同书高频主语前缀归并时保留的明确亲属/头衔后缀，避免误伤「赵直贤妻」「谭育良妻」等独立角色
    private static final Pattern STICKY_VARIANT_PRESERVE_TAIL = Pattern.compile(
            "^(?:妻|父|母|兄|弟|姐|妹|叔|姨|伯|婶|舅|姑|嫂|爹|娘|婆|公|爷|奶|总|董|哥|王|后|妃|帝|侯|公)$");
    /** 只允许把明确的粘滞后缀归并到主名；像“李丽质/李丽”“林雨欣/林雨”这种短名是另一个独立角色，绝不能吞并。 */
    private static final Pattern STICKY_VARIANT_FOLD_TAIL = Pattern.compile(
            "^(?:儿|子|氏|家|儿家|姑娘|公子|小姐|大人|哥哥|姐姐|弟弟|妹妹)$");
    // 封闭集合正向结构先验（替代无限堆词）：复姓/百家姓 + 1-2字、封闭称谓/亲属尾缀、叠字小名、句末语气词。
    private static final String COMPOUND_SURNAMES =
            "(?:欧阳|司马|上官|诸葛|夏侯|皇甫|慕容|东方|独孤|尉迟|长孙|公孙|南宫|轩辕|宇文|令狐|端木|司徒|司空|百里|申屠|赫连|拓跋|宗政|濮阳|闻人|太史|西门|东门|羊舌|呼延|梁丘|左丘|东郭|南门|微生|有琴)";
    private static final String SINGLE_SURNAMES =
            "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏水窦章"
            + "云苏潘葛奚范彭郎鲁韦昌马苗凤花方俞任袁柳酆鲍史唐费廉岑薛雷贺倪汤滕殷罗毕郝邬安常"
            + "乐于时傅皮卞齐康伍余元卜顾孟平黄和穆萧尹姚邵湛汪祁毛禹狄米贝明臧计伏成戴谈宋茅庞"
            + "熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾路娄危江童颜郭梅盛林刁钟徐邱骆高夏蔡田樊胡凌霍"
            + "虞万支柯昝管卢莫经房裘缪干解应宗丁宣邓郁单杭洪包诸左石崔吉钮龚程嵇邢滑裴陆荣翁荀"
            + "羊於惠甄曲家封芮羿储靳汲邴糜松井段富巫乌焦巴弓牧隗山谷车侯宓蓬全郗班仰秋仲伊宫宁"
            + "仇栾暴甘钭厉戎祖武符刘景詹束龙叶幸司韶郜黎蓟薄印宿白怀蒲邰从鄂索咸籍赖卓蔺屠蒙池"
            + "乔阴胥能苍双闻莘党翟谭贡劳逄姬申扶堵冉宰郦雍郤璩桑桂濮牛寿通边扈燕冀郏浦尚农温别"
            + "庄晏柴瞿阎充慕连茹习宦艾鱼容向古易慎戈廖庾终暨居衡步都耿满弘匡国文寇广禄阙东欧殳"
            + "沃利蔚越夔隆师巩厍聂晁勾敖融冷訾辛阚那简饶空曾毋沙乜养鞠须丰巢关蒯相查后荆红游竺"
            + "权逯盖益桓晋楚闫法汝鄢涂钦归海帅缑亢况岳商牟佘佴伯赏墨谯笪年爱阳佟肖韦";
    private static final Pattern SURNAME_NAME_PRIOR = Pattern.compile(
            "^(?:" + COMPOUND_SURNAMES + "[\u4e00-\u9fa5]{1,2}|[" + SINGLE_SURNAMES + "][\u4e00-\u9fa5]{1,2})$");
    private static final Pattern TITLE_KINSHIP_SUFFIX = Pattern.compile(
            "(?:公子|少爷|小姐|姑娘|夫人|太太|先生|女士|医生|大夫|律师|老师|教授|校长|经理|老板|总裁|"
            + "长老|宗主|掌门|殿下|陛下|大人|将军|统领|队长|组长|科长|部长|局长|书记|主任|师傅|师父|"
            + "警官|法官|护士|管家|丫鬟|侍卫|太监|掌柜|伙计|书生|修士|专员|助理|秘书|"
            + "[总董哥姐弟妹叔伯姨姑嫂爷奶爹娘爸妈父母妻子夫婆公王皇后妃帝侯侠客仙神魔妖鬼僧尼道师祖尊])$");
    private static final Pattern MODAL_PARTICLE_TAIL = Pattern.compile(
            "[呵哈嘿哼啊呀哦嘛呢吧啦哇唉咦唔嗯呦哎诶]+$");
    /** perf177：角色名清洗与校验是逐句热路径，避免每次调用 String.replaceAll/matches 重新编译正则。 */
    private static final Pattern BOOK_PREFIX_STRIP = Pattern.compile("^[《【\\[][^》】\\]]{0,60}[》】\\]]\\s*[+＋]\\s*");
    private static final Pattern ROLE_NAME_NOISE = Pattern.compile("[\\s，。！？；：、“”\"‘’「」『』()（）]");
    private static final Pattern LATIN_S_SUFFIX = Pattern.compile("([\\u4e00-\\u9fa5])[sS]+$");
    private static final Pattern HAN_START_LATIN_END = Pattern.compile("^[\\u4e00-\\u9fa5].*[a-zA-Z]$");
    private static final Pattern AGE_NAME_CHILD = Pattern.compile(".*(?:幼童|孩童|小童|童子|男童|女童|娃娃|小宝|萌宝|奶娃|小孩|小儿).*");
    private static final Pattern AGE_NAME_YOUNG = Pattern.compile(".*(?:王爷|少爷|世子|太子|皇子|公主|郡主).*");
    private static final Pattern AGE_NAME_ELDER = Pattern.compile(".*(?:老者|老头|老翁|老妇|老太|婆婆|爷爷|奶奶|太公|太婆|太君|长老|太师|老爷子|老臣|老夫|老道).*");
    private static final Pattern AGE_NAME_MIDDLE = Pattern.compile(".*(?:大叔|大婶|大妈|阿姨|掌柜|员外|老板|夫人|太太|叔|伯|婶|姨|师父|师傅|父亲|母亲).*");
    private static final Pattern AGE_NAME_TEEN = Pattern.compile(".*(?:少年|少女|小师妹|小师弟|学妹|学弟).*");
    private static final Pattern AGE_TEXT_CHILD = Pattern.compile(".*(?:几岁|幼童|孩童|稚嫩|奶声|童声|小娃娃|玩耍|童稚|抱在怀里).*");
    private static final Pattern AGE_TEXT_TEEN = Pattern.compile(".*(?:少年|少女|小师妹|小师弟).*");
    private static final Pattern AGE_TEXT_ELDER = Pattern.compile(".*(?:白发|苍颜|花甲|古稀|老迈|拄拐|老态|老夫|老朽|老身|年迈).*");
    private static final Pattern AGE_TEXT_MIDDLE = Pattern.compile(".*(?:中年|蓄须|半百|四十多|五十来岁|父亲|母亲|胡须).*");
    private static final Pattern AGE_TEXT_YOUNG = Pattern.compile(".*(?:青年|年轻|毛头小子|年纪轻轻|书生|妙龄|英俊).*");
    private static final Pattern VOICE_GROUP_FEMALE = Pattern.compile(".*(女|姐|妹|娘|婆|姑|姨|奶|妇|婶|萝莉|御姐|少女|女神).*");
    private static final Pattern VOICE_GROUP_MALE = Pattern.compile(".*(男|叔|爷|哥|少爷|少年|少主|公子|正太|大叔|青年男|男青年|老年男|老者|老头|老汉|伯|弟|公).*");
    private static final Pattern VOICE_NAME_FEMALE = Pattern.compile(".*(xiaoxiao|xiaoyi|xiaochen|xiaohan|xiaomo|xiaorui|xiaoshuang|xiaoxuan|xiaoyan|xiaoyou|xiaozhen|woman|female|girl|lady|晓|丽|欣|灵|琴|璃|雯|婷|娜|静|敏|雪|梦|瑶|蕾|婉|娇|甜|女|姐|妹|姑|娘|婆|奶|妇|婶).*");
    private static final Pattern VOICE_NAME_MALE = Pattern.compile(".*(yunxi|yunyang|yunyi|yunjian|yunze|yunfeng|yunhao|\\bman\\b|[-_]man\\b|\\bmale\\b|boy|guy|gentleman|云希|云扬|云健|阿龙|忠祥|逍遥|男|叔|爷|哥|少爷|少年|少主|公子|正太|老年|老者|老头|老汉|大爷|道|博|宇|杰|强|磊|刚|伟).*");

    static boolean hasStructuralPersonPrior(String n) {
        if (n == null || n.length() < 2) return false;
        if (isFamilialDeName(n)) return true;
        if (SURNAME_NAME_PRIOR.matcher(n).matches()) return true;
        if (TITLE_KINSHIP_SUFFIX.matcher(n).find()) return true;
        if (MORPH_KINSHIP_REDUPLICATED_ALLOW.matcher(n).matches()) return true;
        return n.length() == 2 && n.charAt(0) == n.charAt(1);
    }

    static String stripModalParticleTail(String n) {
        if (n == null || n.length() < 3) return n;
        String s = MODAL_PARTICLE_TAIL.matcher(n).replaceAll("");
        return s.length() >= 2 ? s : n;
    }

    public static final class PoolVoice {
        public String id;
        public String name = "";
        public String group = "";
        public String gender = "unknown";
        public String ageGroup = "通用";
        public String tags = "";
        public boolean isOnline;
        public boolean isNarration;
        public boolean isProtagonist;
        // fix56：来自自定义词典（vcge 声学分析）的候选质量信息；旧词典缺省 -1 / 空串。
        public float quality = -1f;
        public float confidence = -1f;
        public String scenes = "";
        public float rateCps = -1f;
        public float hnr = -1f;
        public float jitter = -1f;
        public float shimmer = -1f;
        // fix59：方言避让 / F0 撞车避让 / 起伏度适配字段（缺省 -1 / 空串）
        public float f0Med = -1f;
        public float expressiveness = -1f;
        public String locale = "";

        PoolVoice copyWithId(String newId) {
            PoolVoice c = new PoolVoice();
            c.id = newId;
            c.name = this.name;
            c.group = this.group;
            c.gender = this.gender;
            c.ageGroup = this.ageGroup;
            c.tags = this.tags;
            c.isOnline = this.isOnline;
            c.isNarration = this.isNarration;
            c.isProtagonist = this.isProtagonist;
            c.quality = this.quality;
            c.confidence = this.confidence;
            c.scenes = this.scenes;
            c.rateCps = this.rateCps;
            c.hnr = this.hnr;
            c.jitter = this.jitter;
            c.shimmer = this.shimmer;
            c.f0Med = this.f0Med;
            c.expressiveness = this.expressiveness;
            c.locale = this.locale;
            return c;
        }
    }

    /** fix56：把自定义词典里的性别/年龄（含 vcge 合并结果）和声学字段注入候选音色。 */
    static void applyDictionaryInfo(PoolVoice pv, Context ctx) {
        if (pv == null) return;
        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(pv.id, pv.name);
        if (ce == null) return;
        VoiceMetaStore.Meta manual = VoiceMetaStore.getManualOverride(ctx, pv.id);
        boolean keepGender = manual != null && !isEmptyStr(manual.gender);
        boolean keepAge = manual != null && !isEmptyStr(manual.ageGroup);
        applyDictionaryEntry(pv, ce, keepGender, keepAge);
    }

    static void applyDictionaryEntry(PoolVoice pv, CustomVoiceDictStore.Entry ce) {
        applyDictionaryEntry(pv, ce, false, false);
    }

    static void applyDictionaryEntry(PoolVoice pv, CustomVoiceDictStore.Entry ce,
                                     boolean keepGender, boolean keepAge) {
        if (pv == null || ce == null) return;
        if (!keepGender && !isEmptyStr(ce.gender)) pv.gender = ce.gender;
        if (!keepAge && !isEmptyStr(ce.ageGroup)) {
            String ageLbl = VoiceMetaStore.ageGroupKeyToLabel(ce.ageGroup, pv.gender);
            if (!isEmptyStr(ageLbl)) pv.ageGroup = ageLbl;
        }
        if (!isEmptyStr(ce.scenes)) pv.scenes = ce.scenes;
        pv.quality = ce.quality;
        pv.confidence = ce.confidence;
        pv.rateCps = ce.rateCps;
        pv.hnr = ce.hnr;
        pv.jitter = ce.jitter;
        pv.shimmer = ce.shimmer;
        pv.f0Med = ce.f0Med;
        pv.expressiveness = ce.expressiveness;
        if (!isEmptyStr(ce.locale)) pv.locale = ce.locale;
    }

    static boolean isAutoGeneratedPersonKey(String personKey) {
        if (personKey == null) return false;
        return personKey.startsWith(AUTO_PREFIX + "+")
                || personKey.startsWith("通用角色+")
                || personKey.startsWith("女性配角+")
                || personKey.startsWith("男性配角+")
                || personKey.startsWith("配角+")
                || personKey.startsWith("男性青年+")
                || personKey.startsWith("男性中年+")
                || personKey.startsWith("男性老年+")
                || personKey.startsWith("男性少年+")
                || personKey.startsWith("男性儿童+")
                || personKey.startsWith("女性青年+")
                || personKey.startsWith("女性中年+")
                || personKey.startsWith("女性老年+")
                || personKey.startsWith("女性少年+")
                || personKey.startsWith("女性儿童+");
    }

    static final class HostRoleRule {
        final String name;
        final String speakerId;
        final Pattern compiledRegex;
        final boolean isAbstract;

        HostRoleRule(String name, String speakerId, Pattern compiledRegex, boolean isAbstract) {
            this.name = name;
            this.speakerId = speakerId;
            this.compiledRegex = compiledRegex;
            this.isAbstract = isAbstract;
        }

        boolean matchesRoleName(String candidate) {
            if (candidate == null || candidate.isEmpty()) return false;
            if (!isAbstract && name != null && !name.isEmpty()) {
                String pure = name;
                int plus = pure.indexOf('+');
                if (plus >= 0 && plus + 1 < pure.length()) pure = pure.substring(plus + 1);
                if (pure.trim().equals(candidate)) return true;
            }
            if (compiledRegex != null) {
                try {
                    if (compiledRegex.matcher(candidate).find()) return true;
                    if (compiledRegex.matcher(candidate + "说道：").find()) return true;
                } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    private static volatile List<PoolVoice> sCachedPool = null;
    private static volatile long sCachedPoolMs = 0L;
    private static volatile Set<String> sAssetStopwords = Collections.emptySet();
    private static final AtomicBoolean ASSET_STOPWORDS_LOADED = new AtomicBoolean(false);

    static void ensureAssetStopwordsLoaded(Context ctx) {
        if (ctx == null || !ASSET_STOPWORDS_LOADED.compareAndSet(false, true)) return;
        try {
            Set<String> loaded = new java.util.HashSet<>();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(ctx.getAssets().open("stopwords.txt"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String w = line.trim();
                    // 仅吸收 2 字及以上整词，跳过单字以免误伤姓氏
                    if (w.length() >= 2 && w.length() <= 6) {
                        loaded.add(w);
                    }
                }
            }
            if (!loaded.isEmpty()) {
                sAssetStopwords = Collections.unmodifiableSet(loaded);
            }
        } catch (Throwable ignored) {}
    }

    static void setAssetStopwordsForTest(Collection<String> words) {
        if (words == null || words.isEmpty()) {
            sAssetStopwords = Collections.emptySet();
            return;
        }
        Set<String> set = new java.util.HashSet<>();
        for (String w : words) {
            if (w != null) {
                String t = w.trim();
                if (t.length() >= 2 && t.length() <= 6) set.add(t);
            }
        }
        sAssetStopwords = Collections.unmodifiableSet(set);
    }

    public static final String PREF_VOICE_POOL_STRATEGY = "voice_pool_strategy";
    private static final String PREF_USAGE_PER_BOOK = "voice_usage_per_book_v1";

    private static final class PoolSnapshot {
        final long version;
        final List<PoolVoice> voices;
        final long createdAtMs;
        PoolSnapshot(long version, List<PoolVoice> voices) {
            this.version = version;
            this.voices = voices;
            this.createdAtMs = System.currentTimeMillis();
        }
    }

    private static final java.util.concurrent.atomic.AtomicLong POOL_VERSION =
            new java.util.concurrent.atomic.AtomicLong(1L);
    private static volatile PoolSnapshot sPoolSnapshot = null;

    /**
     * 声音池变更/清空后调用：先置空快照再递增版本号，杜绝异步写回竞态。
     */
    public static void invalidatePoolSnapshot() {
        sPoolSnapshot = null;
        sCachedPool = null;
        sCachedPoolMs = 0L;
        POOL_VERSION.incrementAndGet();
    }

    public static Map<String, Integer> loadPerBookUsagePublic(Context ctx, String bookKey) {
        return loadPerBookUsage(ctx, bookKey);
    }

    public static void savePerBookUsagePublic(Context ctx, String bookKey, Map<String, Integer> usage) {
        savePerBookUsage(ctx, bookKey, usage);
    }

    private static Map<String, Integer> loadPerBookUsage(Context ctx, String bookKey) {
        Map<String, Integer> out = new HashMap<>();
        if (ctx == null || isEmptyStr(bookKey)) return out;
        try {
            String raw = ctx.getSharedPreferences("cloud_tts_prefs", Context.MODE_PRIVATE)
                    .getString(PREF_USAGE_PER_BOOK, "");
            if (isEmptyStr(raw)) return out;
            org.json.JSONObject root = new org.json.JSONObject(raw);
            org.json.JSONObject bk = root.optJSONObject(bookKey);
            if (bk == null) return out;
            java.util.Iterator<String> it = bk.keys();
            while (it.hasNext()) {
                String vid = it.next();
                int cnt = bk.optInt(vid, 0);
                if (!isEmptyStr(vid) && cnt > 0) out.put(vid, cnt);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void savePerBookUsage(Context ctx, String bookKey, Map<String, Integer> usage) {
        if (ctx == null || isEmptyStr(bookKey) || usage == null || usage.isEmpty()) return;
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences("cloud_tts_prefs", Context.MODE_PRIVATE);
            String raw = sp.getString(PREF_USAGE_PER_BOOK, "");
            org.json.JSONObject root = isEmptyStr(raw) ? new org.json.JSONObject() : new org.json.JSONObject(raw);
            org.json.JSONObject bk = new org.json.JSONObject();
            for (Map.Entry<String, Integer> e : usage.entrySet()) {
                if (!isEmptyStr(e.getKey()) && e.getValue() != null && e.getValue() > 0) {
                    bk.put(e.getKey(), e.getValue().intValue());
                }
            }
            root.put(bookKey, bk);
            sp.edit().putString(PREF_USAGE_PER_BOOK, root.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static final class FoundRole {
        public String name;
        public String gender = "unknown";
        public String age = "young";
        public String importance = "supporting";
        public List<String> aliases = new ArrayList<>();
    }

    private BackgroundRoleAnalyzer() {}

    private static boolean isEmptyStr(String s) { return s == null || s.isEmpty(); }

    public static void onUtterance(Context ctx, String text) {
        if (ctx == null || isEmptyStr(text)) return;
        if (!AudioPostProcessCallback.shouldUseAiAutoAssign(ctx)) return;
        ensureAssetStopwordsLoaded(ctx);
        String clean = text.trim();
        if (clean.length() < 8) return;

        final String snapshot;
        final String capturedBook;
        final long capturedEpoch;
        synchronized (BackgroundRoleAnalyzer.class) {
            capturedBook = AudioPostProcessCallback.cleanBookName(AudioPostProcessCallback.getActiveBookName(ctx));
            capturedEpoch = sBookEpoch;
        }
        long nowUtter = System.currentTimeMillis();
        synchronized (BUFFER) {
            // A book switch may have happened after context capture but before the buffer lock.
            if (capturedEpoch != sBookEpoch) return;
            if ((sLastUtteranceMs > 0L && (nowUtter - sLastUtteranceMs) > 180_000L)
                    || DialogueContextTracker.isChapterBreak(clean)) {
                BUFFER.setLength(0);
                sCharsSinceLast = 0;
            }
            sLastUtteranceMs = nowUtter;
            if (BUFFER.length() > 0) BUFFER.append('\n');
            BUFFER.append(clean);
            if (BUFFER.length() > MAX_BUFFER_CHARS) {
                BUFFER.delete(0, BUFFER.length() - MAX_BUFFER_CHARS);
            }
            sCharsSinceLast += clean.length();

            boolean hasQuote = clean.contains("“") || clean.contains("\"") || clean.contains("「");
            int threshold = hasQuote ? STEP_CHARS_DIALOGUE : STEP_CHARS_NORMAL;
            long now = System.currentTimeMillis();
            if (BUFFER.length() < MIN_TRIGGER_LEN || sCharsSinceLast < threshold) return;
            if ((now - sLastRunMs) < COOLDOWN_MS) return;
            if (!RUNNING.compareAndSet(false, true)) return;

            sCharsSinceLast = 0;
            sLastRunMs = now;
            snapshot = BUFFER.toString();
        }

        final Context appCtx = ctx.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                analyzeAndAssign(appCtx, snapshot, capturedBook, capturedEpoch);
            } catch (Throwable ignored) {
            } finally {
                RUNNING.set(false);
            }
        });
    }

    public static int getVoicePoolStrategy(Context ctx) {
        if (ctx == null) return 0;
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE)
                    .getInt(PREF_VOICE_POOL_STRATEGY, 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static void setVoicePoolStrategy(Context ctx, int strategy) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putInt(PREF_VOICE_POOL_STRATEGY, strategy).apply();
        } catch (Throwable ignored) {}
    }

    private static void analyzeAndAssign(Context ctx, String sample, String capturedBook, long capturedEpoch) {
        if (!isBookContextCurrent(ctx, capturedBook, capturedEpoch)
                || !AudioPostProcessCallback.shouldUseAiAutoAssign(ctx) || sample.length() < MIN_TRIGGER_LEN) {
            return;
        }
        HostBridge.ensureRoleCacheCapacity(ctx, 500);
        ensureAssetStopwordsLoaded(ctx);
        List<PoolVoice> pool = loadPoolVoices(ctx);
        if (pool.isEmpty()) return;
        // Never infer or switch the active book from character-name hits in sample text.
        // The book identity is captured when the utterance enters the buffer.
        String effectiveBook = capturedBook;
        Map<String, String> existing = loadExistingRoles(ctx, effectiveBook);
        Set<String> knownPureNames = extractPureNames(existing);
        List<FoundRole> candidates = null;
        try {
            candidates = analyzeWithAi(ctx, sample, knownPureNames, 12, true);
        } catch (Throwable ignored) {
            // AI 失败或超时时回退到本地保守规则提取
        }
        if (candidates == null || candidates.isEmpty()) {
            try {
                candidates = analyzeLocally(sample, knownPureNames, 12);
            } catch (Throwable ignored) {
                return;
            }
        }
        if (candidates == null || candidates.isEmpty()) return;

        int strategy = getVoicePoolStrategy(ctx);
        Map<String, Integer> usageCount = loadPerBookUsage(ctx, effectiveBook);
        for (String v : existing.values()) {
            if (!isEmptyStr(v)) {
                int cur = usageCount.getOrDefault(v, 0);
                usageCount.put(v, cur + 1);
            }
        }
        boolean hasFemaleProt = false;
        boolean hasMaleProt = false;
        for (String k : existing.keySet()) {
            if (k == null) continue;
            if (k.contains("女性主角") || k.contains("女主角")) hasFemaleProt = true;
            if (k.contains("男性主角") || k.contains("男主角")) hasMaleProt = true;
        }

        List<FoundRole> toSave = new ArrayList<>();
        List<FoundRole> aliasOnly = new ArrayList<>();
        Map<String, String> assignedMap = new LinkedHashMap<>();
        Map<String, String> prefixMap = new LinkedHashMap<>();
        Map<String, String> upgradeOldKeys = new LinkedHashMap<>();
        Map<String, Boolean> protMap = new HashMap<>();

        boolean groupByBook = AudioPostProcessCallback.isGroupByBookEnabled(ctx) && !isEmptyStr(effectiveBook);
        String bookGroupPrefix = groupByBook ? AudioPostProcessCallback.formatBookGroupPrefix(effectiveBook) : "";
        for (FoundRole r : candidates) {
            if (r == null || isEmptyStr(r.name)) continue;
            String lockedPrefix = groupByBook ? bookGroupPrefix : resolveLockedRolePrefix(r.gender);
            boolean canBeProt = "protagonist".equalsIgnoreCase(r.importance)
                    && (("female".equals(r.gender) && !hasFemaleProt) || ("male".equals(r.gender) && !hasMaleProt));
            if (canBeProt && !groupByBook) {
                lockedPrefix = "female".equals(r.gender) ? "女性主角" : "男性主角";
            }

            if (isAlreadyAssigned(ctx, effectiveBook, existing, lockedPrefix, r.name, r.aliases)) {
                String upgradeKey = null;
                if (!DialogueContextTracker.isKnownHostManualRole(r.name)
                        && ("male".equals(r.gender) || "female".equals(r.gender))
                        && Math.abs(inferRoleGenderScore(sample, r.name)) >= 4) {
                    String candKey = findUpgradeableGenericAutoKey(existing, r.name, r.gender);
                    if (candKey != null) {
                        String oldVoiceId = existing.get(candKey);
                        String oldVoiceGender = getPoolVoiceGender(pool, oldVoiceId);
                        if (!"unknown".equals(oldVoiceGender) && !r.gender.equals(oldVoiceGender)) {
                            upgradeKey = candKey;
                        }
                    }
                }
                if (upgradeKey == null) {
                    aliasOnly.add(r);
                    continue;
                }
                upgradeOldKeys.put(r.name, upgradeKey);
            }
            String rTraits = VoiceTimbreAnalyzer.extractRoleTraits(
                    (r.name == null ? "" : r.name) + " " + (r.age == null ? "" : r.age));
            PoolVoice picked = canBeProt
                    ? pickBalancedVoice(pool, r.gender, r.age, usageCount, strategy, true, rTraits)
                    : pickBalancedVoice(pool, r.gender, r.age, usageCount, strategy, false, rTraits);
            if (picked == null || isEmptyStr(picked.id)) continue;
            if (canBeProt) {
                if ("female".equals(r.gender)) hasFemaleProt = true;
                else hasMaleProt = true;
            }
            usageCount.put(picked.id, usageCount.getOrDefault(picked.id, 0) + 1);
            toSave.add(r);
            assignedMap.put(r.name, picked.id);
            prefixMap.put(r.name, lockedPrefix);
            protMap.put(r.name, canBeProt);
        }
        if (toSave.isEmpty() && aliasOnly.isEmpty()) return;
        if (!isEmptyStr(effectiveBook)) {
            savePerBookUsage(ctx, effectiveBook, usageCount);
        }

        try {
            // Serialize the final validation and writes with active-book changes.
            synchronized (BackgroundRoleAnalyzer.class) {
                if (!isBookContextCurrent(ctx, capturedBook, capturedEpoch)) return;
                // fix130：锁外选音期间绑定表可能已被宿主/手动编辑/另一路自动分配修改，
                // 进锁后必须换成最新快照，避免用旧 existing 覆盖刚写入的角色。
                Map<String, String> latest = loadExistingRoles(ctx, effectiveBook);
                existing.clear();
                existing.putAll(latest);
                for (FoundRole r : aliasOnly) {
                    if (!isBookContextCurrent(ctx, capturedBook, capturedEpoch)) return;
                    DialogueContextTracker.recordRoleAliases(ctx, effectiveBook, r.name, r.aliases);
                }
                for (FoundRole r : toSave) {
                    if (!isBookContextCurrent(ctx, capturedBook, capturedEpoch)) return;
                    String voiceId = assignedMap.get(r.name);
                    if (isEmptyStr(voiceId)) continue;
                    String rolePrefix = prefixMap.getOrDefault(r.name, resolveLockedRolePrefix(r.gender));
                    String oldUpgradeKey = upgradeOldKeys.get(r.name);
                    if (oldUpgradeKey != null) {
                        if (!existing.containsKey(oldUpgradeKey)) {
                            DialogueContextTracker.recordRoleAliases(ctx, effectiveBook, r.name, r.aliases);
                            continue; // 已被另一线程升级完成
                        }
                        if (existing.containsKey(rolePrefix + "+" + r.name)) {
                            DialogueContextTracker.recordRoleAliases(ctx, effectiveBook, r.name, r.aliases);
                            continue;
                        }
                        String oldVoiceVal = existing.get(oldUpgradeKey);
                        HostBridge.deleteVoicePair(oldUpgradeKey, oldVoiceVal);
                        existing.remove(oldUpgradeKey);
                        existing.remove(r.name);
                    } else if (isAlreadyAssigned(ctx, effectiveBook, existing, rolePrefix, r.name, r.aliases)) {
                        DialogueContextTracker.recordRoleAliases(ctx, effectiveBook, r.name, r.aliases);
                        continue;
                    }
                    String key = r.name.contains("+") ? r.name : (rolePrefix + "+" + r.name);
                    // 单写入口：HostBridge 内部同时落 CoreKernel.roles、宿主 VoicePair 与 O6.j.d 缓存
                    HostBridge.putRoleMemoryCache(key, voiceId);
                    existing.put(key, voiceId);
                    existing.put(r.name, voiceId);
                    boolean isProt = Boolean.TRUE.equals(protMap.get(r.name));
                    DialogueContextTracker.recordRoleAbstractLabel(ctx, key,
                            DialogueContextTracker.formatAbstractRoleLabel(r.gender, r.age, isProt));
                    DialogueContextTracker.recordRoleAliases(ctx, effectiveBook, r.name, r.aliases);
                }
                DialogueContextTracker.invalidateVoicePairCache();
            }
        } catch (Throwable ignored) {}
    }

    private static String findUpgradeableGenericAutoKey(Map<String, String> existing, String pureName, String newGender) {
        if (existing == null || pureName == null || (!"male".equals(newGender) && !"female".equals(newGender))) {
            return null;
        }
        String expectedPrefix = resolveLockedRolePrefix(newGender);
        for (String k : existing.keySet()) {
            if (!isAutoGeneratedPersonKey(k)) continue;
            int plus = k.indexOf('+');
            String right = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1).trim() : "";
            if (pureName.equals(right) && !k.startsWith(expectedPrefix + "+")) {
                return k;
            }
        }
        return null;
    }

    private static boolean isAlreadyAssigned(Context ctx, String bookName, Map<String, String> existing,
                                             String prefix, String name, List<String> aliases) {
        if (ctx != null) {
            String mappedMain = DialogueContextTracker.resolveAliasToMainRole(ctx, bookName, name);
            if (!isEmptyStr(mappedMain) && !mappedMain.equals(name)
                    && isAlreadyAssigned(existing, prefix, mappedMain, null)) {
                return true;
            }
        }
        return isAlreadyAssigned(existing, prefix, name, aliases);
    }

    private static boolean isAlreadyAssigned(Map<String, String> existing, String prefix, String name, List<String> aliases) {
        if (DialogueContextTracker.isKnownHostManualRole(name)) return true;
        Set<String> pureNames = extractPureNames(existing);
        if (pureNames.contains(name) || isDerivedFromKnownRole(name, pureNames)) return true;
        if (existing.containsKey(prefix + "+" + name) || existing.containsKey(name)) return true;
        String resolvedSelf = DialogueContextTracker.resolveTitleAliasRole(name, pureNames);
        if (resolvedSelf != null) return true;
        if (aliases != null) {
            for (String al : aliases) {
                if (DialogueContextTracker.isKnownHostManualRole(al)
                        || pureNames.contains(al) || isDerivedFromKnownRole(al, pureNames)
                        || DialogueContextTracker.resolveTitleAliasRole(al, pureNames) != null
                        || existing.containsKey(prefix + "+" + al) || existing.containsKey(al)) {
                    return true;
                }
            }
        }
        for (String k : existing.keySet()) {
            if (k == null) continue;
            int plus = k.indexOf('+');
            String kName = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1) : k;
            if (kName.contains("*") || kName.contains("|") || kName.contains("[") || kName.contains("(")) {
                try {
                    if (Pattern.compile(kName).matcher(name).matches()) return true;
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    public static String normalizeGenderString(String raw) {
        if (raw == null) return "unknown";
        String g = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if ("male".equals(g) || "m".equals(g) || "男".equals(g) || "男性".equals(g)) return "male";
        if ("female".equals(g) || "f".equals(g) || "女".equals(g) || "女性".equals(g)) return "female";
        return "unknown";
    }

    public static List<FoundRole> parseAiRolesJson(String resp, String sample, Collection<String> knownPureNames, int maxRoles) {
        if (resp == null) return null;
        String t = resp.trim();
        if (t.startsWith("```")) {
            t = t.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int start = t.indexOf('[');
        int end = t.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        t = t.substring(start, end + 1);
        try {
            JSONArray arr = new JSONArray(t);
            List<FoundRole> out = new ArrayList<>();
            for (int i = 0; i < arr.length() && out.size() < maxRoles; i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String rawName = obj.optString("name", "").trim();
                String name = cleanAndNormalizeRoleName(rawName, knownPureNames);
                if (name == null) continue;
                FoundRole r = new FoundRole();
                r.name = name;
                String normG = normalizeGenderString(obj.optString("gender", "unknown"));
                r.gender = "unknown".equals(normG) ? inferRoleGenderFromContext(sample, name) : normG;
                String aiAge = normalizeAgeBucket(obj.optString("age", "young"));
                if ("young".equals(aiAge)) {
                    String localAge = inferRoleAgeFromContext(sample, name);
                    r.age = !"young".equals(localAge) ? localAge : aiAge;
                } else {
                    r.age = aiAge;
                }
                String imp = obj.optString("importance", "supporting").trim().toLowerCase(java.util.Locale.ROOT);
                r.importance = ("protagonist".equals(imp) || "minor".equals(imp)) ? imp : "supporting";
                JSONArray alArr = obj.optJSONArray("aliases");
                if (alArr != null) {
                    for (int j = 0; j < alArr.length(); j++) {
                        String rawAl = alArr.optString(j, "").trim();
                        String al = cleanAndNormalizeRoleName(rawAl, knownPureNames);
                        if (al != null && !al.equals(name) && !r.aliases.contains(al)) {
                            r.aliases.add(al);
                        }
                    }
                }
                out.add(r);
            }
            if (arr.length() > 0 && out.isEmpty()) return null;
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static List<FoundRole> analyzeRoles(Context ctx, String sample, int maxRoles,
                                               boolean includeImportance, Collection<String> knownPureNames,
                                               boolean allowAi) {
        if (sample == null || sample.trim().isEmpty()) return Collections.emptyList();
        List<FoundRole> aiRoles = null;
        String apiKey = (allowAi && ctx != null && AiConfigHelper.isConfigured(ctx)) ? AiConfigHelper.getApiKey(ctx) : null;
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            try {
                aiRoles = analyzeWithAi(ctx, sample, knownPureNames, maxRoles, includeImportance);
            } catch (Throwable ignored) {}
        }
        List<FoundRole> localRoles = analyzeLocally(sample, knownPureNames, maxRoles);
        if (aiRoles == null || aiRoles.isEmpty()) {
            return localRoles;
        }
        // 真正的 AI + 本地混合：AI 负责性别/年龄/别名/定位，过滤无结构先验的 AI 误报，并补回 AI 漏抓的本地高置信人名
        List<FoundRole> merged = new ArrayList<>();
        java.util.Set<String> covered = new java.util.LinkedHashSet<>();
        for (FoundRole ar : aiRoles) {
            if (ar == null || ar.name == null || ar.name.isEmpty()) continue;
            if (!hasStructuralPersonPrior(ar.name)) {
                int c = 0, idx = 0;
                while (sample != null && (idx = sample.indexOf(ar.name, idx)) >= 0) {
                    c++;
                    idx += ar.name.length();
                }
                if (c < 5) continue;
            }
            if (covered.add(ar.name)) {
                merged.add(ar);
            }
            if (ar.aliases != null) {
                for (String al : ar.aliases) {
                    if (al != null && !al.trim().isEmpty()) covered.add(al.trim());
                }
            }
        }
        for (FoundRole lr : localRoles) {
            if (merged.size() >= maxRoles) break;
            if (lr == null || lr.name == null || lr.name.isEmpty()) continue;
            if (!hasStructuralPersonPrior(lr.name)) continue;
            if (covered.contains(lr.name)) continue;
            merged.add(lr);
            covered.add(lr.name);
        }
        return merged;
    }

    private static List<FoundRole> analyzeWithAi(Context ctx, String sample, Collection<String> knownPureNames,
                                                   int maxRoles, boolean includeImportance) throws Exception {
        String sys = "你是小说多角色配音建档器。从文本中提取有明确名字/稳定称谓且实际出场对话的人物，仅输出紧凑 JSON 数组，严禁 Markdown、代码块或任何解释。\n"
                + "每项格式：{\"name\":\"主名\",\"aliases\":[\"别名\"],\"gender\":\"male|female|unknown\",\"age\":\"child|teen|young|middle|elder\""
                + (includeImportance ? ",\"importance\":\"protagonist|supporting|minor\"" : "") + "}\n"
                + "规则：\n"
                + "1. 主名纯净：仅 2-4 字人物专名或固定身份称谓；严禁混入动作/神态/修饰词（如「冷笑」「拱手」「口中的三子」），严禁提取代词（我/你/她）、泛称（众人/路人/某人）或仅出现一次的无名龙套。\n"
                + "2. 强制归并：同一人物的本名、昵称、化名、代号、排行、职务、卧底/马甲必须合并为一条，用最常用真名作 name，其余放入 aliases；仅当文本明确表示性别不同或年龄阶段显著不同（如童年回忆 vs 成年）时才拆为两条。\n"
                + "3. 性别与年龄：只依据文本对该角色本人的当前描写判断，不要因台词里提及他人或回忆/死亡/姓名用字（如「老」「少」「童」）而误判；不确定性别填 unknown，主角无明确老年描写时默认 young。"
                + (includeImportance ? "\n4. 重要度：仅故事核心男女主填 protagonist，常驻配角填 supporting，偶现配角填 minor。" : "");
        String user = "请系统性提取以下小说片段中所有有明确姓名/称谓且有对话出场的角色（上限" + maxRoles
                + "个，不含无名路人，合并同一人别名，勿提前截断）：\n\n" + sample;
        String resp = AiConfigHelper.chatCompletion(ctx, sys, user, includeImportance ? 1800 : 900);
        List<FoundRole> parsed = parseAiRolesJson(resp, sample, knownPureNames, maxRoles);
        if (parsed == null) parsed = new ArrayList<>();
        // 长文本异常少返回（如 6 万字仅返回 1 人）时自动换 Key 重试一次，取更完整的结果
        if (sample != null && sample.length() >= 5000 && parsed.size() < 3) {
            try {
                String retryResp = AiConfigHelper.chatCompletion(ctx, sys, user, includeImportance ? 1800 : 900);
                List<FoundRole> retryParsed = parseAiRolesJson(retryResp, sample, knownPureNames, maxRoles);
                if (retryParsed != null && retryParsed.size() > parsed.size()) {
                    return retryParsed;
                }
            } catch (Throwable ignored) {}
        }
        return absorbStickyVariantsAgainstList(parsed, sample);
    }

    private static List<FoundRole> absorbStickyVariantsAgainstList(List<FoundRole> roles, String sample) {
        if (roles == null || roles.size() < 2) return roles;
        Map<String, Integer> freqMap = new LinkedHashMap<>();
        if (sample != null && !sample.isEmpty()) {
            for (FoundRole r : roles) {
                if (r == null || r.name == null || r.name.length() < 2) continue;
                int c = 0, idx = 0;
                while ((idx = sample.indexOf(r.name, idx)) >= 0) {
                    c++;
                    idx += r.name.length();
                }
                freqMap.put(r.name, c);
            }
        }
        List<FoundRole> out = new ArrayList<>();
        java.util.Set<String> kept = new java.util.LinkedHashSet<>();
        for (FoundRole r : roles) {
            if (r == null || r.name == null || r.name.isEmpty()) continue;
            boolean folded = false;
            if (r.name.length() >= 3) {
                for (FoundRole base : roles) {
                    if (base == null || base.name == null || base.name.length() < 2 || base.name.length() >= r.name.length()) continue;
                    int diff = r.name.length() - base.name.length();
                    if (diff > 2 || !r.name.startsWith(base.name)) continue;
                    String tail = r.name.substring(base.name.length());
                    if (STICKY_VARIANT_PRESERVE_TAIL.matcher(tail).matches()) continue;
                    if (!STICKY_VARIANT_FOLD_TAIL.matcher(tail).matches()) continue;
                    int baseCnt = freqMap.getOrDefault(base.name, 0);
                    int varCnt = freqMap.getOrDefault(r.name, 0);
                    if (baseCnt >= varCnt && baseCnt >= 1) {
                        folded = true;
                        break;
                    }
                }
            }
            if (!folded && kept.add(r.name)) {
                out.add(r);
            }
        }
        return out;
    }

    public static List<Map.Entry<String, Integer>> extractLocalRoleCounts(String sample) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (sample == null || sample.isEmpty()) return new ArrayList<>();
        Matcher m1 = DIALOGUE_CUE_BEFORE.matcher(sample);
        while (m1.find()) {
            String n = cleanAndNormalizeRoleName(m1.group(1), null);
            if (n != null) counts.put(n, counts.getOrDefault(n, 0) + 1);
        }
        Matcher m2 = DIALOGUE_CUE_AFTER.matcher(sample);
        while (m2.find()) {
            String n = cleanAndNormalizeRoleName(m2.group(1), null);
            if (n != null) counts.put(n, counts.getOrDefault(n, 0) + 1);
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String name = e.getKey();
            int freq = e.getValue();
            // 3-4 字候选要求至少出现 2 次；无姓氏/称谓/叠字正向结构先验的候选需高频独立出现（>=5次）
            if (name.length() >= 3 && freq < 2) continue;
            if (!hasStructuralPersonPrior(name) && freq < 5) continue;
            sorted.add(e);
        }
        Collections.sort(sorted, (a, b) -> b.getValue().compareTo(a.getValue()));
        return sorted;
    }

    public static List<FoundRole> analyzeLocally(String sample, Collection<String> knownPureNames) {
        return analyzeLocally(sample, knownPureNames, 12);
    }

    public static List<FoundRole> analyzeLocally(String sample, Collection<String> knownPureNames, int maxRoles) {
        List<Map.Entry<String, Integer>> sorted = extractLocalRoleCounts(sample);
        Map<String, Integer> mergedCounts = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : sorted) {
            String cleaned = cleanAndNormalizeRoleName(e.getKey(), knownPureNames);
            if (cleaned == null) continue;
            mergedCounts.put(cleaned, mergedCounts.getOrDefault(cleaned, 0) + e.getValue());
        }
        Map<String, Integer> absorbed = absorbLowFreqStickyVariants(mergedCounts);
        List<Map.Entry<String, Integer>> finalList = new ArrayList<>(absorbed.entrySet());
        finalList.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<FoundRole> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : finalList) {
            FoundRole r = new FoundRole();
            r.name = e.getKey();
            r.gender = inferRoleGenderFromContext(sample, r.name);
            r.age = inferRoleAgeFromContext(sample, r.name);
            r.importance = "supporting";
            out.add(r);
            if (out.size() >= maxRoles) break;
        }
        return out;
    }

    /**
     * 同书高频主语自包含归并：若 X (长度>=2) 已是本书高频角色，则将低频 X+1~2字 变体
     * （如「孙明接口」「颜雨峰奇」「沈曼一边」「王学超大」）归并回 X；保留亲属/头衔后缀（如「赵直贤妻」）。
     */
    static Map<String, Integer> absorbLowFreqStickyVariants(Map<String, Integer> counts) {
        if (counts == null || counts.size() < 2) return counts == null ? new LinkedHashMap<>() : new LinkedHashMap<>(counts);
        Map<String, Integer> out = new LinkedHashMap<>(counts);
        List<String> keys = new ArrayList<>(counts.keySet());
        keys.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String k : keys) {
            if (k == null || k.length() < 3) continue;
            Integer kCnt = out.get(k);
            if (kCnt == null) continue;
            String bestBase = null;
            int bestBaseCnt = -1;
            for (String base : counts.keySet()) {
                if (base == null || base.length() < 2 || base.length() >= k.length()) continue;
                int diff = k.length() - base.length();
                if (diff > 2 || !k.startsWith(base)) continue;
                String tail = k.substring(base.length());
                if (STICKY_VARIANT_PRESERVE_TAIL.matcher(tail).matches()) continue;
                Integer bCnt = out.get(base);
                if (bCnt != null && bCnt >= kCnt && (base.length() > (bestBase == null ? 0 : bestBase.length())
                        || (base.length() == (bestBase == null ? 0 : bestBase.length()) && bCnt > bestBaseCnt))) {
                    bestBase = base;
                    bestBaseCnt = bCnt;
                }
            }
            if (bestBase != null) {
                out.put(bestBase, out.get(bestBase) + kCnt);
                out.remove(k);
            }
        }
        return out;
    }

    public static boolean isValidRoleName(String n) {
        if (n == null || n.isEmpty() || n.length() < 2 || n.length() > 6) return false;
        if (STOP_NAMES.matcher(n).matches()) return false;
        if (TRAILING_ADVERB_TAIL.matcher(n).find()) return false;
        if (MORPH_NUMERAL_MEASURE_BLOCK.matcher(n).matches()) return false;
        if (MORPH_DEGREE_CONJ_PREFIX_BLOCK.matcher(n).matches()) return false;
        if (MORPH_REDUPLICATED_ONOMATOPOEIA.matcher(n).matches()
                && !MORPH_KINSHIP_REDUPLICATED_ALLOW.matcher(n).matches()) return false;
        if (sAssetStopwords.contains(n)) return false;
        if (BAD_PARTICLES.matcher(n).matches() && !isFamilialDeName(n)) return false;
        if (PHRASE_OR_RANK_BLOCK.matcher(n).matches()) return false;
        if (RAN_SUFFIX_BLOCK.matcher(n).matches()) return false;
        if (CONTAINS_ACTION_VERB.matcher(n).find()) return false;
        boolean reduplicated = n.length() >= 3 && n.charAt(n.length() - 1) == n.charAt(n.length() - 2);
        if (reduplicated && n.length() == 3 && "笑哭怒乐气急冷慢恶傻呆喜羞怯阴亮沉".indexOf(n.charAt(0)) >= 0) return false;
        if (!reduplicated && n.length() >= 3 && TRAILING_ADVERB_CHARS.indexOf(n.charAt(n.length() - 1)) >= 0) return false;
        if (!reduplicated && BAD_SUFFIXES.matcher(n).matches()) return false;
        if (OBJECT_TAIL_BLOCK.matcher(n).matches()) return false;
        if (BAD_PREFIXES.matcher(n).matches() && !keepsPrepCharSurname(n)) return false;
        if (HAN_START_LATIN_END.matcher(n).matches()) return false;
        return true;
    }

    public static String cleanAndNormalizeRoleName(String raw, Collection<String> knownRoles) {
        if (raw == null) return null;
        String s = raw.trim();
        // 宿主 VoicePair 的原始键是「《书名》+角色」，先剥成纯人名，否则角色表和声音池永远匹配不上
        s = BOOK_PREFIX_STRIP.matcher(s).replaceFirst("");
        int plusIdx = Math.max(s.lastIndexOf('+'), s.lastIndexOf('＋'));
        if (plusIdx > 0 && plusIdx < s.length() - 1) {
            String plusTail = s.substring(plusIdx + 1).trim();
            if (!plusTail.isEmpty()) s = plusTail;
        }
        s = ROLE_NAME_NOISE.matcher(s).replaceAll("");
        s = LATIN_S_SUFFIX.matcher(s).replaceAll("$1");
        if (s.isEmpty()) return null;
        s = LEADING_MODIFIER_PREFIX.matcher(s).replaceFirst("");
        s = stripModalParticleTail(s);
        Matcher avm = CONTAINS_ACTION_VERB.matcher(s);
        if (avm.find() && avm.start() >= 2) {
            s = s.substring(0, avm.start());
        }
        boolean changed = true;
        while (changed && s.length() > 2) {
            changed = false;
            Matcher tm = TRAILING_ADVERB_TAIL.matcher(s);
            if (tm.find() && tm.start() >= 2) {
                s = s.substring(0, tm.start());
                changed = true;
                continue;
            }
            char last = s.charAt(s.length() - 1);
            if (TRAILING_ADVERB_CHARS.indexOf(last) >= 0 && last != s.charAt(s.length() - 2)) {
                s = s.substring(0, s.length() - 1);
                changed = true;
            }
        }
        if (knownRoles != null && !knownRoles.isEmpty()) {
            String bestPrefix = null;
            boolean reduplicated = s.length() >= 3 && s.charAt(s.length() - 1) == s.charAt(s.length() - 2);
            if (!reduplicated) {
                for (String known : knownRoles) {
                    if (known == null || known.length() < 2 || s.equals(known)) continue;
                    if (s.startsWith(known) && s.length() > known.length() && s.length() - known.length() <= 3) {
                        String tail = s.substring(known.length());
                        if (isKnownModifierOrTitleTail(tail)) {
                            if (bestPrefix == null || known.length() > bestPrefix.length()) {
                                bestPrefix = known;
                            }
                        }
                    }
                }
            }
            if (bestPrefix != null) {
                s = bestPrefix;
            } else {
                String aliasResolved = DialogueContextTracker.resolveTitleAliasRole(s, knownRoles);
                if (aliasResolved != null) {
                    s = aliasResolved;
                }
            }
        }
        return isValidRoleName(s) ? s : null;
    }

    private static Set<String> extractPureNames(Map<String, String> existing) {
        Set<String> out = new LinkedHashSet<>();
        if (existing == null) return out;
        for (String k : existing.keySet()) {
            if (k == null || k.isEmpty()) continue;
            int plus = k.indexOf('+');
            String pure = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1).trim() : k.trim();
            if (pure.length() >= 2 && !pure.contains("*") && !pure.contains("|")) {
                out.add(pure);
            }
        }
        return out;
    }

    // 通用称谓尾缀：保留单字常见尊称/亲属尾字，以及任意以常见职衔/称谓根字结尾的 2~3 字官职/宗门/封号（如「郡主/君主/参军/刺史/仙尊/大师兄」）
    private static final Pattern GENERAL_TITLE_TAIL = Pattern.compile(
            "^(?:[老爷爷公总叔伯哥姐弟妹氏]|大[人爷哥姐夫使师]|小[姐弟妹]|老[太爷太太师祖板]|"
            + "[\u4e00-\u9fa5]{1,2}[主长爷王皇帝后妃君伯侯子师圣仙神魔尊祖宗相书郎使将军督领守史令抚官生授理监管制板下兄姐妹叔辈人太娘爵卿尉丞尹判宪台帅座卫保傅辅士事客姑婆奶嫂姨婶姬婢怪痴狂鬼侠尼僧道修])$");
    private static final Pattern KNOWN_TITLE_OR_MOD_TAIL = Pattern.compile(
            "^(?:" + RAN_ADVERBS + "|又|也|却|便|就|还|都|更|大人|主事|公子|少爷|小姐|姑娘|夫人|太太|师父|师傅|长老|宗主|掌门|殿下|陛下|王爷|将军|统领|先生|医生|教授|队长|老板|总)$");

    private static boolean isKnownModifierOrTitleTail(String tail) {
        if (tail == null || tail.isEmpty()) return false;
        return TRAILING_ADVERB_TAIL.matcher(tail).matches()
                || KNOWN_TITLE_OR_MOD_TAIL.matcher(tail).matches()
                || GENERAL_TITLE_TAIL.matcher(tail).matches();
    }

    private static boolean isDerivedFromKnownRole(String name, Collection<String> knownPureNames) {
        if (name == null || knownPureNames == null || knownPureNames.isEmpty()) return false;
        if (name.length() >= 3 && name.charAt(name.length() - 1) == name.charAt(name.length() - 2)) return false;
        for (String known : knownPureNames) {
            if (known == null || known.length() < 2 || name.equals(known)) continue;
            if (name.startsWith(known) && name.length() > known.length()) {
                if (isKnownModifierOrTitleTail(name.substring(known.length()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 姓氏与介词存在歧义时，结合后续字词判断是否为完整人名。 */
    private static boolean keepsPrepCharSurname(String n) {
        if (n.startsWith("诸葛") || n.startsWith("那拉") || n.startsWith("有熊")) return true;
        char head = n.charAt(0);
        if (head != '向' && head != '和' && head != '令') return false;
        char second = n.charAt(1);
        return second != '他' && second != '她' && second != '它'
                && second != '我' && second != '你' && second != '这' && second != '那';
    }

    private static String extractBoundedClauseWindow(String sample, int idx, int nameLen, int maxBefore, int maxAfter) {
        int leftLimit = Math.max(0, idx - maxBefore);
        int start = idx;
        while (start > leftLimit) {
            char c = sample.charAt(start - 1);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') break;
            start--;
        }
        int rightLimit = Math.min(sample.length(), idx + nameLen + maxAfter);
        int end = Math.min(sample.length(), idx + nameLen);
        while (end < rightLimit) {
            char c = sample.charAt(end);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') break;
            end++;
        }
        return sample.substring(start, end);
    }

    private static final Pattern ROLE_FEMALE_TITLE = Pattern.compile(
            "(?:女|姑娘|小姐|夫人|太太|妈|娘|姐|妹|嫂|婆|姨|婶|奶|妃|太后|皇后|王后|姬|妾|婢|丫鬟|丫头|公主|郡主|格格|福晋|才人|婕妤|昭仪|良娣|贵人|女官|女卫|女帝|女皇|女修|女侠|女将|女医|女巫|巫女|尼姑|道姑|师姑|师母|少妇|仙子|圣女|魔女|妖女|神女|侍女|婢女|宫女|绣娘|花魁|大婶|大妈|老太|老妪|老妇|御姐|萝莉|[\u4e00-\u9fa5]氏$|家的$)");
    private static final Pattern ROLE_MALE_TITLE = Pattern.compile(
            "(?:男|少爷|公子|大叔|叔|伯|爷|父|爹|哥|弟|兄|汉|先生|将军|少帅|大帅|元帅|统帅|参军|刺史|太守|县令|知府|知县|府尹|巡抚|总督|提督|都督|尚书|侍郎|丞相|宰相|首辅|太师|太傅|太保|国师|校尉|都尉|太尉|总兵|千户|百户|老者|老头|老翁|老汉|道长|老道|道士|真人|天师|和尚|高僧|老僧|神僧|禅师|方丈|住持|沙弥|相公|官人|丈夫|皇帝|太子|皇子|世子|亲王|郡王|王爷|侯爷|国公|伯爵|公爵|驸马|大侠|少侠|剑客|刀客|剑圣|剑尊|剑魔|老魔|老怪|老鬼|书生|才子|秀才|举人|进士|状元|郎|翁|叟|僧|男修|员外|老爷|公公|太监|道童|小厮|小子|壮汉|大汉|侍卫|锦衣卫)");
    // 传统多为男性但网文中偶见女性的头衔（如“苏宗主/林总裁”）：若语境出现明确女性线索则尊重语境，否则按男性兜底
    private static final Pattern ROLE_USUALLY_MALE_TITLE = Pattern.compile(
            "(?:宗主|掌门|殿主|阁主|谷主|城主|帮主|教主|寨主|舵主|坛主|堂主|长老|师父|师傅|师祖|老祖|掌柜|东家|大夫|总裁|老板|经理|神探|保镖)");
    private static final Pattern ROLE_FEMALE_CTX = Pattern.compile(
            "(?:她|姑娘|小姐|夫人|少女|女子|女人|美妇|少妇|妇人|老妇|老妪|丫鬟|婢女|侍女|宫女|女官|仙子|圣女|美人|绝美|倾城|倾国|婀娜|曼妙|妩媚|娇躯|娇嗔|娇羞|娇笑|酥胸|秀眉|柳眉|桃花眼|樱唇|朱唇|玉手|纤手|红唇|美眸|杏眼|青丝|云鬓|霓裳|裙裾|凤冠|霞帔|嫁衣|嫁妆|身孕|怀胎|福身|万福)");
    private static final Pattern ROLE_MALE_CTX = Pattern.compile(
            "(?:他|公子|少爷|男子|男人|汉子|大汉|壮汉|老汉|老翁|老头|老者|书生|英俊|俊朗|虎背熊腰|胡须|胡子|长须|短须|胡茬|胡渣|络腮胡|山羊胡|浓眉|剑眉|喉结|虎躯|健硕|魁梧|雄浑|太监|公公|娶妻|纳妾)");
    private static final Pattern ROLE_FEMALE_NAME_CHARS = Pattern.compile("[婉娥婷娟霞琳薇颖倩黛珊娜娇媛嫣妍菲菁蕊婵雯瑶瑾璇璐莉萍蕾芳莹芸茜芙蓉莲翠凤凰燕莺鹂]");
    private static final Pattern ROLE_MALE_NAME_CHARS = Pattern.compile("[刚强勇毅伟雄杰磊军威猛虎彪豹龙鹏峰岳铭凯涛振霆钧]");

    /**
     * 计算角色性别证据累计分：正值偏男，负值偏女。
     * 强性别称谓记 ±10；同句双向窗口每命中一次代词或外貌线索记 ±2。
     */
    static int inferRoleGenderScore(String sample, String name) {
        if (name == null || name.isEmpty()) return 0;
        if (ROLE_FEMALE_TITLE.matcher(name).find()) return -10;
        if (ROLE_MALE_TITLE.matcher(name).find()) return 10;
        if (sample == null || sample.isEmpty()) return 0;
        int score = 0;
        int idx = 0;
        while ((idx = sample.indexOf(name, idx)) >= 0) {
            String win = extractBoundedClauseWindow(sample, idx, name.length(), 16, 32);
            win = win.replace("其他", "").replace("其它", "")
                    .replace("他们", "").replace("她们", "").replace("它们", "")
                    .replace("他人", "").replace("他日", "").replace("他乡", "")
                    .replace("他处", "").replace("无他", "");
            if (ROLE_FEMALE_CTX.matcher(win).find()) score -= 2;
            if (ROLE_MALE_CTX.matcher(win).find()) score += 2;
            idx += name.length();
        }
        return score;
    }

    static String getPoolVoiceGender(List<PoolVoice> pool, String voiceId) {
        if (pool == null || voiceId == null || voiceId.isEmpty()) return "unknown";
        for (PoolVoice pv : pool) {
            if (pv != null && voiceId.equals(pv.id)) {
                return pv.gender != null ? pv.gender : "unknown";
            }
        }
        return "unknown";
    }

    static String getPoolVoiceGender(Context ctx, String voiceId) {
        if (ctx == null || voiceId == null || voiceId.isEmpty()) return "unknown";
        long now = System.currentTimeMillis();
        List<PoolVoice> pool = sCachedPool;
        if (pool == null || (now - sCachedPoolMs) > 5000L) {
            pool = loadPoolVoices(ctx);
            sCachedPool = pool;
            sCachedPoolMs = now;
        }
        return getPoolVoiceGender(pool, voiceId);
    }

    /** 自称体系：古言/仙侠里"本座/老夫/妾身"比"他/她"更能定性别。 */
    private static final java.util.regex.Pattern SELF_FEMALE_CTX =
            java.util.regex.Pattern.compile("(?:本宫|妾身|小女子|奴家|哀家|老身|奴婢|臣妾)");
    private static final java.util.regex.Pattern SELF_MALE_CTX =
            java.util.regex.Pattern.compile("(?:本座|老夫|本王|本侯|本官|朕|寡人|洒家|贫道|贫僧|在下|区区在下)");

    /** 统计"名字 → 引号台词"里的自称性别线索，返回 {女分, 男分}。 */
    private static int[] scoreSelfReferenceBySpeaker(String text, String name) {
        int[] out = new int[]{0, 0};
        if (text == null || name == null || name.isEmpty()) return out;
        int from = 0;
        while (true) {
            int open = text.indexOf('“', from);
            int open2 = text.indexOf('「', from);
            if (open < 0 || (open2 >= 0 && open2 < open)) open = open2;
            if (open < 0) break;
            char closeCh = text.charAt(open) == '「' ? '」' : '”';
            int close = text.indexOf(closeCh, open + 1);
            if (close < 0) close = Math.min(text.length(), open + 160);
            String line = text.substring(open + 1, close);
            boolean fem = SELF_FEMALE_CTX.matcher(line).find();
            boolean male = SELF_MALE_CTX.matcher(line).find();
            if (fem || male) {
                int back = Math.max(0, open - 16);
                String lead = text.substring(back, open);
                int at = lead.lastIndexOf(name);
                if (at >= 0) {
                    // "向/对/冲/朝/给 X 行礼道：" 里的 X 是受话人，不是说话人
                    int k = at - 1;
                    while (k >= 0 && Character.isWhitespace(lead.charAt(k))) k--;
                    boolean object = k >= 0 && "向对冲着给朝和与跟同".indexOf(lead.charAt(k)) >= 0;
                    if (!object) {
                        if (fem) out[0] += 3;
                        if (male) out[1] += 3;
                    }
                }
            }
            from = close + 1;
        }
        return out;
    }

    static String inferRoleGenderFromContext(String sample, String name) {
        if (name == null || name.isEmpty()) return "unknown";
        if (sample == null) sample = "";
        if (ROLE_FEMALE_TITLE.matcher(name).find()) return "female";
        if (ROLE_MALE_TITLE.matcher(name).find()) return "male";

        int femScore = 0, maleScore = 0;
        int idx = 0;
        while ((idx = sample.indexOf(name, idx)) >= 0) {
            // 同句内前后双向窗口，过滤“其他/他们/他日/无他”等非人称干扰
            String win = extractBoundedClauseWindow(sample, idx, name.length(), 16, 32);
            win = win.replace("其他", "").replace("其它", "")
                    .replace("他们", "").replace("她们", "").replace("它们", "")
                    .replace("他人", "").replace("他日", "").replace("他乡", "")
                    .replace("他处", "").replace("无他", "");
            if (ROLE_FEMALE_CTX.matcher(win).find()) femScore += 2;
            if (ROLE_MALE_CTX.matcher(win).find()) maleScore += 2;
            // 自称不在窗口里散着算，下面统一按"这几句台词是谁说的"来认领
            idx += name.length();
        }
        // 自称只认"本人开口说的那句"：找引号台词，再回看引号前 16 字里的说话人，
        // 避免"李丽质向秦寿行礼道：妾身…"把女性分算到秦寿头上，也避免"纳了一房小妾"这种旁白误伤
        int[] selfScore = scoreSelfReferenceBySpeaker(sample, name);
        femScore += selfScore[0];
        maleScore += selfScore[1];

        if (femScore > maleScore) return "female";
        if (maleScore > femScore) return "male";

        String nativeG = DialogueContextTracker.inferGenderByNativeRegex(name);
        if (!"unknown".equals(nativeG)) return nativeG;

        if (ROLE_FEMALE_NAME_CHARS.matcher(name).find() && !ROLE_MALE_NAME_CHARS.matcher(name).find()) return "female";
        if (ROLE_MALE_NAME_CHARS.matcher(name).find() && !ROLE_FEMALE_NAME_CHARS.matcher(name).find()) return "male";
        if (ROLE_USUALLY_MALE_TITLE.matcher(name).find()) return "male";
        return "unknown";
    }

    private static boolean isChildAgeGroup(String ageGroup) {
        return "女童".equals(ageGroup) || "男童".equals(ageGroup) || "儿童".equals(ageGroup) || "童声".equals(ageGroup);
    }

    /** fix76：除分组标签外，按音色名兜底隔离儿童音色，防止错标为 teen 的女童/男童混入成人池。 */
    private static boolean isChildPoolVoice(PoolVoice pv) {
        if (pv == null) return false;
        if (isChildAgeGroup(pv.ageGroup)) return true;
        String n = pv.name != null ? pv.name : "";
        return n.contains("女童") || n.contains("男童") || n.contains("小男孩")
                || n.contains("小女孩") || n.contains("萌宝") || n.contains("童声") || n.contains("儿童");
    }

    public static String normalizeAgeBucket(String rawAge) {
        if (rawAge == null) return "young";
        String a = rawAge.trim().toLowerCase(java.util.Locale.ROOT);
        if ("child".equals(a) || "kid".equals(a) || "儿童".equals(a) || "幼童".equals(a) || "男童".equals(a) || "女童".equals(a) || "小孩".equals(a)) return "child";
        if ("teen".equals(a) || "少年".equals(a) || "少女".equals(a) || "男性少年".equals(a) || "女性少年".equals(a)) return "teen";
        if ("middle".equals(a) || "中年".equals(a) || "男性中年".equals(a) || "女性中年".equals(a)) return "middle";
        if ("elder".equals(a) || "old".equals(a) || "senior".equals(a) || "老年".equals(a) || "老人".equals(a) || "男性老年".equals(a) || "女性老年".equals(a)) return "elder";
        if ("young".equals(a) || "青年".equals(a)) return "young";
        return "young";
    }

    /**
     * fix126：用全文里角色名/别名附近窗口补判性别。锚点归属/只取 24 字样句时常常看不到「他/她」，
     * 只靠一句台词就会把男主判成未知，随后在男女混合池里被随机分成女声。
     */
    public static String inferRoleGenderFromText(String sourceText, String name, java.util.List<String> aliases) {
        if (isEmptyStr(name) || isEmptyStr(sourceText)) return "unknown";
        StringBuilder sample = new StringBuilder();
        java.util.List<String> keys = new java.util.ArrayList<>();
        keys.add(name);
        if (aliases != null) {
            for (String a : aliases) {
                if (!isEmptyStr(a) && !keys.contains(a)) keys.add(a);
            }
        }
        for (String key : keys) {
            int pos = 0, hits = 0;
            while (pos < sourceText.length() && hits < 24 && sample.length() < 8000) {
                int idx = sourceText.indexOf(key, pos);
                if (idx < 0) break;
                int st = Math.max(0, idx - 60);
                int en = Math.min(sourceText.length(), idx + key.length() + 100);
                sample.append(sourceText, st, en).append('\n');
                pos = idx + key.length();
                hits++;
            }
        }
        if (sample.length() == 0) return "unknown";
        return inferRoleGenderFromContext(sample.toString(), name);
    }

    public static String inferRoleAgeFromContext(String sample, String name) {
        if (name == null || name.isEmpty()) return "young";
        if (AGE_NAME_CHILD.matcher(name).matches()) return "child";
        if (AGE_NAME_YOUNG.matcher(name).matches()) return "young";
        if (AGE_NAME_ELDER.matcher(name).matches()
                || (name.length() == 2 && name.endsWith("老"))
                || name.endsWith("婆婆")) return "elder";
        if (AGE_NAME_MIDDLE.matcher(name).matches()) return "middle";
        if (AGE_NAME_TEEN.matcher(name).matches()) return "teen";

        if (sample == null || sample.isEmpty()) return "young";
        int childScore = 0, teenScore = 0, youngScore = 0, middleScore = 0, elderScore = 0;
        int idx = 0;
        while ((idx = sample.indexOf(name, idx)) >= 0) {
            // 同句紧邻窗口（前10字~后16字，遇句号/换行截断），防止“老臣参见李明”等邻句主语串扰
            String win = extractBoundedClauseWindow(sample, idx, name.length(), 10, 16)
                    .replace("老谋深算", "")
                    .replace("老成持重", "")
                    .replace("老练", "");
            if (AGE_TEXT_CHILD.matcher(win).matches()) childScore += 2;
            if (AGE_TEXT_TEEN.matcher(win).matches()) teenScore += 2;
            // 仅当衰老特征直接紧邻该人名且同一短句内无“参见/拜见/扶着/搀着”等他指动词时计分
            boolean otherSubjectVerb = win.contains("参见") || win.contains("拜见") || win.contains("扶着") || win.contains("搀着");
            if (!otherSubjectVerb && AGE_TEXT_ELDER.matcher(win).matches()) elderScore += 2;
            if (AGE_TEXT_MIDDLE.matcher(win).matches()) middleScore += 2;
            if (AGE_TEXT_YOUNG.matcher(win).matches()) youngScore += 2;
            idx += name.length();
        }
        // 宁可偏年轻勿错配成老人：仅靠语境判 elder 需至少命中 2 处证据（elderScore >= 4）或明显占优
        if (elderScore >= 4 && elderScore > youngScore && elderScore >= middleScore) return "elder";
        if (childScore >= 2 && childScore > youngScore && childScore > teenScore) return "child";
        if (teenScore >= 2 && teenScore > youngScore && teenScore >= middleScore) return "teen";
        if (middleScore >= 2 && middleScore > youngScore) return "middle";
        return "young";
    }

    /**
     * 已知人物性别时优先匹配同类音色；人物性别未知时不对音色性别作虚构约束，
     * 在全部可用的非旁白音色中按年龄、网络偏好和使用次数选择。
     */
    private static List<PoolVoice> filterStrictSameGender(List<PoolVoice> candidates, String requiredGender) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        if (requiredGender == null || requiredGender.isEmpty()
                || "unknown".equalsIgnoreCase(requiredGender)) {
            return candidates;
        }
        List<PoolVoice> match = new ArrayList<>();
        for (PoolVoice pv : candidates) {
            if (requiredGender.equalsIgnoreCase(pv.gender)) match.add(pv);
        }
        if (!match.isEmpty()) return match;
        List<PoolVoice> neutral = new ArrayList<>();
        for (PoolVoice pv : candidates) {
            if (pv.gender == null || pv.gender.isEmpty() || "unknown".equalsIgnoreCase(pv.gender)) neutral.add(pv);
        }
        return neutral;
    }

    private static List<PoolVoice> filterByAgeKeyword(List<PoolVoice> candidates, String keyword) {
        List<PoolVoice> out = new ArrayList<>();
        for (PoolVoice pv : candidates) {
            if (pv.ageGroup != null && pv.ageGroup.contains(keyword)) out.add(pv);
        }
        return out;
    }

    static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, Map<String, Integer> usageCount) {
        return pickBalancedVoice(pool, requiredGender, "young", usageCount);
    }

    static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, String requiredAge, Map<String, Integer> usageCount) {
        return pickBalancedVoice(pool, requiredGender, requiredAge, usageCount, 0, false);
    }

    static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, String requiredAge,
                                       Map<String, Integer> usageCount, int strategy, boolean preferProtagonist) {
        return pickBalancedVoice(pool, requiredGender, requiredAge, usageCount, strategy, preferProtagonist, "");
    }

    static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, String requiredAge,
                                       Map<String, Integer> usageCount, int strategy, boolean preferProtagonist,
                                       String requiredTraits) {
        if (pool == null || pool.isEmpty()) return null;
        // 1. 永远先排除旁白；已知人物性别才优先匹配同性别，未知人物不限制音色性别
        List<PoolVoice> nonNar = new ArrayList<>();
        for (PoolVoice pv : pool) {
            if (pv != null && !pv.isNarration) nonNar.add(pv);
        }
        List<PoolVoice> sameGender = filterStrictSameGender(nonNar, requiredGender);
        if (sameGender.isEmpty()) return null;
        // 没有同性别可用时，允许用「性别未知」的兜底，但名字里写明是异性的（如「女声-甜妹」）一律排除
        if ("male".equalsIgnoreCase(requiredGender) || "female".equalsIgnoreCase(requiredGender)) {
            boolean anyKnown = false;
            for (PoolVoice pv : sameGender) {
                if (pv != null && requiredGender.equalsIgnoreCase(pv.gender)) { anyKnown = true; break; }
            }
            if (!anyKnown) {
                List<PoolVoice> safe = new ArrayList<>();
                for (PoolVoice pv : sameGender) {
                    if (pv == null) continue;
                    VoiceAgeGender.Info vg = VoiceAgeGender.resolve(pv.name, pv.id, pv.group, pv.gender);
                    if (vg.hasGender() && !requiredGender.equalsIgnoreCase(vg.gender)) continue;
                    safe.add(pv);
                }
                if (safe.isEmpty()) return null;
                sameGender = safe;
            }
        }

        // 2. 在同性别内优先按主角槽/配角槽分流（绝不因此切异性）
        List<PoolVoice> preferred = new ArrayList<>();
        for (PoolVoice pv : sameGender) {
            if (preferProtagonist ? pv.isProtagonist : !pv.isProtagonist) preferred.add(pv);
        }
        List<PoolVoice> base = preferred.isEmpty() ? sameGender : preferred;
        boolean ageUnknown = isEmptyStr(requiredAge);
        String ageBucket = ageUnknown ? "" : normalizeAgeBucket(requiredAge);

        // 3. 在同性别内做儿童/成人隔离与年龄匹配；未知年龄保留全成人池打散，不强退回 young
        List<PoolVoice> searchPool;
        if ("child".equals(ageBucket)) {
            List<PoolVoice> childPool = new ArrayList<>();
            for (PoolVoice pv : base) {
                if (isChildPoolVoice(pv)) childPool.add(pv);
            }
            searchPool = childPool.isEmpty() ? base : childPool;
        } else {
            List<PoolVoice> adultBase = new ArrayList<>();
            for (PoolVoice pv : base) {
                if (!isChildPoolVoice(pv)) adultBase.add(pv);
            }
            searchPool = adultBase.isEmpty() ? base : adultBase;
        }

        List<PoolVoice> finalMatch;
        boolean matchedProtagonistSlot = preferProtagonist && !preferred.isEmpty();
        if (matchedProtagonistSlot) {
            // fix91：明确命中了声音池里的主角分组（如「女性主角」「男性主角」）时，
            // 直接保留该主角槽候选，不再因为分组名里不含「青年」字样而被 filterByAgeKeyword 误杀掉。
            // fix97：但角色**显式写了年龄**时（中年男主、老年主角、少年主角），必须先在槽内按年龄筛一遍，
            // 否则会无视导入表的 age，把 40 岁的男主塞回青年主角声。
            List<PoolVoice> slot = new ArrayList<>(searchPool);
            if (!ageUnknown && !"child".equals(ageBucket)) {
                List<PoolVoice> ageOk = new ArrayList<>();
                String kw = ageKeywordOf(ageBucket);
                if (!kw.isEmpty()) ageOk.addAll(filterByAgeKeyword(slot, kw));
                if (ageOk.isEmpty()) {
                    // 槽内没有精确档时只放宽到相邻档（少年↔青年、青年↔中年、中年↔老年）
                    int targetAge = VoiceAgeGender.fromBucket(ageBucket);
                    for (PoolVoice pv : slot) {
                        if (pv == null) continue;
                        int pvAge = resolvePoolVoiceAge(pv);
                        if (pvAge >= 0 && !VoiceAgeGender.tooFar(targetAge, pvAge)) ageOk.add(pv);
                    }
                }
                if (!ageOk.isEmpty()) slot = ageOk;
            } else if (ageUnknown) {
                // fix99：与非主角未知年龄口径对齐，槽内同时有非老年与老年主角声时，先排除老年主角声
                List<PoolVoice> nonElder = new ArrayList<>();
                for (PoolVoice pv : slot) {
                    if (pv == null) continue;
                    if (resolvePoolVoiceAge(pv) != VoiceAgeGender.AGE_ELDER) nonElder.add(pv);
                }
                if (!nonElder.isEmpty()) slot = nonElder;
            }
            finalMatch = slot;
        } else if (ageUnknown) {
            // fix85：未知年龄不再把老年音色混进同一池里硬轮转。
            // 外部人物表普遍没写年龄（本书 144 个角色只有 1 条写了岁数），
            // 纯按次数打散会把这些角色（含 28 岁的少妇、主要角色）分到老年声上；
            // 而老年音色在人物表里有「老/翁/姥/奶/婆」等线索时才会被显式点名。
            // 因此未知年龄只在非老年候选里打散，老年候选仅在「同性别池除老年外空无一物」时兜底。
            List<PoolVoice> nonElder = new ArrayList<>();
            for (PoolVoice pv : searchPool) {
                if (pv == null) continue;
                int pvAge = VoiceAgeGender.resolve(pv.name, pv.id, pv.group, pv.gender).age;
                if (pvAge != VoiceAgeGender.AGE_ELDER) nonElder.add(pv);
            }
            finalMatch = nonElder.isEmpty() ? new ArrayList<>(searchPool) : nonElder;
        } else {
            List<PoolVoice> ageMatched = Collections.emptyList();
            if ("elder".equals(ageBucket)) {
                ageMatched = filterByAgeKeyword(searchPool, "老年");
                if (ageMatched.isEmpty()) ageMatched = filterByAgeKeyword(searchPool, "中年");
            } else if ("middle".equals(ageBucket)) {
                ageMatched = filterByAgeKeyword(searchPool, "中年");
            } else if ("teen".equals(ageBucket)) {
                ageMatched = filterByAgeKeyword(searchPool, "少年");
                if (ageMatched.isEmpty()) ageMatched = filterByAgeKeyword(searchPool, "青年");
            } else if ("young".equals(ageBucket)) {
                ageMatched = filterByAgeKeyword(searchPool, "青年");
            }

            finalMatch = ageMatched;
            if (finalMatch.isEmpty()) {
                // 年龄没命中时只允许相邻档兜底（少年↔青年、青年↔中年、中年↔老年）；
                // 隔档以上（少年→老年、童声→青年）宁可留空，也不给听感添堵。
                int targetAge = VoiceAgeGender.fromBucket(ageBucket);
                finalMatch = new ArrayList<>();
                for (PoolVoice pv : searchPool) {
                    int pvAge = VoiceAgeGender.resolve(pv.name, pv.id, pv.group, pv.gender).age;
                    if (!VoiceAgeGender.tooFar(targetAge, pvAge)) finalMatch.add(pv);
                }
                if (finalMatch.isEmpty()) return null;
            }
        }
        // fix77：默认非方言场景下优先排除名字带方言/地域口音的音色（除非候选只剩方言），
        // 避免普通角色（如「斐玉」）在 minCnt 分桶里被方言音色抢走。
        String reqTraits = requiredTraits == null ? "" : requiredTraits;
        boolean wantsDialect = reqTraits.contains("粤") || reqTraits.contains("台湾")
                || reqTraits.contains("方言") || reqTraits.contains("港台") || reqTraits.contains("口音");
        if (!wantsDialect && !finalMatch.isEmpty()) {
            List<PoolVoice> mandarinOnly = new ArrayList<>();
            for (PoolVoice pv : finalMatch) {
                if (pv != null && !isDialectVoiceName(pv.name)) mandarinOnly.add(pv);
            }
            if (!mandarinOnly.isEmpty()) finalMatch = mandarinOnly;
        }
        // fix62：恢复「离线优先/在线优先」硬语义（与 CloudTtsCoreTest 一致）；
        // minCnt 分桶在筛选后的网络池内均匀打散，strategy==0（混合）则跨全池打散。
        if (strategy == 1 || strategy == 2) {
            boolean wantOnline = strategy == 2;
            List<PoolVoice> preferredNetwork = new ArrayList<>();
            for (PoolVoice pv : finalMatch) {
                if (pv.isOnline == wantOnline) preferredNetwork.add(pv);
            }
            if (!preferredNetwork.isEmpty()) finalMatch = preferredNetwork;
        }
        // fix60：核心防撞音——先按最小使用次数 minCnt 分桶，只在最少使用的候选中
        // 再用声学质量、置信度、标签、方言避让、F0 撞车与起伏度挑最好的一条。
        int minCnt = Integer.MAX_VALUE;
        for (PoolVoice pv : finalMatch) {
            int c = usageCount.getOrDefault(pv.id, 0);
            if (c < minCnt) minCnt = c;
        }
        List<PoolVoice> leastUsed = new ArrayList<>();
        for (PoolVoice pv : finalMatch) {
            if (usageCount.getOrDefault(pv.id, 0) == minCnt) leastUsed.add(pv);
        }
        if (!leastUsed.isEmpty()) finalMatch = leastUsed;
        Map<String, Integer> familyUse = new HashMap<>();
        for (Map.Entry<String, Integer> ue : usageCount.entrySet()) {
            String fg = CustomVoiceDictStore.getBaseGroupCached(ue.getKey());
            if (!isEmptyStr(fg)) {
                familyUse.put(fg, familyUse.getOrDefault(fg, 0) + ue.getValue());
            }
        }
        PoolVoice best = finalMatch.get(0);
        int bestCnt = usageCount.getOrDefault(best.id, 0);
        int bestTagScore = VoiceTimbreAnalyzer.computeTagMatchScore(best.tags, requiredTraits);
        String bestFam = CustomVoiceDictStore.getBaseGroupCached(best.id);
        int bestFamPen = isEmptyStr(bestFam) ? 0 : familyUse.getOrDefault(bestFam, 0) * 2;
        List<Float> usedF0s = new ArrayList<>();
        String targetGender = best.gender;
        for (Map.Entry<String, Integer> ue : usageCount.entrySet()) {
            if (ue.getValue() == null || ue.getValue() <= 0) continue;
            CustomVoiceDictStore.Entry usedEntry = CustomVoiceDictStore.lookupCached(ue.getKey(), "");
            if (usedEntry != null && usedEntry.f0Med > 0f
                    && (isEmptyStr(targetGender) || "unknown".equals(targetGender) || targetGender.equals(usedEntry.gender))) {
                usedF0s.add(usedEntry.f0Med);
            }
        }
        double bestAcousticPen = acousticPenalty(best, requiredTraits, ageBucket, preferProtagonist, usedF0s);
        for (PoolVoice pv : finalMatch) {
            int cnt = usageCount.getOrDefault(pv.id, 0);
            int tagScore = VoiceTimbreAnalyzer.computeTagMatchScore(pv.tags, requiredTraits);
            String curFam = CustomVoiceDictStore.getBaseGroupCached(pv.id);
            int curFamPen = isEmptyStr(curFam) ? 0 : familyUse.getOrDefault(curFam, 0) * 2;
            double curAcousticPen = acousticPenalty(pv, requiredTraits, ageBucket, preferProtagonist, usedF0s);
            // 软标签加分（-2/命中）+ 同源音色组软避让（+2/已用次）
            // fix56：叠加速度/质量/置信度/场景的声学软评分（缺省声学字段时为 0，保持旧行为）
            double effCur = cnt - tagScore * 2 + curFamPen + curAcousticPen;
            double effBest = bestCnt - bestTagScore * 2 + bestFamPen + bestAcousticPen;
            if (effCur < effBest - 1e-9) {
                best = pv;
                bestCnt = cnt;
                bestTagScore = tagScore;
                bestFamPen = curFamPen;
                bestAcousticPen = curAcousticPen;
            } else if (Math.abs(effCur - effBest) <= 1e-9 && cnt < bestCnt) {
                best = pv;
                bestCnt = cnt;
                bestTagScore = tagScore;
                bestFamPen = curFamPen;
                bestAcousticPen = curAcousticPen;
            } else if (Math.abs(effCur - effBest) <= 1e-9 && strategy != 0) {
                boolean wantOnline = (strategy == 2);
                if (pv.isOnline == wantOnline && best.isOnline != wantOnline) {
                    best = pv;
                    bestCnt = cnt;
                    bestTagScore = tagScore;
                    bestFamPen = curFamPen;
                    bestAcousticPen = curAcousticPen;
                }
            }
        }
        return best;
    }

    /** fix99：读取池音色年龄（优先 ageGroup / group 标签，缺失再走 VoiceAgeGender.resolve）。 */
    private static int resolvePoolVoiceAge(PoolVoice pv) {
        if (pv == null) return VoiceAgeGender.AGE_UNKNOWN;
        int fromAgeGroup = VoiceAgeGender.ageFromLabel(pv.ageGroup);
        if (fromAgeGroup >= 0) return fromAgeGroup;
        int fromGroup = VoiceAgeGender.ageFromLabel(pv.group);
        if (fromGroup >= 0) return fromGroup;
        return VoiceAgeGender.resolve(pv.name, pv.id, pv.group, pv.gender).age;
    }

    /** fix97：年龄档 → 池内关键词（与 filterByAgeKeyword 同一套词）。 */
    private static String ageKeywordOf(String ageBucket) {
        if ("elder".equals(ageBucket)) return "老年";
        if ("middle".equals(ageBucket)) return "中年";
        if ("teen".equals(ageBucket)) return "少年";
        if ("young".equals(ageBucket)) return "青年";
        return "";
    }

    /**
     * fix56：vcge 声学软评分（越小越好，0 = 无信息/完全中性）。
     * 只做软偏好，不做硬过滤：低质量/低置信度音色仍可兜底，但同性别同年龄同使用次数时排在后面。
     */
    static double acousticPenalty(PoolVoice pv, String requiredTraits, String ageBucket,
                                  boolean preferProtagonist) {
        return acousticPenalty(pv, requiredTraits, ageBucket, preferProtagonist, null);
    }

    /** fix59：叠加方言软避让（locale）、起伏度适配（expressiveness）与同性别 F0 撞车避让。 */
    static double acousticPenalty(PoolVoice pv, String requiredTraits, String ageBucket,
                                  boolean preferProtagonist, List<Float> usedF0s) {
        if (pv == null) return 0.0;
        double penalty = acousticPenaltyFields(pv.quality, pv.confidence, pv.scenes, pv.rateCps,
                pv.hnr, pv.jitter, pv.shimmer, requiredTraits, ageBucket, preferProtagonist);
        penalty += acousticPenaltyExtras(pv.locale, pv.expressiveness, pv.f0Med,
                requiredTraits, ageBucket, usedF0s);
        // fix73：补全“名字带方言但 locale=zh-CN”的软避让（如 男青年-方言-重庆小伙 / 女青年-方言-美丫），
        // 避免普通话角色被方言音色抢走。
        if (!isEmptyStr(pv.name) && isDialectVoiceName(pv.name)) {
            String traits = requiredTraits == null ? "" : requiredTraits;
            boolean wantDialect = traits.contains("粤") || traits.contains("台湾")
                    || traits.contains("方言") || traits.contains("港台") || traits.contains("口音");
            if (!wantDialect) {
                penalty += 2.5;
            }
        }
        return penalty;
    }

    /** fix73：识别名字中明确标注方言/地域口音的音色（即便 locale 仍是 zh-CN）。 */
    static boolean isDialectVoiceName(String name) {
        if (name == null || name.isEmpty()) return false;
        return name.contains("方言") || name.contains("重庆") || name.contains("四川")
                || name.contains("东北") || name.contains("粤语") || name.contains("广西")
                || name.contains("陕") || name.contains("河南") || name.contains("湖南")
                || name.contains("湖北") || name.contains("山东") || name.contains("台湾");
    }

    /** fix60：供 PoolVoice 与 RoleTemplateHelper 共用的方言/起伏度/F0 撞车软惩罚。 */
    static double acousticPenaltyExtras(String locale, float expressiveness, float f0Med,
                                        String requiredTraits, String ageBucket, List<Float> usedF0s) {
        double penalty = 0.0;
        String traits = requiredTraits == null ? "" : requiredTraits;
        String ab = isEmptyStr(ageBucket) ? "" : normalizeAgeBucket(ageBucket);
        // 1) locale 方言软避让：非普通话（zh-HK/zh-TW）且未要求方言时，加 +2.5 软惩罚
        if (!isEmptyStr(locale) && !"zh-CN".equalsIgnoreCase(locale)) {
            boolean wantDialect = traits.contains("粤") || traits.contains("台湾")
                    || traits.contains("方言") || traits.contains("港台") || traits.contains("口音");
            if (!wantDialect) {
                penalty += 2.5;
            }
        }
        // 2) expressiveness（起伏度）软适配：旁白/沉稳/老年偏好平稳，活泼/轻快/少年偏好起伏
        if (expressiveness >= 0f) {
            boolean preferCalm = traits.contains("沉稳") || traits.contains("旁白")
                    || traits.contains("叙述") || traits.contains("低沉") || "elder".equals(ab);
            boolean preferLively = traits.contains("活泼") || traits.contains("轻快")
                    || traits.contains("激情") || "teen".equals(ab) || "child".equals(ab);
            if (preferCalm && !preferLively && expressiveness > 58f) {
                penalty += Math.min((expressiveness - 58.0) * 0.05, 1.5);
            } else if (preferLively && !preferCalm && expressiveness < 32f) {
                penalty += Math.min((32.0 - expressiveness) * 0.05, 1.5);
            }
        }
        // 3) 同性别 F0 撞车软避让：与已分配音色基频过于接近时拉开间距（上限 +3.2）
        if (f0Med > 0f && usedF0s != null && !usedF0s.isEmpty()) {
            double f0Pen = 0.0;
            for (Float uf : usedF0s) {
                if (uf == null || uf <= 0f) continue;
                double semitones = Math.abs(12.0 * Math.log(f0Med / uf) / Math.log(2.0));
                if (semitones < 1.5) f0Pen += 1.6;
                else if (semitones < 2.8) f0Pen += 0.7;
            }
            penalty += Math.min(f0Pen, 3.2);
        }
        return penalty;
    }

    /** fix56：供 PoolVoice 与角色模板 SpeakerInfo 共用的声学软评分实现。 */
    static double acousticPenaltyFields(float quality, float confidence, String scenes, float rateCps,
                                        float hnr, float jitter, float shimmer,
                                        String requiredTraits, String ageBucket, boolean preferProtagonist) {
        double penalty = 0.0;
        if (quality >= 0f) {
            double q = Math.max(0.0, Math.min(100.0, quality));
            penalty += (100.0 - q) * 0.08;          // 质量 40 → +4.8；85 → +1.2
        } else {
            penalty += 1.5;                         // 无实测数据：中性略保守，避免旧条目压过实测高质音色
        }
        if (confidence >= 0f && confidence <= 1f) {
            double confWeight = preferProtagonist ? 4.8 : 4.0;
            penalty += (1.0 - confidence) * confWeight; // 0.35 → +2.6；0.90 → +0.4
        } else {
            penalty += 0.5;
        }
        double noise = 0.0;
        if (hnr >= 0f && hnr < 12.5) noise += (12.5 - hnr) * 0.20;
        if (jitter >= 0f && jitter > 2.2) noise += (jitter - 2.2) * 0.60;
        if (shimmer >= 0f && shimmer > 8.0) noise += (shimmer - 8.0) * 0.15;
        penalty += Math.min(noise, 4.0);
        String sceneStr = scenes == null ? "" : scenes;
        String ab = isEmptyStr(ageBucket) ? "" : normalizeAgeBucket(ageBucket);
        if (rateCps > 0f && !ab.isEmpty()) {
            double center = 7.8;
            if ("child".equals(ab)) center = 6.8;
            else if ("teen".equals(ab)) center = 7.6;
            else if ("young".equals(ab)) center = 8.0;
            else if ("middle".equals(ab)) center = 7.7;
            else if ("elder".equals(ab)) center = 6.8;
            double diff = Math.abs(rateCps - center);
            if (diff > 1.2) penalty += Math.min((diff - 1.2) * 0.35, 2.0);
        }
        if (!isEmptyStr(sceneStr)) {
            double bonus = 0.0;
            if (!isEmptyStr(requiredTraits)) {
                StringBuilder direct = new StringBuilder(" ").append(sceneStr).append(" ");
                for (String raw : requiredTraits.split("[,，/、;；\\s]+")) {
                    String trait = raw == null ? "" : raw.trim();
                    if (trait.isEmpty()) continue;
                    if (direct.indexOf(trait) >= 0) bonus += 1.2;
                    for (String kw : sceneKeywordsForTrait(trait)) {
                        if (sceneHas(sceneStr, kw)) bonus += 1.0;
                    }
                }
            }
            if ("child".equals(ab) || "teen".equals(ab)) {
                if (sceneHas(sceneStr, "儿童内容") || sceneHas(sceneStr, "动画")) bonus += 1.0;
            } else if ("elder".equals(ab)) {
                if (sceneHas(sceneStr, "长者角色") || sceneHas(sceneStr, "纪录片") || sceneHas(sceneStr, "故事")) bonus += 0.8;
            } else if ("young".equals(ab) || "middle".equals(ab)) {
                if (sceneHas(sceneStr, "旁白") || sceneHas(sceneStr, "新闻") || sceneHas(sceneStr, "知识讲解")) bonus += 0.3;
            }
            penalty -= Math.min(bonus, 4.0);
        }
        return penalty;
    }

    private static boolean sceneHas(String scenes, String target) {
        if (isEmptyStr(scenes) || isEmptyStr(target)) return false;
        for (String sc : scenes.split(",")) {
            if (target.equals(sc.trim())) return true;
        }
        return false;
    }

    private static String[] sceneKeywordsForTrait(String trait) {
        if ("活泼".equals(trait)) return new String[]{"活泼短句", "动画", "儿童内容", "短视频", "特效"};
        if ("清亮".equals(trait)) return new String[]{"动画", "儿童内容", "短视频", "少女"};
        if ("沙哑".equals(trait)) return new String[]{"故事", "纪录片", "沧桑旁白", "有声书"};
        if ("磁性".equals(trait)) return new String[]{"旁白", "广告", "宣传片", "新闻", "知识讲解"};
        if ("温柔".equals(trait)) return new String[]{"情感电台", "夜间节目", "电台", "故事"};
        if ("轻快".equals(trait)) return new String[]{"活泼短句", "动画", "儿童内容", "短视频", "广告"};
        if ("沉稳".equals(trait)) return new String[]{"旁白", "新闻", "知识讲解", "纪录片", "有声书", "沉稳叙述"};
        if ("威严".equals(trait)) return new String[]{"纪录片", "新闻", "宣传片", "长者角色"};
        if ("冷冽".equals(trait)) return new String[]{"新闻", "通知", "宣传片"};
        if ("低沉".equals(trait)) return new String[]{"旁白", "纪录片", "故事", "沉稳叙述"};
        return new String[0];
    }

    public static String resolveLockedRolePrefix(String gender) {
        if ("female".equalsIgnoreCase(gender)) return "女性配角";
        if ("male".equalsIgnoreCase(gender)) return "男性配角";
        return "配角";
    }

    static Pattern compileHostRoleRegex(String rawRegex) {
        if (rawRegex == null || rawRegex.trim().isEmpty()) return null;
        String cleaned = rawRegex.trim()
                .replaceAll("\\(\\?<!\\^\\(__ALLROLE__\\)(?:[^()]*|\\([^()]*\\))*\\)", "");
        try {
            return Pattern.compile(cleaned);
        } catch (Throwable ignored) {
            try {
                return Pattern.compile(rawRegex.trim());
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    static List<HostRoleRule> collectActiveHostRoleRules() {
        List<HostRoleRule> rules = new ArrayList<>();
        // fix117：优先读取自有 RoleRuleStore（HostBridge 首次会从 O6.d 迁移）；
        // 自有规则为空时才走下面的宿主兼容读取。
        try {
            List<org.nobody.multitts.cloud.core.RoleRuleStore.Rule> own = HostBridge.loadAllRoleRules();
            if (own != null && !own.isEmpty()) {
                for (org.nobody.multitts.cloud.core.RoleRuleStore.Rule r : own) {
                    if (r == null || !r.enabled) continue;
                    Pattern pat = compileHostRoleRegex(r.regex);
                    String voice = !isEmptyStr(r.speakerId) ? r.speakerId.trim() : "HOST_MANUAL";
                    if (!isEmptyStr(r.name) || pat != null) {
                        rules.add(new HostRoleRule(r.name != null ? r.name.trim() : "", voice, pat, r.isAbstract));
                    }
                }
                return rules;
            }
        } catch (Throwable ignored) {}
        try {
            Object roleListObj = Class.forName("O6.d").getField("k").get(null);
            if (!(roleListObj instanceof List<?>)) return rules;
            for (Object rc : (List<?>) roleListObj) {
                if (rc == null) continue;
                boolean active = readBooleanField(rc, "activate", true);
                if (!active) continue;
                boolean isAbs = readBooleanField(rc, "isAbstract", false);
                String rVoice = readFirstNonEmptyStringField(rc, "speakerId", "speakerName");
                String rName = readFirstNonEmptyStringField(rc, "name", "role", "person", "title", "rule");
                String rRegex = readFirstNonEmptyStringField(rc, "regex", "pattern");
                if (isEmptyStr(rRegex)) {
                    for (java.lang.reflect.Field f : rc.getClass().getDeclaredFields()) {
                        try {
                            if (f.getType() != String.class) continue;
                            f.setAccessible(true);
                            String val = (String) f.get(rc);
                            if (val == null) continue;
                            String t = val.trim();
                            if (t.length() > 6 && !t.equals(rVoice) && !t.equals(rName)
                                    && (t.contains("|") || t.contains("(") || t.contains("["))) {
                                rRegex = t;
                                break;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                Pattern pat = compileHostRoleRegex(rRegex);
                String voice = !isEmptyStr(rVoice) ? rVoice.trim() : "HOST_MANUAL";
                if (!isEmptyStr(rName) || pat != null) {
                    rules.add(new HostRoleRule(rName != null ? rName.trim() : "", voice, pat, isAbs));
                }

            }
        } catch (Throwable ignored) {}
        return rules;
    }

    private static Map<String, String> loadExistingRoles() {
        return loadExistingRoles(null);
    }

    private static Map<String, String> loadExistingRoles(Context ctx) {
        String activeBook = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
        return loadExistingRoles(ctx, activeBook);
    }

    private static Map<String, String> loadExistingRoles(Context ctx, String targetBook) {
        String activeBook = AudioPostProcessCallback.cleanBookName(targetBook);
        Map<String, String> map = new LinkedHashMap<>();
        Map<String, Boolean> isManual = new HashMap<>();
        List<String[]> autoEntries = new ArrayList<>();
        try {
            List<String[]> pairs = HostBridge.loadAllVoicePairs();
            if (pairs != null) {
                for (String[] pair : pairs) {
                    if (pair == null || pair.length < 2) continue;
                    String p = pair[0];
                    String v = pair[1];
                    if (!isEmptyStr(p) && !isEmptyStr(v)) {
                        String itemBook = AudioPostProcessCallback.extractBookNameFromPersonKey(p);
                        if (!itemBook.isEmpty() && !itemBook.equals(activeBook)) {
                            continue;
                        }
                        map.put(p, v);
                        int plus = p.indexOf('+');
                        boolean isAuto = isAutoGeneratedPersonKey(p);
                        String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                        if (!pure.isEmpty()) {
                            if (isAuto) {
                                autoEntries.add(new String[]{p, pure});
                            }
                            boolean hadManual = Boolean.TRUE.equals(isManual.get(pure));
                            if (!isAuto || !hadManual) {
                                map.put(pure, v);
                                if (!isAuto) isManual.put(pure, Boolean.TRUE);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 手动权重大于自动：同步读取宿主「角色管理」(O6.d.k) 中已配置的固定角色（含激活正则）
        List<HostRoleRule> hostRules = collectActiveHostRoleRules();
        for (HostRoleRule rule : hostRules) {
            if (!rule.isAbstract && !isEmptyStr(rule.name)) {
                String pure = rule.name;
                int plus = pure.indexOf('+');
                if (plus >= 0 && plus + 1 < pure.length()) pure = pure.substring(plus + 1).trim();
                if (!pure.isEmpty()) {
                    map.put(pure, rule.speakerId);
                    isManual.put(pure, Boolean.TRUE);
                }
            }
        }
        // 清理与手动条目或角色管理规则冲突的冗余自动条目
        for (String[] ae : autoEntries) {
            String rawKey = ae[0];
            String pure = ae[1];
            boolean coveredByManual = Boolean.TRUE.equals(isManual.get(pure));
            if (!coveredByManual) {
                for (HostRoleRule rule : hostRules) {
                    if (rule.matchesRoleName(pure)) {
                        coveredByManual = true;
                        break;
                    }
                }
            }
            if (coveredByManual) {
                map.remove(rawKey);
            }
        }
        return map;
    }

    private static boolean readBooleanField(Object obj, String name, boolean defaultVal) {
        if (obj == null || name == null) return defaultVal;
        try {
            java.lang.reflect.Field f = obj.getClass().getField(name);
            return f.getBoolean(obj);
        } catch (Throwable ignored) {
            return defaultVal;
        }
    }

    private static String readFirstNonEmptyStringField(Object obj, String... names) {
        if (obj == null || names == null) return null;
        Class<?> cls = obj.getClass();
        for (String fn : names) {
            try {
                Object val = cls.getField(fn).get(obj);
                if (val instanceof String && !((String) val).trim().isEmpty()) {
                    return (String) val;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }


    public static final class YamlVoiceItem {
        public String id = "";
        public String name = "";
        public String group = "";
        public boolean activate = false;
    }

    public static List<YamlVoiceItem> parseVoicePoolYaml(Context ctx) {
        List<YamlVoiceItem> out = new ArrayList<>();
        if (ctx == null) return out;
        File f = VoiceYaml.path(ctx, "voice_pool.yaml");   // fix50：宿主真实位置是 files/voice/
        if (!f.isFile() || f.length() <= 0) return out;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
            String curTopGroup = "";
            YamlVoiceItem cur = null;
            String line;
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                if (!line.startsWith(" ") && !line.startsWith("-") && trimmed.endsWith(":")) {
                    if (cur != null && cur.activate && !isEmptyStr(cur.id)) out.add(cur);
                    cur = null;
                    curTopGroup = trimmed.substring(0, trimmed.length() - 1).trim();
                    continue;
                }
                String kvLine = trimmed;
                if (trimmed.startsWith("- ")) {
                    if (cur != null && cur.activate && !isEmptyStr(cur.id)) out.add(cur);
                    cur = new YamlVoiceItem();
                    cur.group = curTopGroup;
                    kvLine = trimmed.substring(2).trim();
                }
                if (cur != null && !kvLine.isEmpty()) {
                    int colon = kvLine.indexOf(':');
                    if (colon > 0) {
                        String k = kvLine.substring(0, colon).trim();
                        String v = kvLine.substring(colon + 1).trim();
                        if ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\""))) {
                            if (v.length() >= 2) v = v.substring(1, v.length() - 1);
                        }
                        if ("activate".equals(k)) cur.activate = "true".equalsIgnoreCase(v);
                        else if ("group".equals(k) && !isEmptyStr(v)) cur.group = v;
                        else if ("name".equals(k)) cur.name = v;
                        else if ("value".equals(k) || "id".equals(k)) cur.id = v;
                    }
                }
            }
            if (cur != null && cur.activate && !isEmptyStr(cur.id)) out.add(cur);
        } catch (Throwable ignored) {}
        return out;
    }

    public static String inferAgeGroupLabel(String name, String rawGroup, String gender) {
        String s = ((rawGroup != null ? rawGroup : "") + " " + (name != null ? name : "")).trim();
        String sl = s.toLowerCase(java.util.Locale.ROOT);
        boolean fem = "female".equalsIgnoreCase(gender);
        boolean male = "male".equalsIgnoreCase(gender);
        // 名称里的强信号（「青年男海洋老师」「女老年-沉稳」「男童」）优先，其次查发音人名称库
        VoiceAgeGender.Info vg = VoiceAgeGender.resolve(name, "", rawGroup, gender);
        if (vg.hasAge()) {
            String effGender = vg.hasGender() ? vg.gender : gender;
            return VoiceAgeGender.bucketToLabel(vg.age, effGender);
        }
        if (s.contains("女童") || s.contains("小女孩") || s.contains("萝莉") || s.contains("萌娃女")
                || sl.contains("little-girl") || sl.contains("girl-") || sl.contains("girl68") || sl.contains("girl_")) {
            return "女童";
        }
        if (s.contains("男童") || s.contains("小男孩") || s.contains("正太") || s.contains("萌娃男")
                || sl.contains("little-boy") || sl.contains("boy-") || sl.contains("boy68") || sl.contains("boy_")) {
            return "男童";
        }
        if (s.contains("童声") || s.contains("童音") || s.contains("儿童") || s.contains("小孩")
                || s.contains("幼童") || s.contains("萌娃") || s.contains("宝宝")
                || sl.contains("child") || sl.contains("kid")) {
            return fem ? "女童" : (male ? "男童" : "通用");
        }
        if (s.contains("老年") || s.contains("老人") || s.contains("大爷") || s.contains("老太")
                || s.contains("老者") || s.contains("婆婆") || s.contains("爷爷") || s.contains("奶奶")
                || s.contains("外公") || s.contains("外婆") || sl.contains("elder") || sl.contains("senior")) {
            return fem ? "女性老年" : (male ? "男性老年" : "老年");
        }
        if (s.contains("中年") || s.contains("大叔") || s.contains("大妈") || s.contains("熟男")
                || s.contains("熟女") || s.contains("沉稳男") || s.contains("沉稳女")
                || sl.contains("middle")) {
            return fem ? "女性中年" : (male ? "男性中年" : "中年");
        }
        if (s.contains("少年") || s.contains("少女") || s.contains("学生") || s.contains("学弟")
                || s.contains("学妹") || s.contains("小伙") || sl.contains("teen") || sl.contains("youth")) {
            return fem ? "女性少年" : (male ? "男性少年" : "少年");
        }
        if (fem) return "女性青年";
        if (male) return "男性青年";
        return "通用";
    }

    public static void autoPersistTransientRoleAsync(Context ctx, final String roleName, final String voiceId) {
        // 已停用绕开 AI 的临时角色自动写库，避免杂词或别名污染 VoicePair 分配表。
    }

    private static final java.util.Set<String> IN_FLIGHT_DEAD_REBINDS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 当已有 VoicePair 绑定的音色已被删除时，后台自动松绑并重新绑定一个可用音色（保持原书目分组与尽可能保留原性别）。
     */
    public static void autoRebindDeadVoiceAsync(final Context ctx, final String roleName, final String deadVoice) {
        if (ctx == null || isEmptyStr(roleName) || isEmptyStr(deadVoice)) return;
        final String dedupKey = roleName + "\0" + deadVoice;
        if (!IN_FLIGHT_DEAD_REBINDS.add(dedupKey)) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        SynthesisLimiter.runCriticalBackground(() -> {
            try {
                // 以自有内核+宿主安全快照为准，避免只看 Q6.b 把云端/直连的正常音色误判成失效
                HostBridge.syncCoreFromHost(appCtx, true);
                if (HostBridge.isVoiceAvailable(appCtx, deadVoice)) {
                    return; // 音色仍可用（可能只是瞬态未加载）
                }
                String activeBook = AudioPostProcessCallback.getActiveBookName(appCtx);
                List<String[]> pairs = HostBridge.loadAllVoicePairs();
                if (pairs == null) return;

                List<String> staleKeys = new ArrayList<>();
                for (String[] pair : pairs) {
                    if (pair == null || pair.length < 2) continue;
                    String p = pair[0];
                    String v = pair[1];
                    if (isEmptyStr(p) || !deadVoice.equals(v)) continue;
                    String itemBook = AudioPostProcessCallback.extractBookNameFromPersonKey(p);
                    if (!isEmptyStr(activeBook) && !isEmptyStr(itemBook) && !activeBook.equals(itemBook)) {
                        continue;
                    }
                    int plus = p.lastIndexOf('+');
                    String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1) : p;
                    if (roleName.equals(p) || roleName.equals(pure)) {
                        staleKeys.add(p);
                    }
                }
                if (staleKeys.isEmpty()) return;

                String firstKey = staleKeys.get(0);
                String label = "";
                try { label = DialogueContextTracker.getRoleAbstractLabel(appCtx, firstKey); } catch (Throwable ignored) {}
                if (isEmptyStr(label)) {
                    try { label = DialogueContextTracker.getRoleAbstractLabel(appCtx, roleName); } catch (Throwable ignored) {}
                }
                String targetGender = genderFromRoleHint(label);
                if ("unknown".equals(targetGender)) {
                    int plusP = firstKey.lastIndexOf('+');
                    String pureHintKey = (plusP >= 0 && plusP + 1 < firstKey.length())
                            ? firstKey.substring(plusP + 1) : firstKey;
                    targetGender = genderFromRoleHint(pureHintKey);
                }
                String targetAge = ageHintFromLabel(label);
                if ("unknown".equals(targetGender)) {
                    // 标签和键都没有性别线索时，才退而参考失效音色自身的历史元数据
                    try {
                        VoiceMetaStore.Meta meta = VoiceMetaStore.peekMeta(appCtx, deadVoice);
                        if (meta != null) {
                            if ("male".equals(meta.gender) || "female".equals(meta.gender)) targetGender = meta.gender;
                            if (targetAge == null && !isEmptyStr(meta.ageGroup)) {
                                targetAge = meta.ageGroup.contains("童") ? "儿童"
                                        : (meta.ageGroup.contains("少年") ? "少年"
                                        : (meta.ageGroup.contains("老年") ? "老年"
                                        : (meta.ageGroup.contains("中年") ? "中年" : null)));
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if ("unknown".equals(targetGender)) {
                    // 无法判断性别时宁可不重绑，避免把女角色塞进男声池
                    return;
                }
                java.util.Set<String> used = new java.util.LinkedHashSet<>();
                for (String[] pair : pairs) {
                    if (pair == null || pair.length < 2) continue;
                    if (pair[0] != null && staleKeys.contains(pair[0])) continue;
                    if (!isEmptyStr(pair[1])) used.add(pair[1]);
                }
                String newVoiceId = pickVoiceForTransientRole(appCtx, targetGender, targetAge, used);
                if (isEmptyStr(newVoiceId) || deadVoice.equals(newVoiceId)) return;
                if (!HostBridge.isVoiceAvailable(appCtx, newVoiceId)) return;

                boolean changed = false;
                synchronized (BackgroundRoleAnalyzer.class) {
                    for (String key : staleKeys) {
                        HostBridge.deleteVoicePair(key, deadVoice);
                        HostBridge.putRoleMemoryCache(key, newVoiceId);
                        changed = true;
                    }
                    if (changed) {
                        DialogueContextTracker.invalidateVoicePairCache();
                    }
                }
                if (changed) {
                    TtsDiagnostics.recordRuntimeWarning("自动重绑", roleName + ": 失效音色已自动替换为可用音色");
                }
            } catch (Throwable ignored) {
            } finally {
                IN_FLIGHT_DEAD_REBINDS.remove(dedupKey);
            }
        });
    }

    static String genderFromRoleHint(String hint) {
        if (hint == null) return "unknown";
        String s = hint.trim();
        if (s.isEmpty()) return "unknown";
        // 避免把“男主角/女主”这种通用说明当性别；只认明确的角色性别标注
        if (s.contains("女") || s.contains("female")) return "female";
        if (s.contains("男") || s.contains("male")) return "male";
        return "unknown";
    }

    static String ageHintFromLabel(String label) {
        if (label == null) return null;
        if (label.contains("童")) return "儿童";
        if (label.contains("少年")) return "少年";
        if (label.contains("老年") || label.contains("奶奶") || label.contains("爷爷")) return "老年";
        if (label.contains("中年") || label.contains("阿姨") || label.contains("大叔")) return "中年";
        if (label.contains("青年") || label.contains("姑娘") || label.contains("小伙")) return "青年";
        return null;
    }

    public static String pickVoiceForTransientRole(Context ctx, String targetGender, String targetAgeKeyword, java.util.Set<String> excludeVoices) {
        if (ctx == null) return null;
        long now = System.currentTimeMillis();
        List<PoolVoice> pool = sCachedPool;
        if (pool == null || (now - sCachedPoolMs) > 5000L) {
            pool = loadPoolVoices(ctx);
            sCachedPool = pool;
            sCachedPoolMs = now;
        }
        if (pool == null || pool.isEmpty()) return null;

        List<PoolVoice> nonNar = new ArrayList<>();
        for (PoolVoice pv : pool) {
            if (pv != null && !isEmptyStr(pv.id) && !pv.isNarration) nonNar.add(pv);
        }
        List<PoolVoice> genderCandidates = filterStrictSameGender(nonNar, targetGender);
        if (genderCandidates.isEmpty()) return null;

        boolean wantsChild = "女童".equals(targetAgeKeyword) || "男童".equals(targetAgeKeyword) || "儿童".equals(targetAgeKeyword);
        PoolVoice best = null;
        int bestScore = Integer.MIN_VALUE;
        for (PoolVoice pv : genderCandidates) {
            int score = 0;
            if (pv.isProtagonist) {
                score -= 600;
            }
            if (!wantsChild && isChildPoolVoice(pv)) {
                score -= 2000;
            }
            if (excludeVoices == null || !excludeVoices.contains(pv.id)) {
                score += 60;
            }
            if (!isEmptyStr(targetGender) && !"unknown".equals(targetGender)) {
                if (targetGender.equals(pv.gender)) score += 100;
                else if ("unknown".equals(pv.gender)) score += 10;
            }
            if (!isEmptyStr(targetAgeKeyword) && pv.ageGroup != null) {
                if (pv.ageGroup.contains(targetAgeKeyword)) score += 40;
                else if ("老年".equals(targetAgeKeyword) && pv.ageGroup.contains("中年")) score += 20;
                else if ("少年".equals(targetAgeKeyword) && pv.ageGroup.contains("青年")) score += 15;
            }
            score += getVoiceHealthScoreBonus(pv);
            if (score > bestScore) {
                bestScore = score;
                best = pv;
            }
        }
        return best != null ? best.id : null;
    }

    private static String mapVoiceIdToHealthKey(String voiceId) {
        if (voiceId == null) return null;
        if (voiceId.startsWith("edgetts_")) return "edgetts";
        if (voiceId.startsWith("xfpeiyin_")) return "xfpeiyin";
        if (voiceId.startsWith("volc_translate_") || voiceId.startsWith("volctranslate_")) return "volc_translate";
        if (voiceId.startsWith("bdotts_")) return "bdotts";
        if (voiceId.startsWith("cloud_")) {
            int p = voiceId.indexOf(':');
            if (p > 0) {
                int p2 = voiceId.indexOf(':', p + 1);
                return p2 > p ? voiceId.substring(0, p2) : voiceId.substring(0, p);
            }
            return voiceId;
        }
        return null;
    }

    static int getVoiceHealthScoreBonus(PoolVoice pv) {
        if (pv == null || isEmptyStr(pv.id)) return 0;
        String hk = mapVoiceIdToHealthKey(pv.id);
        if (hk == null) return 0;
        if (EngineHealthMonitor.isCircuitOpen(hk)) return -500;
        int bonus = 0;
        if (EngineHealthMonitor.isInSoftCooldown(hk)) {
            bonus -= 120;
        }
        EngineHealthMonitor.Status st = EngineHealthMonitor.getStatus(hk);
        if (st == null) return bonus;
        if (st.consecutiveFails > 0) {
            bonus -= 80 * Math.min(3, st.consecutiveFails);
        }
        if (st.lastLatencyMs > 8000L) {
            bonus -= 30;
        } else if (st.lastLatencyMs > 4000L) {
            bonus -= 15;
        } else if (st.lastLatencyMs > 0L && st.lastLatencyMs <= 2000L) {
            bonus += 20;
        }
        return bonus;
    }

    /** 扫描角色库中所有明显无效/脏词条目（含通用角色/书名分组下的历史脏词），返回 [personKey, voiceId, pureName]。 */
    public static List<String[]> findDirtyRoleEntries(Context ctx) {
        List<String[]> dirty = new ArrayList<>();
        if (ctx == null) return dirty;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return dirty;
            for (Object item : (List<?>) res) {
                if (item == null) continue;
                String p = (String) vpCls.getField("person").get(item);
                String v = (String) vpCls.getField("voice").get(item);
                if (isEmptyStr(p)) continue;
                int plus = p.indexOf('+');
                String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                if (pure.isEmpty() || pure.contains("*") || pure.contains("|") || pure.contains("[") || pure.contains("(")) {
                    continue;
                }
                if (!isValidRoleName(pure) || cleanAndNormalizeRoleName(pure, null) == null) {
                    dirty.add(new String[]{p, v, pure});
                }
            }
        } catch (Throwable ignored) {}
        return dirty;
    }

    /** 只读扫描角色库中疑似同人/近义重复条目（仅提示，不自动删除），返回 "A ↔ B" 列表。 */
    /** 纯逻辑判断某条 VoicePair 是否属于当前书目且音色引用失效/为空（供只读体检与单测复用）。 */
    public static boolean isUnresolvedVoiceEntryForBook(String person, String voice, String curBook, boolean voiceExists) {
        if (isEmptyStr(person)) return false;
        String itemBook = AudioPostProcessCallback.extractBookNameFromPersonKey(person);
        if (!isEmptyStr(curBook) && !"通用".equals(curBook) && !isEmptyStr(itemBook) && !itemBook.equals(curBook)) {
            return false;
        }
        return isEmptyStr(voice) || !voiceExists;
    }

    public static List<String> findSimilarRolePairs(Context ctx) {
        List<String> hints = new ArrayList<>();
        if (ctx == null) return hints;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return hints;
            List<String> names = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Object item : (List<?>) res) {
                if (item == null) continue;
                String p = (String) vpCls.getField("person").get(item);
                if (isEmptyStr(p)) continue;
                int plus = p.indexOf('+');
                String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                if (pure.length() < 2 || pure.length() > 6 || pure.contains("*") || pure.contains("|")) continue;
                if (isValidRoleName(pure) && seen.add(pure)) {
                    names.add(pure);
                }
            }
            for (int i = 0; i < names.size() && hints.size() < 20; i++) {
                String a = names.get(i);
                for (int j = i + 1; j < names.size() && hints.size() < 20; j++) {
                    String b = names.get(j);
                    if (Math.abs(a.length() - b.length()) > 1) continue;
                    String shorter = a.length() <= b.length() ? a : b;
                    String longer = a.length() <= b.length() ? b : a;
                    if (shorter.length() >= 3 && (longer.startsWith(shorter) || longer.endsWith(shorter))) {
                        hints.add(shorter + " ↔ " + longer);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return hints;
    }

    /** 删除指定的脏词条目并刷新宿主缓存。 */
    public static int deleteDirtyRoleEntries(List<String[]> entries) {
        if (entries == null || entries.isEmpty()) return 0;
        int removed = 0;
        for (String[] pair : entries) {
            if (pair != null && pair.length >= 2 && HostBridge.deleteVoicePair(pair[0], pair[1])) {
                removed++;
            }
        }
        if (removed > 0) {
            HostBridge.reloadHostCaches();
            DialogueContextTracker.invalidateVoicePairCache();
        }
        return removed;
    }

    public static int auditAndCleanDirtyAutoRoles(Context ctx) {
        return deleteDirtyRoleEntries(findDirtyRoleEntries(ctx));
    }

    public static List<PoolVoice> loadPoolVoices(Context ctx) {
        if (ctx == null) return new ArrayList<>();
        CustomVoiceDictStore.ensureLoaded(ctx);
        long curVer = POOL_VERSION.get();
        PoolSnapshot snap = sPoolSnapshot;
        if (snap != null && snap.version == curVer && !snap.voices.isEmpty()) {
            return new ArrayList<>(snap.voices);
        }
        List<PoolVoice> list = new ArrayList<>();

        Map<String, String> spkNameMap = new HashMap<>();
        Map<String, String> spkGender = new HashMap<>();
        Map<String, String> spkNativeGender = new HashMap<>();
        Map<String, String> spkManualAge = new HashMap<>();
        Map<String, Boolean> spkOnline = new HashMap<>();
        Map<String, Integer> dbGenderMap = new HashMap<>();

        String[] dbNames = ctx.databaseList();
        if (dbNames != null) {
            for (String dbName : dbNames) {
                if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                File dbFile = ctx.getDatabasePath(dbName);
                if (dbFile == null || !dbFile.exists()) continue;
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                    String spkTbl = findTableWithColumns(db, "id", "name", "type");
                    if (spkTbl != null) {
                        try (Cursor cs = db.rawQuery("SELECT `id`, `name`, `group`, `gender`, `type` FROM `" + spkTbl + "`", null)) {
                            while (cs.moveToNext()) {
                                String sid = cs.getString(0);
                                String sname = cs.getString(1);
                                String grp = cs.getString(2);
                                int g = cs.getInt(3);
                                if (!isEmptyStr(sid)) {
                                    if (!isEmptyStr(sname)) spkNameMap.put(sid, sname);
                                    dbGenderMap.put(sid, g);
                                    String nativeG = g == 2 ? "female" : (g == 1 ? "male" : "");
                                    String inferredG = inferVoiceGender(!isEmptyStr(sname) ? sname : sid, grp, g);
                                    // fix125：这里只读已有元数据，绝不为“未进声音池”的引擎内置 speaker 新建元数据。
                                    // 原实现在这里调用 getOrRecord，导致每次刷新都把已删除的待确认音色重新种回来。
                                    VoiceMetaStore.Meta meta = VoiceMetaStore.peekMeta(ctx, sid);
                                    String chosenG;
                                    if (meta != null && VoiceMetaStore.SRC_MANUAL.equals(meta.source) && !isEmptyStr(meta.gender)) {
                                        chosenG = meta.gender;
                                    } else if (!isEmptyStr(nativeG)) {
                                        chosenG = nativeG;
                                    } else if (meta != null && !isEmptyStr(meta.gender)) {
                                        chosenG = meta.gender;
                                    } else {
                                        chosenG = inferredG;
                                    }
                                    spkGender.put(sid, chosenG);
                                    spkNativeGender.put(sid, nativeG);
                                    if (meta != null && VoiceMetaStore.SRC_MANUAL.equals(meta.source) && !isEmptyStr(meta.ageGroup)) {
                                        spkManualAge.put(sid, meta.ageGroup);
                                    }
                                    spkOnline.put(sid, cs.getInt(4) != 0);
                                }
                            }
                        } catch (Throwable ignored) {}
                        if (!spkNameMap.isEmpty() || !dbGenderMap.isEmpty()) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        Map<String, PoolVoice> seenById = new HashMap<>();
        // 1. 优先读取自有内核声音池快照（HostBridge 已做宿主 HashMap 并发安全复制与差量同步）
        try {
            HostBridge.syncCoreFromHost(ctx, false);
            CoreKernel ck = CoreKernel.ensure(ctx);
            List<VoicePoolStore.Entry> coreEntries = ck != null ? ck.voicePool().enabledEntries() : null;
            if (coreEntries != null && !coreEntries.isEmpty()) {
                for (VoicePoolStore.Entry e : coreEntries) {
                    if (e == null || isEmptyStr(e.id)) continue;
                    String val = e.id;
                    String dispName = e.name;
                    String safeName = !isEmptyStr(dispName) ? dispName : "";
                    String mapGroup = e.group != null ? e.group : "";
                    String safeGrp = !isEmptyStr(mapGroup) ? mapGroup : "";
                    String protGrp = safeGrp.contains("主角") ? safeGrp : "";
                    PoolVoice dup = seenById.get(val);
                    if (dup != null) {
                        mergeProtagonistSlot(dup, !protGrp.isEmpty() ? protGrp : safeGrp, safeName);
                        continue;
                    }
                    PoolVoice pv = new PoolVoice();
                    pv.id = val;
                    pv.name = safeName;
                    pv.group = !protGrp.isEmpty() ? protGrp : safeGrp;
                    int dbg = dbGenderMap.containsKey(val) ? dbGenderMap.get(val) : 0;
                    pv.gender = spkGender.containsKey(val) ? spkGender.get(val)
                            : inferVoiceGender(!isEmptyStr(dispName) ? dispName : val, pv.group, dbg);
                    String ma1 = spkManualAge.get(val);
                    pv.ageGroup = !isEmptyStr(ma1) ? VoiceMetaStore.ageGroupKeyToLabel(ma1, pv.gender)
                            : inferAgeGroupLabel(!isEmptyStr(dispName) ? dispName : val, pv.group, pv.gender);
                    Boolean on = spkOnline.get(val);
                    pv.isOnline = on != null ? on : (val.startsWith("cloud_") || val.startsWith("edgetts_") || val.startsWith("xfpeiyin_") || val.startsWith("bytedance_"));
                    pv.isNarration = isNarrationVoice(pv.name + " " + val, pv.group);
                    pv.tags = VoiceMetaStore.getCachedTags(ctx, pv.id);
                    if (isEmptyStr(pv.tags)) pv.tags = VoiceTimbreAnalyzer.extractKeywordTags(pv.name, pv.group, pv.id);
                    pv.isProtagonist = !protGrp.isEmpty() || pv.name.contains("主角");
                    applyDictionaryInfo(pv, ctx);
                    // fix125：只给真正激活并在声音池里的音色补录元数据；删掉的音色不会再被扫描复活
                    ensureActivePoolVoiceMeta(ctx, val, dispName, pv.group, dbg, spkNativeGender.get(val));
                    seenById.put(val, pv);
                    list.add(pv);
                }
            }
        } catch (Throwable ignored) {}

        // 2. 若内存声音池尚未就绪，读取数据库 VoiceItem 表（value/name/group/activate）
        if (list.isEmpty() && dbNames != null) {
            for (String dbName : dbNames) {
                if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                File dbFile = ctx.getDatabasePath(dbName);
                if (dbFile == null || !dbFile.exists()) continue;
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                    String viTbl = findTableWithColumns(db, "value", "group", "activate");
                    String idCol = "value";
                    String actCol = "activate";
                    if (viTbl == null) {
                        viTbl = findTableWithColumns(db, "id", "group", "activate");
                        idCol = "id";
                    }
                    if (viTbl == null) {
                        viTbl = findTableWithColumns(db, "value", "group", "enable");
                        idCol = "value";
                        actCol = "enable";
                    }
                    if (viTbl == null) {
                        viTbl = findTableWithColumns(db, "id", "group", "enable");
                        idCol = "id";
                        actCol = "enable";
                    }
                    if (viTbl != null) {
                        boolean hasNameCol = findTableWithColumns(db, idCol, "name", "group") != null;
                        String sql = hasNameCol
                                ? ("SELECT `" + idCol + "`, `group`, `name` FROM `" + viTbl + "` WHERE `" + actCol + "` = 1")
                                : ("SELECT `" + idCol + "`, `group` FROM `" + viTbl + "` WHERE `" + actCol + "` = 1");
                        try (Cursor c = db.rawQuery(sql, null)) {
                            while (c.moveToNext()) {
                                String rawId = c.getString(0);
                                String grp = c.getString(1);
                                String dbNameVal = (hasNameCol && c.getColumnCount() > 2) ? c.getString(2) : null;
                                if (isEmptyStr(rawId)) continue;
                                String val = rawId;
                                if ("id".equals(idCol) && !isEmptyStr(grp) && val.startsWith(grp + "+")) {
                                    val = val.substring(grp.length() + 1);
                                }
                                String dispName = !isEmptyStr(dbNameVal) ? dbNameVal : spkNameMap.get(val);
                                String safeName = !isEmptyStr(dispName) ? dispName : "";
                                String safeGrp = grp != null ? grp : "";
                                PoolVoice dup = seenById.get(val);
                                if (dup != null) {
                                    mergeProtagonistSlot(dup, safeGrp, safeName);
                                    continue;
                                }
                                PoolVoice pv = new PoolVoice();
                                pv.id = val;
                                pv.name = safeName;
                                pv.group = safeGrp;
                                pv.gender = spkGender.containsKey(val) ? spkGender.get(val) : inferVoiceGender(!isEmptyStr(dispName) ? dispName : val, grp, 0);
                                String ma2 = spkManualAge.get(val);
                                pv.ageGroup = !isEmptyStr(ma2) ? VoiceMetaStore.ageGroupKeyToLabel(ma2, pv.gender)
                                        : inferAgeGroupLabel(!isEmptyStr(dispName) ? dispName : val, grp, pv.gender);
                                Boolean on = spkOnline.get(val);
                                pv.isOnline = on != null && on;
                                pv.isNarration = isNarrationVoice(pv.name + " " + val, pv.group);
                                pv.tags = VoiceMetaStore.getCachedTags(ctx, pv.id);
                                if (isEmptyStr(pv.tags)) pv.tags = VoiceTimbreAnalyzer.extractKeywordTags(pv.name, pv.group, pv.id);
                                pv.isProtagonist = pv.group.contains("主角") || pv.name.contains("主角");
                                applyDictionaryInfo(pv, ctx);
                                ensureActivePoolVoiceMeta(ctx, val, dispName, pv.group,
                                        dbGenderMap.containsKey(val) ? dbGenderMap.get(val) : 0,
                                        spkNativeGender.get(val));
                                seenById.put(val, pv);
                                list.add(pv);
                            }
                        } catch (Throwable ignored) {}
                        if (!list.isEmpty()) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 3. 仅当内存和数据库声音池都为空时，才回退到 voice_pool.yaml 或全部 Speaker
        if (list.isEmpty()) {
            List<YamlVoiceItem> yamlItems = parseVoicePoolYaml(ctx);
            for (YamlVoiceItem yi : yamlItems) {
                if (isEmptyStr(yi.id)) continue;
                String safeName = yi.name != null ? yi.name : "";
                String safeGrp = yi.group != null ? yi.group : "";
                PoolVoice dup = seenById.get(yi.id);
                if (dup != null) {
                    mergeProtagonistSlot(dup, safeGrp, safeName);
                    continue;
                }
                PoolVoice pv = new PoolVoice();
                pv.id = yi.id;
                pv.name = safeName;
                pv.group = safeGrp;
                int dbg = dbGenderMap.containsKey(yi.id) ? dbGenderMap.get(yi.id) : 0;
                pv.gender = spkGender.containsKey(yi.id) ? spkGender.get(yi.id) : inferVoiceGender(yi.name, yi.group, dbg);
                String ma3 = spkManualAge.get(pv.id);
                pv.ageGroup = !isEmptyStr(ma3) ? VoiceMetaStore.ageGroupKeyToLabel(ma3, pv.gender)
                        : inferAgeGroupLabel(yi.name, yi.group, pv.gender);
                Boolean on = spkOnline.get(yi.id);
                pv.isOnline = on != null ? on : (yi.id.startsWith("cloud_") || yi.id.startsWith("edgetts_") || yi.id.startsWith("xfpeiyin_") || yi.id.startsWith("bytedance_"));
                pv.isNarration = isNarrationVoice(pv.name, pv.group);
                pv.tags = VoiceMetaStore.getCachedTags(ctx, pv.id);
                if (isEmptyStr(pv.tags)) pv.tags = VoiceTimbreAnalyzer.extractKeywordTags(pv.name, pv.group, pv.id);
                pv.isProtagonist = pv.group.contains("主角") || pv.name.contains("主角");
                applyDictionaryInfo(pv, ctx);
                ensureActivePoolVoiceMeta(ctx, yi.id, yi.name, pv.group, dbg, spkNativeGender.get(yi.id));
                seenById.put(yi.id, pv);
                list.add(pv);
            }
        }

        VoiceMetaStore.flushIfDirty(ctx);
        if (!list.isEmpty()) {
            sPoolSnapshot = new PoolSnapshot(curVer, new ArrayList<>(list));
            VoicePoolConsistencyChecker.checkAsync(ctx);
        }
        return list;
    }

    /**
     * fix125：只对真正处于当前声音池里的音色建立/补齐元数据。
     * loadPoolVoices 扫描 speaker 表时只做只读查询，不再把未入池的引擎内置 speaker 写成「待确认」。
     */
    private static void ensureActivePoolVoiceMeta(Context ctx, String id, String displayName,
                                                  String group, int dbGender, String nativeGender) {
        if (ctx == null || isEmptyStr(id)) return;
        try {
            String disp = !isEmptyStr(displayName) ? displayName : "";
            String inferredG = inferVoiceGender(!isEmptyStr(disp) ? disp : id, group, dbGender);
            String inferredAgeLbl = inferAgeGroupLabel(!isEmptyStr(disp) ? (disp + " " + id) : id, group, inferredG);
            // 能进入这里说明它确实在当前声音池里：若之前删过又重新加回池，解除墓碑后按正常流程建档
            VoiceMetaStore.allowVoiceAgain(ctx, id);
            VoiceMetaStore.getOrRecord(ctx, id, disp, nativeGender, inferredG,
                    VoiceMetaStore.ageLabelToKey(inferredAgeLbl));
        } catch (Throwable ignored) {}
    }
    /**
     * fix100：同一音色 ID 同时勾选在普通分组与主角分组（如「女性少年」+「女性主角」）时，
     * 保留主角标记与主角分组，避免先遍历到普通分组后被 seenById 去重吃掉主槽（如主槽(女0/男1)）。
     */
    static void mergeProtagonistSlot(PoolVoice existing, String otherGroup, String otherName) {
        if (existing == null) return;
        String g = otherGroup != null ? otherGroup : "";
        String n = otherName != null ? otherName : "";
        boolean otherIsProt = g.contains("主角") || n.contains("主角");
        if (otherIsProt && !existing.isProtagonist) {
            existing.isProtagonist = true;
            if (g.contains("主角")) {
                existing.group = g;
            }
        }
        if (otherIsProt && (isEmptyStr(existing.gender) || "unknown".equals(existing.gender))) {
            if (g.contains("女")) existing.gender = "female";
            else if (g.contains("男")) existing.gender = "male";
        }
    }

    public static boolean isNarrationVoice(String name, String group) {
        String s = ((name != null ? name : "") + " " + (group != null ? group : ""));
        return s.contains("旁白") || s.contains("解说") || s.contains("叙述");
    }

    public static String inferVoiceGender(String name, String group, int dbGender) {
        if (dbGender == 2) return "female";
        if (dbGender == 1) return "male";
        if (group != null) {
            if (VOICE_GROUP_FEMALE.matcher(group).matches()) return "female";
            if (VOICE_GROUP_MALE.matcher(group).matches() && !group.contains("女")) return "male";
        }
        String low = ((name != null ? name : "") + " " + (group != null ? group : "")).toLowerCase();
        if (VOICE_NAME_FEMALE.matcher(low).matches()) return "female";
        if (VOICE_NAME_MALE.matcher(low).matches()) return "male";
        return "unknown";
    }

    private static String findTableWithColumns(SQLiteDatabase db, String... cols) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tableHasColumns(db, tbl, cols)) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean tableHasColumns(SQLiteDatabase db, String tbl, String... cols) {
        Set<String> set = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(`" + tbl + "`)", null)) {
            while (c.moveToNext()) set.add(c.getString(1));
        } catch (Throwable ignored) {
            return false;
        }
        for (String col : cols) {
            if (!set.contains(col)) return false;
        }
        return true;
    }
}