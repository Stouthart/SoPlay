package android.content;

import android.media.AudioManager;
import java.io.File;
import java.util.HashMap;
import java.util.Map;

/** An app's own: its files in dir, its settings in memory. */
public class Context {
    public static final int MODE_PRIVATE = 0;
    public Context app = this;
    private final File dir;
    private final AudioManager audio = new AudioManager();
    private final Map<String, SharedPreferences> settings = new HashMap<>();

    public Context(File dir) { this.dir = dir; }
    public Context getApplicationContext() { return app; }
    public File getFilesDir() { return dir; }
    public File getNoBackupFilesDir() { return dir; }
    public int checkSelfPermission(String permission) { return 0; }
    public <T> T getSystemService(Class<T> service) { return service.cast(audio); }
    public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
        return settings.computeIfAbsent(name, n -> new SharedPreferences.InMemory());
    }
}
