package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/**
 * fix68 回归：外部人物表（book_roles.yaml）没有显式 age/voice 时，导入器不应把所有角色
 * 硬兜底成「青年」，否则 144 人挤进 2 个青年音色。
 *
 * 覆盖：
 *  1. 从 description + name 推断年龄段（老/病逝/少女/中年）；
 *  2. role_type 正确映射主配角（之前漏读 role_type 导致主角层级丢失）；
 *  3. group 若是「阵营」而非标准音色分组，effectiveGroup 按性别年龄重推；
 *  4. 推断不出的年龄保持空串（= 分配时全池打散），不再写死 young。
 */
public class BookRoleImportAgeTest {

    private static final String YAML =
            "roles:\n" +
            "- name: 老村长\n" +
            "  gender: 男\n" +
            "  group: 长乐乡核心班底\n" +
            "  role_type: 配角\n" +
            "  description: 长乐乡前任村长，主动退位让贤予秦寿。\n" +
            "- name: 秦叔宝\n" +
            "  gender: 男\n" +
            "  group: 主角及秦家核心\n" +
            "  role_type: 主角\n" +
            "  description: 体弱多病，临终前逝世。\n" +
            "- name: 钱老爷\n" +
            "  gender: 男\n" +
            "  group: 钱家\n" +
            "  role_type: 配角\n" +
            "  description: 体弱多病，临终前逝世。\n" +
            "- name: 小玉\n" +
            "  gender: 女\n" +
            "  group: 秦寿妻妾及红颜\n" +
            "  role_type: 核心配角\n" +
            "  description: 少女，秦寿的贴身侍女。\n" +
            "- name: 程掌柜\n" +
            "  gender: 男\n" +
            "  group: 商贾、外邦与反派势力\n" +
            "  role_type: 反派配角\n" +
            "  description: 中年商人，多次陷害秦寿。\n" +
            "- name: 何骞\n" +
            "  gender: 男\n" +
            "  group: 商贾、外邦与反派势力\n" +
            "  role_type: 反派配角\n" +
            "  description: 长安四大富商之一，多次陷害秦寿失败后家破人亡。\n" +
            "- name: 钱羽馨\n" +
            "  gender: 女\n" +
            "  group: 秦寿妻妾及红颜\n" +
            "  role_type: 主要角色\n" +
            "  description: 长安钱家大小姐，秦寿最初的未婚妻/正室之一。父死于江南后在长乐乡守孝。\n" +
            "- name: 钱夫人\n" +
            "  gender: 女\n" +
            "  group: 秦寿妻妾及红颜\n" +
            "  role_type: 重要配角\n" +
            "  description: 钱宇函之妻、钱羽馨之母，与卫国公夫人为表亲。\n";

    private static Map<String, BookRoleScanner.RoleCandidate> index() {
        List<BookRoleScanner.RoleCandidate> roles = BookRoleScanner.parseBookRolesText(YAML);
        Map<String, BookRoleScanner.RoleCandidate> m = new HashMap<>();
        for (BookRoleScanner.RoleCandidate r : roles) m.put(r.name, r);
        return m;
    }

    @Test
    public void parsesAllRoles() {
        assertEquals(8, index().size());
    }

    @Test
    public void infersAgeFromDescriptionAndName() {
        Map<String, BookRoleScanner.RoleCandidate> m = index();
        assertEquals("elder", m.get("老村长").ageGroup);   // 老X 名字前缀
        assertEquals("young", m.get("秦叔宝").ageGroup);   // 男女主角无显式 age 默认青年
        assertEquals("elder", m.get("钱老爷").ageGroup);   // 非主角临终/逝世 → 老年
        assertEquals("teen", m.get("小玉").ageGroup);      // 少女
        assertEquals("middle", m.get("程掌柜").ageGroup);  // 中年
    }

    @Test
    public void unknownAgeStaysEmptyInsteadOfYoung() {
        Map<String, BookRoleScanner.RoleCandidate> m = index();
        assertEquals("", m.get("何骞").ageGroup);
    }

    @Test
    public void mapsRoleTypeToTier() {
        Map<String, BookRoleScanner.RoleCandidate> m = index();
        assertEquals("male_lead", m.get("秦叔宝").roleTier); // 主角 + 男
        assertEquals("major", m.get("小玉").roleTier);       // 核心配角
        assertEquals("minor", m.get("程掌柜").roleTier);     // 反派配角
    }

    @Test
    public void factionGroupIsNotTreatedAsVoiceGroup() {
        Map<String, BookRoleScanner.RoleCandidate> m = index();
        assertEquals("male", m.get("老村长").gender);
        assertEquals("男性老年", m.get("老村长").effectiveGroup());
        assertEquals("女性少年", m.get("小玉").effectiveGroup());
    }

    /** fix80：亲属称谓（夫人/母亲/父亲）只出现在描述中时不代表本人中年；自身名字为称谓时仍可判中年。 */
    @Test
    public void kinTitleAloneDoesNotImplyMiddleAge() {
        Map<String, BookRoleScanner.RoleCandidate> m = index();
        assertEquals("", m.get("钱羽馨").ageGroup);
        assertEquals("middle", m.get("钱夫人").ageGroup);
    }

    /**
     * fix81：真实人物表的 relationships 项本身带冒号（「- 父:秦叔宝」「- 夫/未婚妻:秦寿」），
     * 旧解析把这类项当成新角色块的开头，导致本条角色的 description 被甩进「幽灵块」丢弃，
     * 描述里的年龄线索（临终/逝世/中年…）全部失效。此用例锁住该回归。
     */
    @Test
    public void relationshipItemsWithColonKeepDescription() {
        String yaml = "roles:\n"
                + "- name: 秦叔宝\n"
                + "  gender: 男\n"
                + "  group: 大唐重臣与将领\n"
                + "  role_type: 配角\n"
                + "  relationships:\n"
                + "  - 父:秦爱\n"
                + "  - 子:秦寿\n"
                + "  - 妻:贾蓉\n"
                + "  description: 体弱多病，临终前抱到长孙女秦瑶，后逝世。\n"
                + "- name: 钱羽馨\n"
                + "  gender: 女\n"
                + "  group: 秦寿妻妾及红颜\n"
                + "  role_type: 主要角色\n"
                + "  relationships:\n"
                + "  - 父:钱宇函\n"
                + "  - 母:钱夫人\n"
                + "  description: 长安钱家大小姐，秦寿最初的未婚妻之一。\n";
        List<BookRoleScanner.RoleCandidate> roles = BookRoleScanner.parseBookRolesText(yaml);
        assertEquals(2, roles.size());
        Map<String, BookRoleScanner.RoleCandidate> m = new HashMap<>();
        for (BookRoleScanner.RoleCandidate r : roles) m.put(r.name, r);
        // 描述能读到 → 临终/逝世 推出老年；描述丢失时这里会是空串
        assertEquals("elder", m.get("秦叔宝").ageGroup);
        // 描述里的「未婚妻」不代表中年，主要角色无年龄线索保持空
        assertEquals("", m.get("钱羽馨").ageGroup);
    }
}
