package spend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Keeps the small credential files in the data folder safe at rest on Windows:
 *
 * <ul>
 *   <li><b>Folder lockdown.</b> Once, the app's own data folder and everything in it is restricted to the current
 *       Windows user, removing SYSTEM, Administrators and any other account. The user is granted full access
 *       in the same step, so this can never lock them out. A folder the user chose with the {@code data} setting
 *       may hold other things (it could be Documents), so there only the app's own files are restricted.</li>
 *   <li><b>Encrypted credentials.</b> The cloud model keys, the personal-agent token and the password of the phone link's key are wrapped with
 *       Windows DPAPI (CurrentUser), so a copy of the folder is useless on another machine or account. A
 *       wrapped value is {@code DPAPI1:} followed by base64. Encryption is verified before a file is
 *       replaced, so a half-working key store can never lose a credential, and anything that fails falls
 *       back to plain text, so nothing breaks where DPAPI is unavailable.</li>
 * </ul>
 *
 * <p>The database itself is not encrypted here (see docs/SECURITY.md; use BitLocker). Reads are cached by the
 * file's modification time, so the request path never starts a process; deleting a credential file still
 * takes effect at once, because existence is checked before the cache.
 */
public final class Secrets {
    private static final String PREFIX = "DPAPI1:";
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    /** The credential files the data folder may hold, relative to it. */
    private static final List<String> CREDENTIALS = List.of(
            "cloud-anthropic-key.txt", "cloud-openai-key.txt", "cloud-gemini-key.txt", "personal-agent-token.txt",
            "phone-link.secret"); // opens phone-link.p12, the phone link's private key
    /** What the app itself writes beside a database, wherever that is. */
    private static final Pattern OWN_FILE = Pattern.compile(
            "spend(-in)?\\.db(\\.bak|\\.before-restore\\.bak)?|cloud-[a-z]+-key\\.txt|personal-agent-token\\.txt|phone-link\\.(p12|secret)|phone-tokens\\.txt");
    /** Revealed values, keyed by path, valid while the file's modification time is unchanged. */
    private static final Map<Path, Object[]> cache = new ConcurrentHashMap<>();

    private Secrets() {}

