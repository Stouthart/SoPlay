package android.content;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public interface SharedPreferences {
    boolean contains(String key);
    boolean getBoolean(String key, boolean other);
    int getInt(String key, int other);
    long getLong(String key, long other);
    String getString(String key, String other);
    Editor edit();

    interface Editor {
        Editor putBoolean(String key, boolean value);
        Editor putInt(String key, int value);
        Editor putLong(String key, long value);
        Editor putString(String key, String value);
        Editor remove(String key);
        void apply();
    }

    class InMemory implements SharedPreferences, Editor {
        private final Map<String, Object> values = new ConcurrentHashMap<>();

        public boolean contains(String key) { return values.containsKey(key); }
        public boolean getBoolean(String key, boolean other) { return (boolean) values.getOrDefault(key, other); }
        public int getInt(String key, int other) { return (int) values.getOrDefault(key, other); }
        public long getLong(String key, long other) { return (long) values.getOrDefault(key, other); }
        public String getString(String key, String other) { return contains(key) ? (String) values.get(key) : other; }
        public Editor edit() { return this; }
        public Editor putBoolean(String key, boolean value) { return put(key, value); }
        public Editor putInt(String key, int value) { return put(key, value); }
        public Editor putLong(String key, long value) { return put(key, value); }
        public Editor putString(String key, String value) { return put(key, value); }
        public Editor remove(String key) { values.remove(key); return this; }
        public void apply() {}
        private Editor put(String key, Object value) { values.put(key, value); return this; }
    }
}
