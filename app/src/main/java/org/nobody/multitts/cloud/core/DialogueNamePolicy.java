package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 对话归属的纯人名形态判定：冒号噪声清理与「像人名」黑/白名单规则。
 */
public final class DialogueNamePolicy {

    private static final Set<String> HEADER_BLACKLIST = new HashSet<>(Arrays.asList(
            "时间", "地点", "备注", "注", "说明", "电话", "手机", "地址", "作者", "简介", "内容",
            "标题", "目录", "序", "序言", "前言", "后记", "章节", "正文", "本章", "上架", "公告",
            "状态", "属性", "等级", "任务", "奖励", "提示", "系统", "评分", "价格", "数量", "合计",
            "姓名", "性别", "年龄", "身份", "职业", "门派", "境界", "功法", "技能", "装备", "物品",
            "类型", "来源", "目标", "结果", "原因", "问题", "答案", "注意", "警告", "声明", "版权"));

    private static final Set<String> NON_NAMES = new HashSet<>(Arrays.asList(
            "他们", "她们", "我们", "你们", "咱们", "大家", "众人", "所有人", "二人", "三人", "两人",
            "一人", "自己", "对方", "此人", "那人", "这人", "有人", "没人", "别人", "旁人",
            "此时", "此刻", "当下", "随后", "于是", "因此", "不过", "但是", "然后", "接着",
            "这个", "那个", "这种", "那种", "这样", "那样", "心中", "心里", "脸上", "眼中",
            "声音", "语气", "神色", "表情", "目光", "身子", "手里", "身上", "一切", "所有",
            "什么", "怎么", "为什么", "如何", "哪里", "这里", "那里", "一边", "一边儿",
            "聪明", "居然", "竟然", "果然", "突然", "忽然", "只有", "只是", "只要", "也就",
            "也是", "也没", "没有", "也没有", "还没", "还没没", "还是", "还有", "都是",
            "也都", "其实", "本来", "原来", "当然", "虽然", "如果", "因为", "所以", "而且",
            "已经", "一直", "一起", "一下", "一点", "一口气", "一阵", "一番", "一些", "一点儿",
            "三个", "两个", "一个", "四个", "五个", "几个", "多少", "群臣", "众人", "大臣",
            "文武", "百官", "百姓", "众人", "大家", "满朝", "皇帝", "陛下", "殿下", "臣等",
            "就叫", "就是", "就算", "就算了", "就算有", "点点头", "摇摇头", "叹口气", "摆摆手",
            "眨眨眼", "皱皱眉", "撇撇嘴", "笑一笑", "说一声", "问一句", "乱骂客",
            "想要", "要是", "直接", "可以", "试图", "如实", "或者", "足以", "睁眼", "多嘴",
            "俗话", "说来", "贺礼", "明知", "谁知", "早知", "才知", "要知", "好说", "按理",
            "确切", "好奇", "开口", "在怎么", "哇哇大", "带着疑", "明知故", "按理来", "好说歹",
            "倒是", "总是", "若是", "怕是", "像是", "本是", "原是", "或是", "便是", "才是",
            "仍是", "竟是", "连忙", "赶紧", "立刻", "马上", "随即", "继续", "准备", "打算",
            "决定", "开始", "终于", "仿佛", "似乎", "好像", "应该", "必须", "需要", "能够",
            "愿意", "希望", "明白", "理解", "觉得", "感觉", "认为", "以为", "听说", "记得",
            "忘记", "发现", "看到", "看见", "听到", "听见", "问道", "说道", "笑道", "答道", "喊道"));

    private static final Set<String> NAME_TAIL_REJECT = new HashSet<>(Arrays.asList(
            "低声", "轻声", "大声", "小声", "冷声", "沉声", "柔声", "厉声", "高声", "冷笑",
            "苦笑", "淡笑", "微笑", "忽然", "突然", "连忙", "急忙", "赶紧", "缓缓", "慢慢",
            "轻轻", "淡淡", "冷冷", "平静", "沉默", "顿了", "顿了顿", "点头", "摇头", "叹气",
            "抬眼", "抬头", "低头", "回头", "转身", "开口", "接着", "随即", "随后", "一边",
            "知道", "不知", "难道", "味道", "街道", "知道", "说道", "叫道", "问道", "答道",
            "听说", "说明", "说话", "回答", "问题", "学问", "学问家"));

