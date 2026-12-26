package server.admin;

import com.google.gson.JsonObject;

public final class FilePolicyFixture {
    public static void enable(int mib) {
        var policy = new JsonObject();
        policy.addProperty("FILE_BACKUP", 1);
        policy.addProperty("FILE_MB", mib);
        AdminPolicy.publish(policy);
    }

    public static void clear() { AdminPolicy.stop(); }
}
