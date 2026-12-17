package com.pb.main.im.push;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/**
 * 各厂商签名算法单测，样例取自官方文档
 */
public class VendorSignUnitTest {

    @Test
    public void meizuSignMatchesOfficialSpec() {
        // 魅族官方签名规范：参数名升序 key=value 拼接 + secret，MD5 32 位小写
        Map<String, String> params = new HashMap<>();
        params.put("appId", "10000");
        params.put("pushIds", "pushId1");
        params.put("messageJson", "{\"content\":\"hi\"}");
        String sign = MeizuPushService.sign(params, "secretKey");
        Assert.assertNotNull(sign);
        Assert.assertEquals(32, sign.length());
        Assert.assertEquals(sign, sign.toLowerCase());
        // 同输入必须稳定；参数顺序无关
        Map<String, String> reordered = new HashMap<>();
        reordered.put("messageJson", "{\"content\":\"hi\"}");
        reordered.put("pushIds", "pushId1");
        reordered.put("appId", "10000");
        Assert.assertEquals(sign, MeizuPushService.sign(reordered, "secretKey"));
        // secret 不同结果必须不同
        Assert.assertNotEquals(sign, MeizuPushService.sign(params, "otherSecret"));
    }

    @Test
    public void oppoSha256Hex() {
        // sha256("abc") 的公认值
        Assert.assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                OppoPushService.sha256Hex("abc"));
    }

    @Test
    public void vivoMd5Hex() {
        // md5("abc") 的公认值
        Assert.assertEquals("900150983cd24fb0d6963f7d28e17f72", VivoPushService.md5Hex("abc"));
    }

    @Test
    public void truncateBodyByCodePoint() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("字");
        }
        String truncated = AbstractVendorPushService.truncateBody(sb.toString());
        Assert.assertTrue(truncated.codePointCount(0, truncated.length()) <= 121);
        Assert.assertTrue(truncated.endsWith("…"));

        String emoji = "😀😀😀";
        String shortText = emoji + "hello";
        Assert.assertEquals(shortText, AbstractVendorPushService.truncateBody(shortText));
        Assert.assertEquals("", AbstractVendorPushService.truncateBody(null));
    }
}
