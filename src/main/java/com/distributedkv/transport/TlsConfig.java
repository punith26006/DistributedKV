package com.distributedkv.transport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManagerFactory;

/** Loads a PKCS12 node identity and an explicit PEM trust bundle from operator-mounted files. */
public final class TlsConfig {
    private static final String[] PROTOCOLS = {"TLSv1.3"};
    private final SSLContext context;

    private TlsConfig(SSLContext context) { this.context = context; }

    public static TlsConfig clientListener(Map<String, String> env) throws IOException {
        return required(env, "KV_CLIENT_TLS") ? load(env, "KV_CLIENT_TLS", true, false) : null;
    }

    public static TlsConfig clientTrust(Map<String, String> env) throws IOException {
        return required(env, "KV_CLIENT_TLS") ? load(env, "KV_CLIENT_TLS", false, true) : null;
    }

    public static TlsConfig peers(Map<String, String> env) throws IOException {
        return required(env, "KV_PEER_TLS") ? load(env, "KV_PEER_TLS", true, true) : null;
    }

    private static boolean required(Map<String, String> env, String prefix) {
        return switch (env.getOrDefault(prefix, "off")) {
            case "required" -> true;
            case "off" -> false;
            default -> throw new IllegalArgumentException(prefix + " must be off or required");
        };
    }

    private static TlsConfig load(Map<String, String> env, String prefix, boolean identity, boolean trust)
            throws IOException {
        char[] password = null;
        try {
            KeyManagerFactory keys = null;
            if (identity) {
                var store = KeyStore.getInstance("PKCS12");
                try (var passwordFile = Files.newInputStream(file(env, prefix + "_PASSWORD_FILE"))) {
                    var bytes = passwordFile.readNBytes(1025);
                    try {
                        if (bytes.length > 1024) throw new IOException("TLS password file exceeds its limit");
                        var decoded = java.nio.charset.StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes));
                        int end = decoded.limit();
                        while (end > 0 && (decoded.get(end - 1) == '\r' || decoded.get(end - 1) == '\n')) end--;
                        password = new char[end];
                        decoded.get(password);
                        if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
                        if (password.length == 0) throw new IOException("TLS password file is empty");
                    } finally { Arrays.fill(bytes, (byte) 0); }
                }
                try (var input = Files.newInputStream(file(env, prefix + "_KEYSTORE"))) { store.load(input, password); }
                int keyEntries = 0;
                for (var names = store.aliases(); names.hasMoreElements();) {
                    if (store.entryInstanceOf(names.nextElement(), KeyStore.PrivateKeyEntry.class)) keyEntries++;
                }
                if (keyEntries != 1) throw new IOException("TLS identity store needs exactly one key entry");
                keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                keys.init(store, password);
            }
            TrustManagerFactory roots = null;
            if (trust) {
                var store = KeyStore.getInstance(KeyStore.getDefaultType());
                store.load(null, null);
                try (var input = Files.newInputStream(file(env, prefix + "_CA_FILE"))) {
                    var certificates = CertificateFactory.getInstance("X.509").generateCertificates(input);
                    if (certificates.isEmpty()) throw new IOException("TLS trust bundle is empty");
                    int index = 0;
                    for (var certificate : certificates) store.setCertificateEntry("anchor-" + index++, certificate);
                }
                roots = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                roots.init(store);
            }
            var result = SSLContext.getInstance("TLS");
            result.init(keys == null ? null : keys.getKeyManagers(), roots == null ? null : roots.getTrustManagers(), null);
            return new TlsConfig(result);
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot initialize " + prefix + " configuration", e);
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    private static Path file(Map<String, String> env, String key) throws IOException {
        String path = env.get(key);
        if (path == null || path.isBlank()) throw new IOException("Missing " + key);
        return Path.of(path);
    }

    public SSLEngine serverEngine(boolean mutual) {
        var engine = context.createSSLEngine();
        engine.setUseClientMode(false);
        engine.setEnabledProtocols(PROTOCOLS);
        engine.setNeedClientAuth(mutual);
        return engine;
    }

    public SSLEngine clientEngine(String host, int port) {
        var engine = context.createSSLEngine(host, port);
        engine.setUseClientMode(true);
        var parameters = engine.getSSLParameters();
        parameters.setProtocols(PROTOCOLS);
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        engine.setSSLParameters(parameters);
        return engine;
    }
}
