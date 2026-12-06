package spend;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Settings you can change without touching the code. They are read from money-tracker.properties
 * in the app's home folder (copy config/money-tracker.example.properties to begin). A -D option given
 * before -jar wins over the file, so `java -Dport=8500 -jar spend.jar` still works.
 * See docs/CONFIGURATION.md.
 *
 * The home folder is the folder the app starts in (start.ps1 uses the project folder). When installed
 * with the Windows installer, the program folder is read-only, so home is %LOCALAPPDATA%\Money tracker:
 * your data, settings and keys stay in your own Windows account.
 */
public final class Settings {
    private static final Path HOME = home();
    private static final Properties FILE = load();

    private Settings() { }

    /** True when started from the installed app rather than from the project folder. */
    public static boolean installed() {
        return System.getProperty("jpackage.app-path") != null;
    }

    public static Path home() {
        if (HOME != null) return HOME;
        String local = System.getenv("LOCALAPPDATA");
        if (installed() && local != null) return Path.of(local, "Money tracker");
        return Path.of("").toAbsolutePath();
    }

    private static Properties load() {
        Properties p = new Properties();
        Path file = home().resolve(System.getProperty("settings", "money-tracker.properties"));
        if (Files.isRegularFile(file)) {
            try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(in);
            } catch (IOException e) {
                System.out.println("Could not read " + file + ": " + e.getMessage() + ". Using the defaults.");
            }
        }
        return p;
    }

    /** The -D option, else the settings file, else the default. */
    public static String get(String key, String fallback) {
        String v = System.getProperty(key);
        if (v == null) v = FILE.getProperty(key);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    public static int number(String key, int fallback) {
        try {
            return Integer.parseInt(get(key, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            System.out.println("Setting " + key + " is not a whole number; using " + fallback + ".");
            return fallback;
        }
    }

    /** A file setting; a relative path is taken from the home folder. */
    public static Path path(String key, String fallback) {
        return home().resolve(get(key, fallback));
    }

    /** Where the database lives; its folder also holds keys, tokens and backups. */
    public static Path dataFile() {
        return path("data", "data/spend.db");
    }
}
