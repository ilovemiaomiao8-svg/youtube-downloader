package com.ytdl.bilibili;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class BilibiliWbiSignerTest {

    @Test
    public void testDeriveMixinKeyOfficialVector() {
        String imgUrl = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png";
        String subUrl = "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png";
        String mixinKey = BilibiliWbiSigner.deriveMixinKeyFromUrls(imgUrl, subUrl);
        assertEquals("ea1db124af3c7062474693fa704f4ff8", mixinKey);
    }

    @Test
    public void testSignParamsSortingFilteringAndMd5() {
        String mixinKey = "ea1db124af3c7062474693fa704f4ff8";
        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("foo", "114");
        params.put("bar", "514");
        params.put("zab", "1919810!'()*");

        String signed = BilibiliWbiSigner.signParams(params, mixinKey, 1702204169L);
        String expectedBase = "bar=514&foo=114&wts=1702204169&zab=1919810";
        String expectedWrId = BilibiliWbiSigner.md5Hex(expectedBase + mixinKey);
        assertEquals(expectedBase + "&w_rid=" + expectedWrId, signed);
        assertTrue(signed.contains("w_rid="));
    }
}
