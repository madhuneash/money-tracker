package spend.statements;

import spend.*;
import spend.money.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.*;

/** Asks Enable Banking which UK banks it offers. Sends no account data and cannot touch any account. */
public final class BankCheck {
    public static void run(String applicationId, Path keyFile) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.enablebanking.com/aspsps?country=GB"))
                .header("Authorization", "Bearer " + token(applicationId, key(Files.readString(keyFile))))
                .GET().build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            System.out.println("Enable Banking replied " + response.statusCode() + ": " + response.body());
            return;
        }
        Map<?, ?> body = (Map<?, ?>) Json.parse(response.body());
        List<String> names = new ArrayList<>();
        for (Object o : (List<?>) body.get("aspsps")) names.add(String.valueOf(((Map<?, ?>) o).get("name")));
        System.out.println(names.size() + " UK banks offered" + (names.isEmpty() ? "." : ": " + String.join(", ", names)));
        for (String wanted : List.of("monzo", "hsbc"))
            System.out.println(wanted.toUpperCase(Locale.UK) + ": " +
                    (names.stream().anyMatch(n -> n.toLowerCase(Locale.UK).contains(wanted)) ? "listed" : "NOT listed"));
    }

    public static PrivateKey key(String pem) throws Exception {
        if (!pem.contains("BEGIN PRIVATE KEY"))
            throw new IllegalArgumentException("Expected a PKCS#8 key (-----BEGIN PRIVATE KEY-----).");
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[^-]+-----", ""));
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    public static String token(String applicationId, PrivateKey key) throws Exception {
        long now = Instant.now().getEpochSecond();
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String head = Json.write(Store.map("typ", "JWT", "alg", "RS256", "kid", applicationId));
        String claims = Json.write(Store.map("iss", "enablebanking.com", "aud", "api.enablebanking.com",
                "iat", now, "exp", now + 600));
        String unsigned = b64.encodeToString(head.getBytes(StandardCharsets.UTF_8)) + "."
                + b64.encodeToString(claims.getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        return unsigned + "." + b64.encodeToString(s.sign());
    }
}
