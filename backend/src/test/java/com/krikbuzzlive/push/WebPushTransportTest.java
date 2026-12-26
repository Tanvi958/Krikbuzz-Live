package com.krikbuzzlive.push;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import org.bouncycastle.jce.interfaces.ECPrivateKey;
import org.bouncycastle.jce.interfaces.ECPublicKey;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.util.BigIntegers;
import org.junit.jupiter.api.Test;

class WebPushTransportTest {
    private static final String CHROME_ENDPOINT = "https://fcm.googleapis.com/fcm/send/test-subscription";

    @Test
    void preparesAnEncryptedVapidRequestWithoutCallingTheProvider() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC", new BouncyCastleProvider());
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var server = generator.generateKeyPair();
        var device = generator.generateKeyPair();
        var base64 = Base64.getUrlEncoder().withoutPadding();
        String publicKey = base64.encodeToString(((ECPublicKey) server.getPublic()).getQ().getEncoded(false));
        String privateKey = base64.encodeToString(BigIntegers.asUnsignedByteArray(32,
                ((ECPrivateKey) server.getPrivate()).getD()));
        String deviceKey = base64.encodeToString(((ECPublicKey) device.getPublic()).getQ().getEncoded(false));
        String deviceAuth = base64.encodeToString(new byte[16]);
        var transport = new WebPushTransport(publicKey, privateKey, "mailto:push@example.test");
        assertEquals(publicKey, transport.publicKey());
        assertTrue(transport.acceptsKeys(deviceKey, deviceAuth));
        assertFalse(transport.acceptsKeys(deviceKey, "invalid"));

        byte[] payload = "wicket test".getBytes(StandardCharsets.UTF_8);
        var subscription = new PushSubscriptionRepository.Subscription(1, CHROME_ENDPOINT, deviceKey, deviceAuth);
        var request = transport.prepareRequest(subscription, payload);
        assertEquals("POST", request.method());
        assertEquals(CHROME_ENDPOINT, request.uri().toString());
        assertEquals("60", request.headers().firstValue("TTL").orElseThrow());
        assertEquals("aes128gcm", request.headers().firstValue("Content-Encoding").orElseThrow());
        assertTrue(request.headers().firstValue("Authorization").orElseThrow().startsWith("vapid "));
        assertTrue(request.bodyPublisher().orElseThrow().contentLength() > payload.length);
    }

    @Test
    void pushIsOptionalAndDestinationsAreRestrictedToBrowserPushServices() {
        assertEquals("", new WebPushTransport("", "", "").publicKey());
        assertNotNull(WebPushTransport.allowedEndpoint(CHROME_ENDPOINT));
        assertNotNull(WebPushTransport.allowedEndpoint("https://updates.push.services.mozilla.com/wpush/v2/token"));
        assertNull(WebPushTransport.allowedEndpoint("http://fcm.googleapis.com/fcm/send/token"));
        assertNull(WebPushTransport.allowedEndpoint("https://example.com/push/token"));
        assertNull(WebPushTransport.allowedEndpoint("https://fcm.googleapis.com/other/path"));
    }
}
