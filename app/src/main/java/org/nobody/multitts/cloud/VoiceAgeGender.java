package org.nobody.multitts.cloud;

import android.text.TextUtils;

/**
 * 音色的「性别 + 年龄段」统一解析器。
 *
 * <p>目的只有一个：补全模板/角色分配时别把少年配成老年、别把男角配成女声。
 * 年龄只分 童 / 少年 / 青年 / 中年 / 老年 五档——听感不炸就行，不做精确年龄推断。</p>
 *
 * <p>取值优先级：名称里的强信号 → 发音人名称库 → 数据库里的性别 → 未知。
 * 名称里同时写了性别和年龄（如「青年男海洋老师」「女老年-沉稳」）时，名称优先于库，
 * 因为那是用户自己改过的名字。</p>
 */
public final class VoiceAgeGender {

    public static final int AGE_UNKNOWN = -1;
    public static final int AGE_CHILD = 0;
    public static final int AGE_TEEN = 1;
    public static final int AGE_YOUNG = 2;
    public static final int AGE_MIDDLE = 3;
    public static final int AGE_ELDER = 4;

    public static final class Info {
        public final String gender;   // male / female / ""
        public final int age;         // AGE_*
        public final String source;   // name / dict / db / ""

        Info(String gender, int age, String source) {
            this.gender = gender == null ? "" : gender;
            this.age = age;
            this.source = source == null ? "" : source;
        }

        public boolean hasGender() { return "male".equals(gender) || "female".equals(gender); }
        public boolean hasAge() { return age >= AGE_CHILD; }
    }

    private static final String[] FEMALE_WORDS = {
            "女声", "女生", "女童", "少女", "女士", "女孩", "女性", "女主", "女配",
            "大妈", "大姐", "御姐", "学姐", "师姐", "姐姐", "妹子", "姑娘", "婆婆", "奶奶", "外婆", "阿姨",
            "female", "woman", "girl", "lady", "miss", "ms."
    };
    private static final String[] MALE_WORDS = {
            "男声", "男生", "男童", "少男", "男士", "男孩", "男性", "男主", "男配",
            "大叔", "大哥", "学长", "师兄", "哥哥", "小伙", "爷爷", "外公", "大爷", "叔叔",
            "male", "man", "boy", "uncle"
    };

    private VoiceAgeGender() {}

    /** 名称 + id + 分组 + 库里的性别 → 统一解析。 */
    public static Info resolve(String name, String id, String group, String dbGender) {
        String text = ((name == null ? "" : name) + " " + (id == null ? "" : id)).trim();
        String lower = text.toLowerCase(java.util.Locale.ROOT);

        String g = genderFromText(lower);
        String src = g.isEmpty() ? "" : "name";
        int age = ageFromText(lower);
        if (age >= 0) src = "name";

        if (g.isEmpty() || age < 0) {
            // 用户自定义词典（人工兜底）优先于内置名称库：写进来就是要它生效
            CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(id, name);
            if (ce != null) {
                if (g.isEmpty() && ("male".equals(ce.gender) || "female".equals(ce.gender))) {
                    g = ce.gender;
                    src = "custom";
                }
                if (age < 0) {
                    int ca = ageFromLabel(ce.ageGroup);
            if (ca == AGE_UNKNOWN) ca = fromBucket(ce.ageGroup);
                    if (ca >= 0) { age = ca; src = "custom"; }
                }
            }
        }
        if (g.isEmpty() || age < 0) {
            VoiceNameDict.Entry e = VoiceNameDict.lookup(id);
            if (e == null) e = VoiceNameDict.lookup(name);
            if (e != null) {
                if (g.isEmpty() && ("male".equals(e.gender) || "female".equals(e.gender))) {
                    g = e.gender;
                    src = "dict";
                }
                if (age < 0) {
                    int da = ageFromLabel(e.ageGroup);
                    if (da >= 0) { age = da; src = "dict"; }
                }
            }
        }
        if (g.isEmpty() && ("male".equals(dbGender) || "female".equals(dbGender))) {
            g = dbGender;
            src = "db";
        }
        return new Info(g, age, src);
    }

    /** 名称里的性别强信号；「男女」这种并列写法直接放弃，交给库/库里的值。 */
    public static String genderFromText(String lowerText) {
        if (TextUtils.isEmpty(lowerText)) return "";
        if (lowerText.contains("男女") || lowerText.contains("男的女的")) return "";
        for (String w : FEMALE_WORDS) {
            if (lowerText.contains(w)) return "female";
        }
        for (String w : MALE_WORDS) {
            if (lowerText.contains(w)) return "male";
        }
        int f = count(lowerText, '女');
        int m = count(lowerText, '男');
        if (f == 1 && m == 0) return "female";
        if (m == 1 && f == 0) return "male";
        return "";
    }

