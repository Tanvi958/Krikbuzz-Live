package com.krikbuzzlive.push;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Security;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import nl.martijndwars.webpush.AbstractPushService;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.jose4j.lang.JoseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class WebPushTransport {
    private static final Logger log = LoggerFactory.getLogger(WebPushTransport.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final int WICKET_TTL_SECONDS = 60;

    private final HttpClient httpClient;
    private final PushRequestEncoder encoder;
    private final String publicKey;

    WebPushTransport(
            @Value("${krikbuzz.push.public-key:}") String publicKey,
            @Value("${krikbuzz.push.private-key:}") String privateKey,
            @Value("${krikbuzz.push.subject:}") String subject
    ) {
        String key = publicKey.strip();
        PushRequestEncoder configured = null;
        if (!key.isEmpty() || !privateKey.isBlank() || !subject.isBlank()) {
            try {
                if (!validSubject(subject) || !hasDecodedLength(key, 65) || !hasDecodedLength(privateKey.strip(), 32)) {
                    throw new IllegalArgumentException("Invalid VAPID settings");
                }
                if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                    Security.addProvider(new BouncyCastleProvider());
                }
                var signKey = Utils.loadPrivateKey(privateKey.strip());
                var verifyKey = Utils.loadPublicKey(key);
                if (!Utils.verifyKeyPair(signKey, verifyKey)) throw new IllegalArgumentException("VAPID key mismatch");
                configured = new PushRequestEncoder(new KeyPair(verifyKey, signKey), subject.strip());
            } catch (GeneralSecurityException | RuntimeException ex) {
                log.warn("Wicket alerts disabled. Check the VAPID key pair and contact URI.");
            }
        }
        this.publicKey = configured == null ? "" : key;
        this.encoder = configured;
        this.httpClient = configured == null ? null : HttpClient.newBuilder()
                .connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    String publicKey() {
        return publicKey;
    }

    boolean acceptsKeys(String p256dh, String auth) {
        if (!hasDecodedLength(p256dh, 65) || !hasDecodedLength(auth, 16)) return false;
        try {
            Utils.loadPublicKey(p256dh);
            return true;
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            return false;
        }
    }

    CompletableFuture<Integer> send(PushSubscriptionRepository.Subscription subscription, byte[] payload) {
        try {
            return httpClient.sendAsync(prepareRequest(subscription, payload),
                    HttpResponse.BodyHandlers.discarding()).thenApply(HttpResponse::statusCode);
        } catch (Exception ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    HttpRequest prepareRequest(PushSubscriptionRepository.Subscription subscription, byte[] payload)
            throws GeneralSecurityException, IOException, JoseException {
        URI endpoint = allowedEndpoint(subscription.endpoint());
        if (endpoint == null || encoder == null) throw new IllegalArgumentException("Push endpoint unavailable");
        var notification = new Notification(endpoint.toString(), subscription.p256dh(),
                subscription.auth(), payload, WICKET_TTL_SECONDS);
        var prepared = encoder.encode(notification);
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(TIMEOUT);
        prepared.getHeaders().forEach(request::header);
        return request.POST(HttpRequest.BodyPublishers.ofByteArray(prepared.getBody())).build();
    }

    private static final class PushRequestEncoder extends AbstractPushService<PushRequestEncoder> {
        private PushRequestEncoder(KeyPair keyPair, String subject) {
            super(keyPair, subject);
        }

        private nl.martijndwars.webpush.HttpRequest encode(Notification notification)
                throws GeneralSecurityException, IOException, JoseException {
            return prepareRequest(notification, Encoding.AES128GCM);
        }
    }

    static URI allowedEndpoint(String value) {
        if (value == null || value.length() > 2048) return null;
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            String path = uri.getRawPath();
            if (!"https".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null
                    || uri.getPort() != -1 || uri.getFragment() != null || path == null || path.length() < 2
                    || !value.equals(uri.toASCIIString())) return null;
            return switch (host) {
                case "fcm.googleapis.com" -> path.startsWith("/fcm/send/") ? uri : null;
                case "updates.push.services.mozilla.com" -> path.startsWith("/wpush/") ? uri : null;
                case "web.push.apple.com" -> uri;
                default -> host.endsWith(".notify.windows.com") ? uri : null;
            };
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean validSubject(String subject) {
        return subject.strip().matches("(mailto:[^\\s@]+@[^\\s@]+|https://[^\\s]+)");
    }

    private static boolean hasDecodedLength(String value, int length) {
        if (value == null || value.length() > 128) return false;
        try {
            return Base64.getUrlDecoder().decode(value).length == length;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
