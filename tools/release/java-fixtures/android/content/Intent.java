package android.content;

/** Only boolean extras needed by host policy tests; not an Android implementation. */
public final class Intent {
    private final java.util.Map<String, Boolean> extras = new java.util.HashMap<>();
    public Intent putExtra(String name, boolean value) { extras.put(name, value); return this; }
    public boolean getBooleanExtra(String name, boolean fallback) { return extras.getOrDefault(name, fallback); }
}