    /** 名称里的年龄段强信号，顺序即优先级（先判童，再判老年/中年，最后少年/青年）。 */
    public static int ageFromText(String lowerText) {
        if (TextUtils.isEmpty(lowerText)) return AGE_UNKNOWN;
        if (contains(lowerText, "女童", "男童", "儿童", "童声", "童音", "宝宝", "萝莉", "正太",
                "萌娃", "小孩", "幼童", "孩童", "儿童音", "child", "kid", "little-girl", "little-boy")) {
            return AGE_CHILD;
        }
        if (contains(lowerText, "老年", "老人", "老者", "大爷", "老太", "爷爷", "奶奶", "外公", "外婆",
                "婆婆", "姥姥", "姥爷", "阿婆", "老爷子", "老夫人", "elder", "senior")) {
            return AGE_ELDER;
        }
        if (contains(lowerText, "中年", "大叔", "大妈", "熟男", "熟女", "阿姨", "叔叔", "大伯", "大婶",
                "婶婶", "姨母", "姑妈", "舅舅", "middle")) {
            return AGE_MIDDLE;
        }
        if (contains(lowerText, "少年", "少女", "学生", "学弟", "学妹", "小伙", "teen", "youth")) {
            return AGE_TEEN;
        }
        if (contains(lowerText, "青年", "成年", "成人", "姑娘", "小姐姐", "小哥哥", "young", "adult")) {
            return AGE_YOUNG;
        }
        return AGE_UNKNOWN;
    }

    /** 名称库里的「成年女声 / 青年男声 / 童年女声 …」→ 年龄段。 */
    public static int ageFromLabel(String label) {
        if (TextUtils.isEmpty(label)) return AGE_UNKNOWN;
        String l = label.toLowerCase(java.util.Locale.ROOT);
        if (l.contains("童")) return AGE_CHILD;
        if (l.contains("老年") || l.contains("elder")) return AGE_ELDER;
        if (l.contains("中年") || l.contains("middle")) return AGE_MIDDLE;
        if (l.contains("少年") || l.contains("teen")) return AGE_TEEN;
        if (l.contains("青年") || l.contains("成年") || l.contains("young") || l.contains("adult")) return AGE_YOUNG;
        return AGE_UNKNOWN;
    }

    /** 模板/角色里的 ageBucket 字符串 → 年龄段。 */
    public static int fromBucket(String bucket) {
        if (bucket == null) return AGE_UNKNOWN;
        switch (bucket) {
            case "child": return AGE_CHILD;
            case "teen": return AGE_TEEN;
            case "young": return AGE_YOUNG;
            case "middle": return AGE_MIDDLE;
            case "elder": return AGE_ELDER;
            default: return AGE_UNKNOWN;
        }
    }

    /** 年龄段 -> VoiceMetaStore 使用的 key（child/teen/young/middle/elder）。 */
    public static String bucketKey(int age) {
        switch (age) {
            case AGE_CHILD: return "child";
            case AGE_TEEN: return "teen";
            case AGE_YOUNG: return "young";
            case AGE_MIDDLE: return "middle";
            case AGE_ELDER: return "elder";
            default: return "";
        }
    }

    public static String bucketToLabel(int age, String gender) {
        boolean fem = "female".equals(gender);
        boolean male = "male".equals(gender);
        switch (age) {
            case AGE_CHILD: return fem ? "女童" : (male ? "男童" : "童声");
            case AGE_TEEN: return fem ? "女性少年" : (male ? "男性少年" : "少年");
            case AGE_YOUNG: return fem ? "女性青年" : (male ? "男性青年" : "青年");
            case AGE_MIDDLE: return fem ? "女性中年" : (male ? "男性中年" : "中年");
            case AGE_ELDER: return fem ? "女性老年" : (male ? "男性老年" : "老年");
            default: return "";
        }
    }

    /**
     * 两档年龄是否差得太远（禁止直接配对）。
     * 相邻档允许（少年↔青年、青年↔中年、中年↔老年），隔一档以上禁止（少年↔中年、少年↔老年、童↔青年…）。
     */
    public static boolean tooFar(int a, int b) {
        if (a < 0 || b < 0) return false;
        return Math.abs(a - b) >= 2;
    }

    private static boolean contains(String s, String... words) {
        for (String w : words) {
            if (s.contains(w)) return true;
        }
        return false;
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }
}
