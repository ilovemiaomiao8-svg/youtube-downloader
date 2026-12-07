package com.ytdl.youtube;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ClientProfileTest {

    @Test
    public void testVisionOsIsPrimaryAndInjectsVisitorData() {
        assertEquals(ClientProfile.VISIONOS, ClientProfile.values()[0]);
        assertTrue(ClientProfile.VISIONOS.isRequiresVisitorData());

        String body = ClientProfile.VISIONOS.buildPlayerRequestBody("aBcDeFgHiJk", "TEST_VISITOR_TOKEN");
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        assertEquals("aBcDeFgHiJk", root.get("videoId").getAsString());

        JsonObject client = root.getAsJsonObject("context").getAsJsonObject("client");
        assertEquals("VISIONOS", client.get("clientName").getAsString());
        assertEquals("0.1", client.get("clientVersion").getAsString());
        assertEquals("TEST_VISITOR_TOKEN", client.get("visitorData").getAsString());
    }

    @Test
    public void testVisitorIdRequestPayload() {
        String body = ClientProfile.VISIONOS.buildVisitorIdRequestBody();
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        JsonObject client = root.getAsJsonObject("context").getAsJsonObject("client");
        assertEquals("VISIONOS", client.get("clientName").getAsString());
    }
}
