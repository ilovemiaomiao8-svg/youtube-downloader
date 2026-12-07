package com.ytdl.youtube;

import com.google.gson.JsonObject;

/**
 * YouTube InnerTube client profiles ordered by reliability against GVS 403/PO-token enforcement.
 */
public enum ClientProfile {

    VISIONOS(
            "VISIONOS",
            "0.1",
            "101",
            "com.google.ios.youtube/1.0 (RealityDevice14,1; U; CPU visionOS 1_0 like Mac OS X;)",
            true
    ) {
        @Override
        protected void populateClient(JsonObject client) {
            // Minimal VISIONOS context avoids unnecessary fingerprint fields
        }
    },

    ANDROID(
            "ANDROID",
            "20.10.38",
            "3",
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            false
    ) {
        @Override
        protected void populateClient(JsonObject client) {
            client.addProperty("osName", "Android");
            client.addProperty("osVersion", "14");
            client.addProperty("androidSdkVersion", 34);
        }
    },

    IOS(
            "IOS",
            "20.10.4",
            "5",
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            false
    ) {
        @Override
        protected void populateClient(JsonObject client) {
            client.addProperty("deviceMake", "Apple");
            client.addProperty("deviceModel", "iPhone16,2");
            client.addProperty("osName", "iPhone");
            client.addProperty("osVersion", "18.3.2.22D82");
        }
    },

    ANDROID_VR(
            "ANDROID_VR",
            "1.71.26",
            "28",
            "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            true
    ) {
        @Override
        protected void populateClient(JsonObject client) {
            client.addProperty("deviceMake", "Oculus");
            client.addProperty("deviceModel", "Quest 3");
            client.addProperty("osName", "Android");
            client.addProperty("osVersion", "12L");
            client.addProperty("androidSdkVersion", 32);
        }
    };

    private final String clientName;
    private final String clientVersion;
    private final String clientId;
    private final String userAgent;
    private final boolean requiresVisitorData;

    ClientProfile(String clientName,
                  String clientVersion,
                  String clientId,
                  String userAgent,
                  boolean requiresVisitorData) {
        this.clientName = clientName;
        this.clientVersion = clientVersion;
        this.clientId = clientId;
        this.userAgent = userAgent;
        this.requiresVisitorData = requiresVisitorData;
    }

    public String getClientName() {
        return clientName;
    }

    public String getClientVersion() {
        return clientVersion;
    }

    public String getClientId() {
        return clientId;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public boolean isRequiresVisitorData() {
        return requiresVisitorData;
    }

    protected abstract void populateClient(JsonObject client);

    protected void populateContext(JsonObject context) {
        // Optional hook for subclasses
    }

    /**
     * Builds the InnerTube /youtubei/v1/visitor_id request payload.
     */
    public String buildVisitorIdRequestBody() {
        JsonObject client = new JsonObject();
        client.addProperty("clientName", clientName);
        client.addProperty("clientVersion", clientVersion);
        client.addProperty("hl", "en");
        client.addProperty("gl", "US");
        populateClient(client);

        JsonObject context = new JsonObject();
        context.add("client", client);

        JsonObject root = new JsonObject();
        root.add("context", context);
        return root.toString();
    }

    /**
     * Builds the InnerTube /youtubei/v1/player JSON request body for the given video ID.
     */
    public String buildPlayerRequestBody(String videoId) {
        return buildPlayerRequestBody(videoId, null);
    }

    /**
     * Builds the InnerTube /youtubei/v1/player JSON request body with optional visitorData.
     */
    public String buildPlayerRequestBody(String videoId, String visitorData) {
        JsonObject client = new JsonObject();
        client.addProperty("clientName", clientName);
        client.addProperty("clientVersion", clientVersion);
        client.addProperty("hl", "en");
        client.addProperty("gl", "US");
        if (visitorData != null && !visitorData.isEmpty()) {
            client.addProperty("visitorData", visitorData);
        }
        populateClient(client);

        JsonObject context = new JsonObject();
        context.add("client", client);
        populateContext(context);

        JsonObject root = new JsonObject();
        root.add("context", context);
        root.addProperty("videoId", videoId);
        root.addProperty("contentCheckOk", true);
        root.addProperty("racyCheckOk", true);
        return root.toString();
    }
}
