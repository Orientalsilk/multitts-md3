package org.nobody.multitts.cloud;

import android.content.Context;
import org.nobody.multitts.tts.speaker.Speaker;

/**
 * 绕过宿主 riObj 全局锁的纯 Java 并发直连内置在线引擎接口。
 */
interface DirectBuiltInTtsClient {
    void cancel();

    void synthesizeToSink(Context ctx, Speaker speaker, float speed, float pitch, float volume,
                          String text, CloudAiTtsEngine.DirectSink sink);
}