    public static final String SURNAME_CHARS =
            "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜谢邹喻柏窦章"
            + "苏潘葛范彭鲁韦马苗方俞任袁柳鲍史唐费薛雷贺倪汤罗毕郝邬安乐傅齐康伍余顾孟"
            + "黄穆萧尹姚邵汪祁毛狄米贝臧伏成戴宋茅庞熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾路"
            + "江童颜郭梅盛林钟徐邱骆高夏蔡田樊胡凌霍虞柯管卢莫房裘解应宗丁宣邓郁单杭洪包"
            + "诸左石崔龚程邢裴陆荣翁荀羊惠甄曲封储靳段富巫乌焦巴牧侯秋仲伊宫宁仇栾暴甘厉"
            + "戎祖武符刘景詹龙叶幸司黎怀蒲鄂索赖卓屠蒙池乔闻党翟谭贡劳姬申扶冉雍桑桂牛寿"
            + "边燕浦尚温庄晏柴瞿阎慕连茹艾鱼容易廖终居衡步耿满匡寇欧利隆师巩聂晁勾融冷简"
            + "饶曾沙鞠丰巢关荆红游盖桓";

    private DialogueNamePolicy() {
    }

    public static boolean isHeaderBlacklisted(String name) {
        return name != null && HEADER_BLACKLIST.contains(name);
    }

    /** 清理冒号前的“听到/看见/对着…”等转述前缀、介词首字与说话动作后缀。 */
    public static String stripColonNoise(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        String[] prefixes = {"听到", "听见", "看到", "看见", "却是", "只是", "正是", "对着"};
        for (String p : prefixes) {
            if (s.startsWith(p) && s.length() - p.length() >= 2) s = s.substring(p.length());
        }
        while (s.length() > 2 && "对向让被把和与见听看".indexOf(s.charAt(0)) >= 0) {
            s = s.substring(1);
        }
        while (s.length() >= 3 && "当而可但却于因跟替给为再又则也还便就".indexOf(s.charAt(0)) >= 0
                && SURNAME_CHARS.indexOf(s.charAt(1)) >= 0) {
            s = s.substring(1);
        }
        return DialogueTextPolicy.stripNameSuffix(s);
    }

    /** 形态上是否像中文人名：2~4 个汉字、非黑名单、无动作/方位/副词/数量词等特征。 */
    /** fix140：行政/地点类后缀的名字（“长乐乡”“长安城”）不是说话人，不能进临时池或交替对。 */
    public static boolean isLikelyPlaceName(String n) {
        if (n == null || n.isEmpty()) return false;
        String s = n.trim();
        if (s.length() < 3) return false;
        char last = s.charAt(s.length() - 1);
        return "乡镇村县郡州府城关寨堡集庄".indexOf(last) >= 0;
    }

