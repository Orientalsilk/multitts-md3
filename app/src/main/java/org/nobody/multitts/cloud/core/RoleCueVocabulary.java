package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 角色扫描与对白归属共用的性别/年龄台词线索词表（纯 Java）。
 * 从 BookRoleScanner 迁出，确保 core 层对白归属不反向依赖 Android 扫描器。
 */
public final class RoleCueVocabulary {

    public static final Set<String> FEMALE_CUES = unmodifiable(
            "她", "女", "娘", "母", "妇", "姑娘", "少女", "小姐", "丫鬟",
            "婢女", "夫人", "姨", "姐", "妹", "婆", "妃", "公主", "皇后", "未婚妻", "妻", "妻子",
            "女子", "女人", "女生", "美妇", "老妇", "大娘", "大婶", "嫂", "奶");
    public static final Set<String> MALE_CUES = unmodifiable(
            "他", "男", "爹", "父", "汉子", "少年", "青年", "男子", "男人",
            "公子", "少爷", "大叔", "大伯", "叔", "舅", "兄", "弟", "爷", "老头", "老者", "老爷",
            "大人", "将军", "掌柜", "小二", "和尚", "道士", "皇帝", "王爷", "太子", "男儿", "孩儿");
    public static final Set<String> CHILD_CUES = unmodifiable(
            "孩童", "小孩", "儿童", "娃娃", "奶娃", "幼童", "小丫头", "小男孩", "小女孩", "萌娃");
    public static final Set<String> TEEN_CUES = unmodifiable(
            "少女", "少年", "小姑娘", "小伙", "书生", "小丫鬟");
    public static final Set<String> MIDDLE_CUES = unmodifiable(
            "中年", "妇人", "妇女", "大娘", "大婶", "大叔", "大伯", "掌柜");
    public static final Set<String> ELDER_CUES = unmodifiable(
            "老者", "老人", "老头", "老妇", "老太太", "老汉", "爷爷", "奶奶", "婆婆", "老爷子", "太上", "年迈", "苍老", "白发");

    private RoleCueVocabulary() {
    }

    private static Set<String> unmodifiable(String... words) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(words)));
    }
}
