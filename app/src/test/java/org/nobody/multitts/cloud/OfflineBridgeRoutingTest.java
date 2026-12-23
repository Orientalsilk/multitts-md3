package org.nobody.multitts.cloud;

import org.junit.Test;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * fix105：四家宿主内置离线引擎（微软离线/字节跳动/小米语音/百度离线）应被本管线接管（走宿主引擎桥直连），
 * 其它离线引擎、在线 JS、云引擎、直连内置引擎的归属保持不变。
 */
public class OfflineBridgeRoutingTest {

    private static Speaker spk(String id, String group, short type) {
        Speaker s = new Speaker();
        s.id = id;
        s.group = group;
        s.code = id;
        s.type = type;
        return s;
    }

    private static Engine eng(String code, String name) {
        Engine e = new Engine();
        e.code = code;
        e.name = name;
        return e;
    }

    @Test
    public void microsoftOfflineIsTakenOver() {
        Engine e = eng("microsoft", "MS");
        Speaker s = spk("microsoft_zh-CN-XiaoxiaoNeural", "microsoft", (short) 0);
        s.param = "Microsoft Xiaoxiao (Natural) - Chinese (Simplified, China)\nM$LICENSE";
        assertTrue(DirectTtsPipeline.isHostBridgeOfflineEngine(e, s));
        // 归属仍是「离线内置」而不是在线 JS（不能误吃在线 JS 的 20s 超时/健康熔断）
        assertFalse(DirectTtsPipeline.isOnlineJsEngineForTest(e, s));
    }

    @Test
    public void bytedanceOfflineTypeZeroIsTakenOverButTypeOneIsNot() {
        Engine e = eng("bytedance", "字节跳动");
        Speaker offline = spk("bytedance_BV001_24k", "bytedance", (short) 0);
        offline.param = "midu";
        assertTrue(DirectTtsPipeline.isHostBridgeOfflineEngine(e, offline));
        Speaker typeOne = spk("bytedance_BV001_24k", "bytedance", (short) 1);
        assertFalse(DirectTtsPipeline.isHostBridgeOfflineEngine(e, typeOne));
    }

    @Test
    public void xiaomiAndBdettsOfflineAreTakenOver() {
        assertTrue(DirectTtsPipeline.isHostBridgeOfflineEngine(eng("xiaomi", "小米语音"), spk("xinghe", "xiaomi", (short) 0)));
        assertTrue(DirectTtsPipeline.isHostBridgeOfflineEngine(eng("bdetts", "百度离线"), spk("bdetts_along", "bdetts", (short) 0)));
    }

    @Test
    public void otherEnginesKeepTheirOwnRouting() {
        // 在线 MS（带 HTTP URL）不走离线桥
        Engine msOnline = eng("microsoft", "MS");
        msOnline.url = "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1";
        assertFalse(DirectTtsPipeline.isHostBridgeOfflineEngine(msOnline, spk("microsoft_zh-CN-XiaoxiaoNeural", "microsoft", (short) 0)));
        // 通用本地引擎（sherpa/local）不在这四家范围内，保持原路
        assertFalse(DirectTtsPipeline.isHostBridgeOfflineEngine(eng("sherpa", "Sherpa"), spk("sherpa_zh", "local", (short) 0)));
        // 云端引擎与直连内置引擎归属不变
        Engine cloud = eng("huoshan", "火山");
        cloud.url = "wss://openspeech.bytedance.com/api/v1/tts/ws_binary";
        assertFalse(DirectTtsPipeline.isHostBridgeOfflineEngine(cloud, spk("huoshan_zh_female", "huoshan", (short) 1)));
        assertFalse(DirectTtsPipeline.isHostBridgeOfflineEngine(eng("edgetts", "Edge"), spk("edge_zh-CN-XiaoxiaoNeural", "edge", (short) 1)));
        assertFalse(DirectTtsPipeline.isHostBridgeOfflineEngine(null, null));
    }
}
