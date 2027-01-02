package org.nobody.multitts.cloud.core;

/**
 * voice_pool.yaml 中 VoiceItem 块的纯文本编解码。
 *
 * <p>按顶层分组标题与 {@code "- "} 条目切分块，保留其他块与原始缩进结构；
 * 删除单个音色只影响其自己的块，避免整份 YAML 重新序列化造成格式/注释丢失。</p>
 */
public final class VoicePoolYamlCodec {

    private VoicePoolYamlCodec() {
    }

    /** 从 voice_pool.yaml 文本中移除 value 等于 voiceId 的 VoiceItem 块；无匹配时原样返回。 */
    public static String removeVoiceByValue(String yaml, String voiceId) {
        if (yaml == null || yaml.isEmpty() || voiceId == null || voiceId.trim().isEmpty()) return yaml;
        String vid = voiceId.trim();
        String[] lines = yaml.split("\n", -1);
        StringBuilder out = new StringBuilder(yaml.length());
        StringBuilder block = new StringBuilder();
        boolean inBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean itemStart = line.startsWith("- ");
            // 顶层分组名（如「男性中年:」）不能被算进上一条 VoiceItem 的块里，否则删一条会连带删掉下一组标题
            boolean topLevel = !line.isEmpty()
                    && line.charAt(0) != ' ' && line.charAt(0) != '\t'
                    && !itemStart;
            if ((itemStart || topLevel) && inBlock) {
                String b = block.toString();
                if (!isMatchingVoiceBlock(b, vid)) out.append(b);
                block.setLength(0);
                inBlock = false;
            }
            if (itemStart) inBlock = true;
            if (inBlock) {
                block.append(line);
                if (i < lines.length - 1) block.append('\n');
            } else {
                out.append(line);
                if (i < lines.length - 1) out.append('\n');
            }
        }
        if (inBlock) {
            String b = block.toString();
            if (!isMatchingVoiceBlock(b, vid)) out.append(b);
        }
        return out.toString();
    }

    /** 块内是否存在 value 等于给定 voiceId 的条目（兼容单引号/双引号包裹）。 */
    public static boolean isMatchingVoiceBlock(String block, String vid) {
        if (block == null || block.isEmpty() || vid == null) return false;
        for (String l : block.split("\n")) {
            String t = l.trim();
            if (!t.startsWith("value:")) continue;
            String val = t.substring("value:".length()).trim();
            if (val.startsWith("\"")) val = val.substring(1);
            if (val.endsWith("\"")) val = val.substring(0, val.length() - 1);
            if (val.startsWith("'")) val = val.substring(1);
            if (val.endsWith("'")) val = val.substring(0, val.length() - 1);
            return vid.equals(val.trim());
        }
        return false;
    }
}
