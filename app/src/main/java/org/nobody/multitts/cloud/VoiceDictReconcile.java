package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;

import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

import java.util.List;
import java.util.Map;

/**
 * fix45：打标的「词典核对」一路 —— 只认引擎 + 唯一 id，不认引擎显示名。
 *
 * <p>用户的判断是对的：打标的第一步就是拿词典核对「这条音色属于哪个引擎、唯一 id 是什么」，
 * 引擎显示名叫 `MS` 还是 `微软语音`、叫 `xfpeiyin` 还是 `讯飞配音` 都不该影响匹配。
 * 原来只有"采样出声"一条路，云端出不了音频就一条都标不上；讯飞配音那类名字里又没有声色词的，
 * 采样也没用。这里把核对做成独立一步：</p>
 *
 * <ol>
 *   <li>先查用户/内置词典（id → engine+code → 唯一 code → 中文名，逐级容错）；</li>
 *   <li>词典没有这条，就用引擎里真实的 speaker 元数据（性别 + 名称推断年龄 + 分组）**补一条**进去；</li>
 *   <li>把核对结果写回 {@link VoiceMetaStore}，来源记 {@code dict}，UI 显示「词典确认」。</li>
 * </ol>
 *
 * <p>全程不采样、不联网、不碰 UI 线程。</p>
 */
final class VoiceDictReconcile {

    private VoiceDictReconcile() {}

    static final class Result {
        int checked;
        int dictHits;
        int autoFilled;
        int metaWritten;
        int engineConflicts;
    }

    /**
     * @param vids   待核对的 voiceId
     * @param names  voiceId → 显示名（可空）
     * @param groups voiceId → 当前分组（可空）
     */
    static Result apply(Context ctx, List<String> vids, Map<String, String> names,
                        Map<String, String> groups) {
        Result r = new Result();
        if (ctx == null || vids == null || vids.isEmpty()) return r;
        try {
            CustomVoiceDictStore.ensureLoaded(ctx);
        } catch (Throwable ignored) {
        }
        for (String vid : vids) {
            if (TextUtils.isEmpty(vid)) continue;
            r.checked++;
            String name = names != null ? names.get(vid) : "";
            String grp = groups != null ? groups.get(vid) : "";
            CustomVoiceDictStore.Entry hit = null;
            try {
                hit = CustomVoiceDictStore.lookupCached(vid, name);
            } catch (Throwable ignored) {
            }
            if (hit != null) {
                r.dictHits++;
            } else {
                hit = buildAndInject(vid, name, grp);
                if (hit != null) r.autoFilled++;
            }
            if (hit == null) continue;
            // fix49：引擎归属一律以宿主池子为准 —— 词典里那些"挂在 bdetts 下"的讯飞配音/火山翻译条目
            // 只是历史标错，命中后按宿主真实 engine 纠偏并落到 auto 层，下次就以对的为准。
            try {
                Engine host = VoiceProbeSampler.engineOf(vid);
                if (host != null && !TextUtils.isEmpty(host.code)
                        && !TextUtils.equals(host.code, hit.engine)) {
                    r.engineConflicts++;
                    Speaker sp = VoiceProbeSampler.speakerOf(host, vid);
                    String code = sp != null && !TextUtils.isEmpty(sp.code) ? sp.code : hit.code;
                    CustomVoiceDictStore.addAutoEntry(vid, host.code, code,
                            TextUtils.isEmpty(hit.name) ? name : hit.name,
                            hit.gender, hit.ageGroup, hit.groups, hit.tags);
                }
            } catch (Throwable ignored) {
            }
            if (writeMeta(ctx, vid, hit)) r.metaWritten++;
        }
        try {
            CustomVoiceDictStore.flushAuto(ctx);
        } catch (Throwable ignored) {
        }
        try {
            TtsDiagnostics.record("打标", "词典核对", "", "",
                    0L, true, "核对 " + r.checked + " · 词典命中 " + r.dictHits
                            + " · 自动补全 " + r.autoFilled + " · 引擎纠偏 " + r.engineConflicts
                            + " · 写回 " + r.metaWritten);
        } catch (Throwable ignored) {
        }
        return r;
    }

    /** 词典里没有这条 → 用引擎真实 speaker 元数据补一条（引擎 + 唯一 id 都对得上就算数）。 */
    private static CustomVoiceDictStore.Entry buildAndInject(String vid, String name, String grp) {
        try {
            Engine engine = VoiceProbeSampler.engineOf(vid);
            if (engine == null) return null;
            Speaker sp = VoiceProbeSampler.speakerOf(engine, vid);
            String code = sp != null && !TextUtils.isEmpty(sp.code) ? sp.code
                    : CustomVoiceDictStore.stripIndexSuffix(vid);
            String nm = !TextUtils.isEmpty(name) ? name
                    : (sp != null && !TextUtils.isEmpty(sp.name) ? sp.name : vid);
            String dbGender = "";
            if (sp != null) {
                dbGender = sp.gender == 1 ? "male" : (sp.gender == 2 ? "female" : "");
            }
            VoiceAgeGender.Info vg = VoiceAgeGender.resolve(nm, vid, grp, dbGender);
            String gender = !TextUtils.isEmpty(vg.gender) ? vg.gender : dbGender;
            String age = vg.hasAge() ? VoiceAgeGender.bucketKey(vg.age) : "";
            if (TextUtils.isEmpty(gender) && TextUtils.isEmpty(age) && TextUtils.isEmpty(grp)) {
                return null;
            }
            CustomVoiceDictStore.addAutoEntry(vid, engine.code, code, nm, gender, age, grp, "");
            return CustomVoiceDictStore.lookupCached(vid, nm);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unused")
    private static boolean writeMeta(Context ctx, String vid, CustomVoiceDictStore.Entry e) {
        String gender = e.gender;
        String age = e.ageGroup;
        if (TextUtils.isEmpty(gender) && TextUtils.isEmpty(age)) return false;
        try {
            return VoiceMetaStore.setDictMetaIfChanged(ctx, vid, gender, age);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
