package android.media;

import java.util.HashMap;
import java.util.Map;

public final class MediaFormat {
    private final Map<String, Object> values = new HashMap<>();

    public String getString(String key) { return (String) values.get(key); }
    public int getInteger(String key) { return (int) values.get(key); }
    public int getInteger(String key, int other) { return (int) values.getOrDefault(key, other); }
    public void setString(String key, String value) { values.put(key, value); }
    public void setInteger(String key, int value) { values.put(key, value); }
}