    /** Whether a stored value is DPAPI-wrapped rather than plain text. */
    public static boolean wrapped(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    /**
     * Locks the data folder to the current user and encrypts any plain-text credential files in it. Safe to
     * call more than once and on every start; does the lockdown only once (a marker file), and never throws.
     */
    public static void harden(Path dataDir) {
        harden(dataDir, Settings.home().resolve("data"));
    }

    /** [own]: the one folder that is the app's alone, and so may be locked as a whole. */
    static void harden(Path dataDir, Path own) {
        if (dataDir == null) return;
        try {
            if (dataDir.toAbsolutePath().normalize().equals(own.toAbsolutePath().normalize())) lockFolder(dataDir);
            else lockFiles(dataDir);
            for (String name : CREDENTIALS) migrate(dataDir.resolve(name));
        } catch (Exception e) {
            System.out.println("Could not fully secure the data folder: " + e.getMessage());
        }
    }

    /** Restricts the folder and its contents to the current Windows user, once. */
    private static void lockFolder(Path dir) throws IOException, InterruptedException {
        if (!WINDOWS || !Files.isDirectory(dir)) return;
        Path marker = dir.resolve(".locked-down");
        if (Files.exists(marker)) return;
        String sid = currentUserSid();
        if (sid == null) return; // cannot identify the user; leave the folder as it is
        // Give the folder one rule - this user, full control, inheritable - and drop every inherited permission
        // (SYSTEM, Administrators, other users). The inheritable grant is what keeps the owner's access.
        boolean dirLocked = icacls(dir.toString(), "/inheritance:r", "/grant:r", "*" + sid + ":(OI)(CI)F", "/C", "/Q");
        // Everything already in the folder drops its own entries and inherits that one rule, so the owner keeps
        // access to every file. (A brand-new folder has nothing here yet; new files inherit the rule by themselves.)
        icacls(dir.toString() + "\\*", "/reset", "/T", "/C", "/Q");
        if (dirLocked) Files.writeString(marker, "The data folder is restricted to your Windows account.\n");
    }

    /** In a folder that is not the app's alone: its own files only, never the folder or anything else in it. */
    private static void lockFiles(Path dir) throws IOException, InterruptedException {
        if (!WINDOWS || !Files.isDirectory(dir)) return;
        List<Path> files;
        try (var all = Files.list(dir)) {
            files = all.filter(f -> OWN_FILE.matcher(f.getFileName().toString()).matches() && Files.isRegularFile(f)).toList();
        }
        String sid = files.isEmpty() ? null : currentUserSid();
        if (sid == null) return;
        for (Path f : files) icacls(f.toString(), "/inheritance:r", "/grant:r", "*" + sid + ":F", "/C", "/Q");
    }

    /** The current user's SID, or null. */
    private static String currentUserSid() {
        try {
            Process p = new ProcessBuilder("whoami", "/user", "/fo", "csv", "/nh").redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (!p.waitFor(10, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("S-1-[0-9-]+").matcher(out);
            return m.find() ? m.group() : null;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    private static boolean icacls(String... args) throws IOException, InterruptedException {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("icacls");
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroyForcibly(); return false; }
        return p.exitValue() == 0;
    }

    /** If the file holds a plain-text credential, replaces it with the wrapped form (no change to its value). */
    private static void migrate(Path file) throws IOException {
        if (!WINDOWS || !Files.isRegularFile(file)) return;
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        if (wrapped(raw.strip())) return;
        String value = raw.replace("\uFEFF", "").strip();
        if (value.isEmpty()) return;
        String sealed = protect(value);
        if (sealed != null) replace(file, sealed); // only if DPAPI worked and round-tripped
    }

    /**
     * The revealed value of a credential file, or null when it is missing or cannot be opened (so a feature
     * that needs it is simply off). Cached while the file is unchanged.
     */
    public static String readSecret(Path file) {
        try {
            if (file == null || !Files.exists(file)) { cache.remove(file); return null; }
            FileTime when = Files.getLastModifiedTime(file);
            Object[] hit = cache.get(file);
            if (hit != null && hit[0].equals(when)) return (String) hit[1];
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            String value = wrapped(raw.strip()) ? reveal(raw.strip()) : raw.replace("\uFEFF", "").strip();
            cache.put(file, new Object[] {when, value});
            return value;
        } catch (IOException | RuntimeException e) {
            cache.remove(file);
            return null; // fail closed: a credential that cannot be read is treated as absent
        }
    }

    /** Writes a credential, wrapped with DPAPI where available, readable only by the owner. */
    public static void writeSecret(Path file, String value) throws IOException {
        Files.createDirectories(file.getParent());
        String sealed = WINDOWS ? protect(value) : null;
        replace(file, sealed != null ? sealed : value);
    }

    private static void replace(Path file, String contents) throws IOException {
        Files.writeString(file, contents, StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException e) {
            // Windows: the folder's own permissions keep other accounts out.
        }
        cache.remove(file);
    }

    // ------------------------------------------------------------ DPAPI, through Windows PowerShell

    /** Wraps a value, returning {@code DPAPI1:}base64, or null if DPAPI is unavailable or the round-trip fails. */
    private static String protect(String value) {
        if (!WINDOWS) return null;
        String in = Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        String out = dpapi("Protect", in);
        if (out == null) return null;
        String stored = PREFIX + out;
        // Never replace a plain file with something this machine cannot open again.
        return value.equals(reveal(stored)) ? stored : null;
    }

    /** Unwraps a {@code DPAPI1:} value, or returns null if it cannot be opened (wrong machine/account, or damaged). */
    private static String reveal(String stored) {
        if (!wrapped(stored)) return stored;
        if (!WINDOWS) return null;
        String out = dpapi("Unprotect", stored.substring(PREFIX.length()));
        if (out == null) return null;
        try {
            return new String(Base64.getDecoder().decode(out), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Runs one DPAPI operation. The value is passed through the environment, never the command line. */
    private static String dpapi(String op, String base64In) {
        try {
            String script = "Add-Type -AssemblyName System.Security;"
                    + "$b=[Convert]::FromBase64String($env:SECRETS_IO);"
                    + "[Convert]::ToBase64String([System.Security.Cryptography.ProtectedData]::" + op
                    + "($b,$null,[System.Security.Cryptography.DataProtectionScope]::CurrentUser))";
            ProcessBuilder b = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script);
            b.environment().put("SECRETS_IO", base64In);
            b.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process p = b.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (!p.waitFor(12, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            return p.exitValue() == 0 && !out.isEmpty() ? out : null;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }
}
