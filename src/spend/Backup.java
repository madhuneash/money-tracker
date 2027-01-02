package spend;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * One file with all of this laptop's data, locked with a password of the owner's, to keep elsewhere or move to a new
 * laptop. Made like the phone's backup (Backup.kt), but the two apps keep different databases, so neither opens the other's.
 * File: MAGIC, salt (16), iv (12), then AES-256-GCM of each country's code and database.
 */
public final class Backup {
    public static final int LARGEST = 200 * 1024 * 1024;
    private static final byte[] MAGIC = "MTLAPTOP1".getBytes(StandardCharsets.US_ASCII), PHONE = "MTBACKUP1".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT = 16, IV = 12, ROUNDS = 600_000;

    private Backup() {}

    /** What is wrong with a new backup password, or null if it will do. The phone asks for the same. */
    public static String problem(String password) {
        if (password.length() < 10) return "Use at least 10 characters for the password.";
        if (password.chars().allMatch(Character::isDigit)) return "Use some letters in the password as well, not only digits.";
        if (password.chars().distinct().count() < 5) return "Use more different characters in the password.";
        return null;
    }

    public static byte[] seal(Map<String, byte[]> databases, String password) throws IOException {
        String wrong = problem(password);
        if (wrong != null) throw new IllegalArgumentException(wrong);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(plain);
        out.writeInt(databases.size());
        for (var e : databases.entrySet()) {
            out.writeUTF(e.getKey());
            out.writeInt(e.getValue().length);
            out.write(e.getValue());
        }
        byte[] salt = new byte[SALT], iv = new byte[IV];
        SecureRandom random = new SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(iv);
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.write(MAGIC);
        file.write(salt);
        file.write(iv);
        try {
            file.write(cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(plain.toByteArray()));
        } catch (GeneralSecurityException e) {
            throw new IOException("The backup could not be locked.", e);
        }
        return file.toByteArray();
    }

    public static Map<String, byte[]> open(byte[] file, String password) throws IOException {
        int head = MAGIC.length + SALT + IV;
        if (file.length > PHONE.length && Arrays.equals(Arrays.copyOf(file, PHONE.length), PHONE))
            throw new IllegalArgumentException("That is a backup of the phone app. Open it on the phone.");
        if (file.length <= head || !Arrays.equals(Arrays.copyOf(file, MAGIC.length), MAGIC))
            throw new IllegalArgumentException("That file is not a Money tracker backup.");
        byte[] plain;
        try {
            plain = cipher(Cipher.DECRYPT_MODE, password, Arrays.copyOfRange(file, MAGIC.length, MAGIC.length + SALT),
                    Arrays.copyOfRange(file, MAGIC.length + SALT, head)).doFinal(file, head, file.length - head);
        } catch (AEADBadTagException e) {
            throw new IllegalArgumentException("That password does not open this backup, or the file is damaged.");
        } catch (GeneralSecurityException e) {
            throw new IOException("The backup could not be opened.", e);
        }
        Map<String, byte[]> out = new LinkedHashMap<>();
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain));
        for (int n = in.readInt(); n > 0; n--) {
            String code = in.readUTF();
            out.put(code, in.readNBytes(in.readInt()));
        }
        return out;
    }

    private static Cipher cipher(int mode, String password, byte[] salt, byte[] iv) throws GeneralSecurityException {
        // The same letters typed on another keyboard can be stored differently; this makes them the same.
        PBEKeySpec spec = new PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, ROUNDS, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(MAGIC);
            return cipher;
        } finally {
            spec.clearPassword();
        }
    }
}
