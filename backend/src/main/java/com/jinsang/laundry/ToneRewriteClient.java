package com.jinsang.laundry;

interface ToneRewriteClient {
    boolean isAiConfigured();

    RewriteOutput rewrite(String rawText, String situation, String channel);

    record RewriteOutput(String firm, String gentle, String deescalate, String tip, String engine) {}
}
