package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.RoleNameSanitizer;
import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 宿主角色库「体检医生」。
 *
 * <p>解决的问题：老版本写进 {@code O6.d.k} / {@code filesDir/roles.yaml} 的规则，可能
 * <ul>
 *   <li>regex 为空 → 宿主会把 name 当正则编译，名字里带 {@code *} 就抛 PatternSyntaxException；</li>
 *   <li>regex 本身是坏的（历史手写、外部工具生成）；</li>
 *   <li>name 是清洗前的脏名字（带括号注释、标点）。</li>
 * </ul>
 *
 * <p>处理原则：只做「把 regex 换成安全值」这一件事，绝不删除用户已有规则、不动音色绑定，
 * 改完立刻备份原文件，失败也只是保持原样。
 */
public final class HostRoleDoctor {

    private static final long CHECK_INTERVAL_MS = 10 * 60_000L;
    private static volatile long sLastCheckMs = 0L;
    private static volatile String sLastReport = "";

    private HostRoleDoctor() {
    }

    /** 进程内节流：10 分钟内最多体检一次，避免每次朗读都扫表。 */
    public static String ensureHealthy(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - sLastCheckMs < CHECK_INTERVAL_MS) return sLastReport;
        sLastCheckMs = now;
        String report = runOnce(ctx);
        sLastReport = report;
        return report;
    }

    public static String getLastReport() {
        return sLastReport;
    }

    public static String runOnce(Context ctx) {
        int live = 0;
        int fixedLive = 0;
        int fixedYaml = 0;
        try {
            Object[] r = repairLiveRules();
            live = (Integer) r[0];
            fixedLive = (Integer) r[1];
        } catch (Throwable ignored) {
        }
        try {
            if (ctx != null) fixedYaml = repairPersistedRolesYaml(ctx);
        } catch (Throwable ignored) {
        }
        if (live == 0 && fixedYaml == 0) return "";
        StringBuilder sb = new StringBuilder("角色库体检：共 ").append(live).append(" 条规则");
        if (fixedLive > 0) sb.append("，修复 ").append(fixedLive).append(" 条坏正则");
        if (fixedYaml > 0) sb.append("，修复 roles.yaml ").append(fixedYaml).append(" 条");
        if (fixedLive == 0 && fixedYaml == 0) sb.append("，全部正常");
        return sb.toString();
    }

    /** 统计宿主当前规则条数（角色管理表 O6.d.k）。 */
    public static int countRules() {
        try {
            Class<?> o6d = Class.forName("O6.d");
            Object list = o6d.getField("k").get(null);
            if (list instanceof List) return ((List<?>) list).size();
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /**
     * 修复内存中的规则：把空/坏 regex 换成 {@link Pattern#quote(String)} 安全值。
     *
     * @return {规则总数, 修复条数}
     */
    public static Object[] repairLiveRules() {
        int total = 0;
        int fixed = 0;
        try {
            Class<?> o6d = Class.forName("O6.d");
            Class<?> rrCls = Class.forName("org.nobody.multitts.tts.role.RoleRule");
            Object listObj = o6d.getField("k").get(null);
            if (!(listObj instanceof List)) return new Object[]{0, 0};
            List<?> list = (List<?>) listObj;
            java.lang.reflect.Field fName = rrCls.getField("name");
            java.lang.reflect.Field fRegex = rrCls.getField("regex");
            java.lang.reflect.Field fAbstract = rrCls.getField("isAbstract");
            java.lang.reflect.Method compileMethod = o6d.getMethod("c", rrCls);
            total = list.size();
            Iterator<?> it = list.iterator();
            while (it.hasNext()) {
                Object rr = it.next();
                if (rr == null) continue;
                String name = String.valueOf(fName.get(rr));
                String regex = (String) fRegex.get(rr);
                boolean isAbstract = false;
                try { isAbstract = fAbstract.getBoolean(rr); } catch (Throwable ignored) {}
                // fix130：旧版「一键补全模板」把男女主角写成了抽象角色规则；不删除角色条目，
                // 原地改成非抽象角色并清空宽泛正则，保留用户已选音色，同时不再自动抢台词。
                if (isAbstract && RoleTemplateHelper.isLeadCategoryName(name)) {
                    try { fAbstract.setBoolean(rr, false); } catch (Throwable ignored) {}
                    if (RoleTemplateHelper.isBuiltinTemplateBroadRegex(name, regex)) {
                        fRegex.set(rr, "");
                    }
                    try { compileMethod.invoke(null, rr); } catch (Throwable ignored) {}
                    fixed++;
                    continue;
                }
                // fix112：老版本内置抽象模板写进宿主的宽泛正则（少女/丫头/姑娘/他说道…）必须在宿主层清掉，
                // 宿主 O6.f.a 是对整句文本做 pattern.find，不区分说话人；清空后编译成字面角色名，不再误匹配正文。
                if (isAbstract && RoleTemplateHelper.isBuiltinTemplateBroadRegex(name, regex)) {
                    fRegex.set(rr, "");
                    try { compileMethod.invoke(null, rr); } catch (Throwable ignored) {}
                    fixed++;
                    continue;
                }
                String repaired = repair(regex, name);
                if (repaired == null) continue;
                fRegex.set(rr, repaired);
                fixed++;
            }
            if (fixed > 0) {
                // 宿主把合并正则缓存在 O6.d.d / O6.d.e，改完规则要让它重建；
                // 失败也不影响：下一次加载规则时会用新 regex 重新编译。
                try {
                    o6d.getMethod("d").invoke(null);
                } catch (Throwable ignored) {
                }
                try {
                    o6d.getMethod("k").invoke(null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return new Object[]{total, fixed};
    }

    /**
     * 修复 filesDir/roles.yaml：regex 为空或不可编译的行，改写成安全正则。
     * 改之前先备份成 roles.yaml.bak。
     */
    public static int repairPersistedRolesYaml(Context ctx) {
        if (ctx == null) return 0;
        File f = VoiceYaml.path(ctx, "roles.yaml");   // fix50：真实位置 files/voice/
        if (!f.exists() || f.length() <= 0) return 0;
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) lines.add(line);
        } catch (Throwable t) {
            return 0;
        }

        int fixed = RoleTemplateHelper.normalizeLegacyLeadAbstractRoleBlocks(lines);
        String currentName = "";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String t = line.trim();
            if (t.startsWith("- ")) {
                currentName = "";
            }
            if (t.startsWith("name:")) {
                currentName = unquote(t.substring(5).trim());
                continue;
            }
            if (!t.startsWith("regex:")) continue;
            String regex = unquote(t.substring(6).trim());
            int indent = 0;
            while (indent < line.length() && (line.charAt(indent) == ' ' || line.charAt(indent) == '\t')) indent++;
            if (RoleTemplateHelper.isBuiltinTemplateBroadRegex(currentName, regex)) {
                // fix112：清理 roles.yaml 里旧版内置抽象模板的宽泛正则
                lines.set(i, line.substring(0, indent) + "regex: \"\"");
                fixed++;
                continue;
            }
            if (RoleTemplateHelper.isBuiltinTemplateName(currentName) && (regex == null || regex.trim().isEmpty())) {
                // 内置模板允许空正则：宿主会按字面角色名编译，不要被 repair() 又包成 \Q...\E
                continue;
            }
            String repaired = repair(regex, currentName);
            if (repaired == null) continue;
            lines.set(i, line.substring(0, indent) + "regex: " + repaired);
            fixed++;
        }
        if (fixed == 0) return 0;
        try {
            File bak = new File(VoiceYaml.dir(ctx), "roles.yaml.bak");   // fix50
            copy(f, bak);
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            return 0;
        }
        return fixed;
    }

    /**
     * @return 需要改写的安全正则；null 表示这条规则本来就正常
     */
    private static String repair(String regex, String name) {
        if (RoleNameSanitizer.isCompilableRegex(regex)) return null;
        String safe = RoleNameSanitizer.sanitize(name);
        if (safe.isEmpty()) {
            String raw = name == null ? "" : name.trim();
            if (raw.isEmpty()) return null; // 名字也没有，交给宿主自己忽略
            return Pattern.quote(raw);
        }
        return Pattern.quote(safe);
    }

    private static String unquote(String s) {
        if (s == null) return "";
        String v = s.trim();
        if (v.length() >= 2) {
            char a = v.charAt(0);
            char b = v.charAt(v.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'')) {
                v = v.substring(1, v.length() - 1);
            }
        }
        return v;
    }

    private static void copy(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
