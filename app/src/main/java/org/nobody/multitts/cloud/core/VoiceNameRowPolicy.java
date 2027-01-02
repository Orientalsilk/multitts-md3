package org.nobody.multitts.cloud.core;

import java.util.Objects;

/**
 * 音色名称库的纯行解析与同代号合并规则。
 */
public final class VoiceNameRowPolicy {

    public static final class Row {
        public final String platform;
        public final String name;
        public final String gender;
        public final String ageGroup;
        public final String tags;

        public Row(String platform, String name, String gender, String ageGroup, String tags) {
            this.platform = platform == null ? "" : platform;
            this.name = name == null ? "" : name;
            this.gender = gender == null ? "" : gender;
            this.ageGroup = ageGroup == null ? "" : ageGroup;
            this.tags = tags == null ? "" : tags;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Row)) return false;
            Row r = (Row) o;
            return Objects.equals(platform, r.platform) && Objects.equals(name, r.name)
                    && Objects.equals(gender, r.gender) && Objects.equals(ageGroup, r.ageGroup)
                    && Objects.equals(tags, r.tags);
        }

        @Override
        public int hashCode() {
            return Objects.hash(platform, name, gender, ageGroup, tags);
        }
    }

    private VoiceNameRowPolicy() {
    }

    /** 解析 "平台|代号|名|性别|年龄组|标签"；少于 3 列返回 null。 */
    public static Row parse(String row) {
        if (row == null) return null;
        String[] p = row.split("\\|", -1);
        if (p.length < 3) return null;
        return new Row(p[0], p[2],
                p.length > 3 ? p[3] : "",
                p.length > 4 ? p[4] : "",
                p.length > 5 ? p[5] : "");
    }

    /** 取平台与代号两列。 */
    public static String[] keyOf(String row) {
        int p1 = row.indexOf('|');
        int p2 = row.indexOf('|', p1 + 1);
        return new String[]{row.substring(0, p1), row.substring(p1 + 1, p2)};
    }

    /** 合并同代号多条记录：空字段互相补齐，非空且互斥返回 null。 */
    public static Row merge(Row a, Row b) {
        if (a == null) return b;
        if (b == null) return a;
        if (!a.name.equals(b.name) && !a.name.isEmpty() && !b.name.isEmpty()) return null;
        String name = a.name.isEmpty() ? b.name : a.name;
        if (!a.gender.isEmpty() && !b.gender.isEmpty() && !a.gender.equals(b.gender)) return null;
        String gender = a.gender.isEmpty() ? b.gender : a.gender;
        if (!a.ageGroup.isEmpty() && !b.ageGroup.isEmpty() && !a.ageGroup.equals(b.ageGroup)) return null;
        String ageGroup = a.ageGroup.isEmpty() ? b.ageGroup : a.ageGroup;
        String tags = a.tags.isEmpty() ? b.tags : a.tags;
        return new Row(a.platform.isEmpty() ? b.platform : a.platform, name, gender, ageGroup, tags);
    }
}