    public static boolean isLikelyName(String s) {
        if (s == null) return false;
        String n = s.trim();
        if (n.length() < 2 || n.length() > 4) return false;
        if (NON_NAMES.contains(n) || HEADER_BLACKLIST.contains(n)) return false;
        if (NAME_TAIL_REJECT.contains(n)) return false;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c < 0x4E00 || c > 0x9FFF) return false;
        }
        if (n.endsWith("的") || n.endsWith("了") || n.endsWith("着") || n.endsWith("过")
                || n.endsWith("地") || n.contains("着")) return false;
        char cl = n.charAt(n.length() - 1);
        if ("里外上下中前后边间处口询疑故歹".indexOf(cl) >= 0) return false;
        if (n.length() >= 3 && "知来所大".indexOf(cl) >= 0) return false;
        char c0 = n.charAt(0);
        if (c0 == '我' || c0 == '你' || c0 == '他' || c0 == '她' || c0 == '咱' || c0 == '俺') return false;
        if (n.length() >= 3 && "当而可在".indexOf(c0) >= 0) return false;
        if (n.contains("不") || n.contains("没") || n.contains("也") || n.contains("只")
                || n.contains("很") || n.contains("太") || n.contains("都") || n.contains("更")
                || n.contains("最") || n.contains("竟") || n.contains("然")) return false;
        if (n.contains("是")) return false;
        if (n.length() >= 2 && (n.startsWith("一") || n.startsWith("两") || n.startsWith("三")
                || n.startsWith("四") || n.startsWith("五") || n.startsWith("六")
                || n.startsWith("七") || n.startsWith("八") || n.startsWith("九")
                || n.startsWith("十") || n.startsWith("几") || n.startsWith("每")
                || n.startsWith("就") || n.startsWith("还") || n.startsWith("又")
                || n.startsWith("再") || n.startsWith("刚"))) return false;
        if (n.length() == 3 && (n.charAt(0) == n.charAt(1) || n.charAt(1) == n.charAt(2))
                && ("点摇摆眨皱撇冷轻低快慢看想听笑说问".indexOf(n.charAt(0)) >= 0
                    || n.endsWith("头") || n.endsWith("手") || n.endsWith("眼") || n.endsWith("眉"))) return false;
        if (n.endsWith("个") || n.endsWith("气") || n.endsWith("次") || n.endsWith("回")
                || n.endsWith("声") || n.endsWith("句") || n.endsWith("下") || n.endsWith("阵")) return false;
        return true;
    }

    private static final java.util.regex.Pattern ADVERB_TAIL_PHRASE = java.util.regex.Pattern.compile(
            "(?:轻轻|缓缓|淡淡|冷冷|低声|沉声|轻声|大声|微微|继续|不确定|忍不住|不由|下意识的|下意识地|连忙|急忙|随即|接着|终于|立刻|忽然|突然|撇嘴|抿嘴|摇摇头|摇头|点点头|点头|皱眉|挑眉|咧嘴|瞪眼|叹了口气|叹气|低头|抬头|转身|起身|拱手|抱拳|笑着|微笑|轻笑|冷笑|苦笑|冷哼|大怒|大惊|大喜|大笑|狂笑|一笑|一愣|一怔|一叹|微怔|微愣|沉吟|谦然|淡然|默然|冷然|毅然|决然|陡然|骤然|欣然|惨然|惘然|黯然|愕然|茫然|骇然|凛然|肃然|傲然|泰然|安然|悠然|飘然|悄然|勃然|愤然|颓然|恍然|悚然|凄然|怅然|粲然|怡然|坦然|断然|幡然|哑然|木然|哂然|嫣然|莞尔|幽幽|禁不住|情不自禁|下意识|也不禁|却不禁|竟不禁|也不|却不|竟不|还不|都不|亦不|终不|也是|也就|也都|苦涩|悲凉|凄凉|沧桑|沙哑|干涩|嘶哑|沉重|凝重|严肃|正色|冷峻|阴沉|平静|淡定|从容|温和|温柔|欣慰|开心|高兴|兴奋|激动|惊恐|惊讶|诧异|疑惑|好奇|无奈|得意|尴尬|羞涩|羞恼|恼怒|委屈|愧疚|心虚|紧张|担忧|担心|害怕|恐惧|吃惊|震惊|纳闷|不解|困惑|迷茫|嘲讽|讥讽|戏谑|调侃|诚恳|恭敬|谦虚|客气|冷漠|淡漠|镇定|烦躁|郁闷|沮丧|失落|愤怒|气愤|生气|欢喜|惊喜|狂喜|哀伤|悲伤|忧伤|凄楚|幽怨|继续|颇为|甚为|极为|大为|尤为)$");
    private static final java.util.regex.Pattern STATE_TAIL_CLAUSE = java.util.regex.Pattern.compile(
            "(?:[\u4e00-\u9fa5]然间"
            + "|(?:脸色|面色|神色|神情|眼神|目光|声音|语气|嗓音|眉头|眉宇|嘴角)[\u4e00-\u9fa5]{0,3}"
            + "|(?:哀声|厉声|沉声|冷声|低声|轻声|高声|朗声|嘶声|哭声|怒声|柔声|干声|哑声|颤声|笑声)[\u4e00-\u9fa5]{0,2}"
            + "|(?:站出来|走出来|退出来|走上前|走过来|走过去|冲过来|冲过去|扑过来|转过身|回过头|抬起头|低下头|跪下来|坐下来|站起身|退后|上前|跪下|坐下|蹲下)"
            + "|(?:没有|并未|并没有|没再|不再|没法|不能|不敢|不肯|不愿|不想|不会|没能)[\u4e00-\u9fa5]{0,2})$");
    private static final String ADVERB_TAIL_CHARS = "又也却便就还都更忙大笑冷苦轻淡惊喜怒地没回慢";

    public static String stripAdverbTail(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw;
        boolean changed = true;
        while (changed && !s.isEmpty()) {
            changed = false;
            String sc = STATE_TAIL_CLAUSE.matcher(s).replaceFirst("");
            if (!sc.equals(s)) {
                String sc2 = STATE_TAIL_CLAUSE.matcher(sc).replaceFirst("");
                if (!sc2.isEmpty()) sc = sc2;
            }
            if (sc.length() >= 2 && !sc.equals(s)) { s = sc; continue; }
            java.util.regex.Matcher phrase = ADVERB_TAIL_PHRASE.matcher(s);
            if (phrase.find()) {
                s = s.substring(0, phrase.start());
                changed = true;
                continue;
            }
            if (s.length() >= 3 && ADVERB_TAIL_CHARS.indexOf(s.charAt(s.length() - 1)) >= 0) {
                char last = s.charAt(s.length() - 1);
                // 叠字人名不能当成副词尾巴剥掉
                if (last != s.charAt(s.length() - 2)) {
                    s = s.substring(0, s.length() - 1);
                    changed = true;
                }
            }
        }
        return s;
    }

    private static final Set<String> COLLECTIVE_ROLE_NAMES = new HashSet<>(Arrays.asList(
            "众人", "大家", "所有人", "群臣", "百官", "百姓", "民众", "群众", "人群",
            "士兵", "军士", "将士", "侍卫", "护卫", "家丁", "丫鬟", "婆子", "小厮",
            "随从", "手下", "商贾", "蚕农", "村民", "工匠", "路人", "围观者"));

    /** fix162：群体/复数名词（“蚕农们”“商贾们”“群臣”）不是具体说话人，不能拿来承载第一人称台词。 */
    public static boolean isCollectiveRoleName(String role) {
        String pure = BookNameCodec.stripBookPrefix(role);
        if (pure == null || pure.isEmpty() || pure.length() < 2) return false;
        if (pure.endsWith("们") || pure.endsWith("人群")) return true;
        return COLLECTIVE_ROLE_NAMES.contains(pure);
    }

    /** 音色反查角色名：诊断页别记 "A"/"B"，这两个槽位会随着说话轮换。 */
    public static boolean isBarePronoun(String role) {
        if (role == null || role.isEmpty()) return false;
        String r = role.trim();
        return "我".equals(r) || "你".equals(r) || "您".equals(r)
                || "他".equals(r) || "她".equals(r) || "它".equals(r)
                || "我们".equals(r) || "你们".equals(r) || "他们".equals(r)
                || "她们".equals(r) || "自己".equals(r) || "本人".equals(r);
    }

    public static boolean isConcreteCharacterRole(String role) {
        String pure = BookNameCodec.stripBookPrefix(role);
        if (pure == null || pure.isEmpty() || isBarePronoun(pure) || isCollectiveRoleName(pure)) return false;
        return !"旁白".equals(pure) && !"对话".equals(pure) && !"未知".equals(pure)
                && !"不确定".equals(pure) && !"交替对另一人".equals(pure)
                && !"用户指定".equals(pure) && !pure.startsWith("对话(")
                && !"第一人称（我）".equals(pure) && !"第一人称".equals(pure);
    }
}
