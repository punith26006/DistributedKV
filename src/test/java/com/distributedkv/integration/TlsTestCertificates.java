package com.distributedkv.integration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Generates short-lived certificates for tests only, using the JDK's keytool. */
public final class TlsTestCertificates {
    private TlsTestCertificates() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: TlsTestCertificates OUTPUT_DIRECTORY");
        generate(Path.of(args[0]));
    }

    static void generate(Path root) throws Exception {
        Files.createDirectories(root);
        String password = UUID.randomUUID().toString();
        Path passwordFile = Files.writeString(root.resolve("password"), password);
        Path authority = root.resolve("authority.p12");
        Path ca = root.resolve("ca.pem");
        tool(passwordFile, "-genkeypair", "-alias", "authority", "-keystore", authority.toString(),
                "-dname", "CN=DistributedKV Test CA", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-ext", "bc=ca:true", "-ext", "ku=keyCertSign,cRLSign");
        tool(passwordFile, "-exportcert", "-alias", "authority", "-keystore", authority.toString(),
                "-rfc", "-file", ca.toString());
        for (String id : List.of("distributed-kv-0", "distributed-kv-1", "distributed-kv-2", "unapproved")) {
            var node = Files.createDirectory(root.resolve(id));
            var identity = node.resolve("identity.p12");
            var request = node.resolve("request.csr");
            var certificate = node.resolve("identity.pem");
            Files.copy(passwordFile, node.resolve("password"));
            Files.copy(ca, node.resolve("ca.pem"));
            tool(passwordFile, "-genkeypair", "-alias", "node", "-keystore", identity.toString(),
                    "-dname", "CN=" + id, "-keyalg", "RSA", "-keysize", "2048", "-validity", "2");
            if (id.equals("unapproved")) {
                tool(passwordFile, "-exportcert", "-alias", "node", "-keystore", identity.toString(),
                        "-rfc", "-file", root.resolve("untrusted.pem").toString());
            }
            tool(passwordFile, "-certreq", "-alias", "node", "-keystore", identity.toString(), "-file", request.toString());
            String names = "dns:" + id + ",dns:" + id + ".distributed-kv-peers"
                    + ",dns:" + id + ".distributed-kv-peers.distributed-kv.svc.cluster.local"
                    + ",ip:127.0.0.1,dns:localhost";
            if (id.equals("distributed-kv-0")) {
                names += ",dns:distributed-kv-client,dns:distributed-kv-client.distributed-kv.svc.cluster.local";
            }
            tool(passwordFile, "-gencert", "-alias", "authority", "-keystore", authority.toString(),
                    "-infile", request.toString(), "-outfile", certificate.toString(), "-rfc",
                    "-validity", "2", "-ext", "SAN=" + names, "-ext", "eku=serverAuth,clientAuth",
                    "-ext", "ku=digitalSignature,keyEncipherment");
            tool(passwordFile, "-importcert", "-alias", "authority", "-keystore", identity.toString(), "-file", ca.toString());
            tool(passwordFile, "-importcert", "-alias", "node", "-keystore", identity.toString(),
                    "-file", certificate.toString());
        }
    }

    private static void tool(Path passwordFile, String... arguments) throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", executable).toString()));
        command.addAll(List.of(arguments));
        command.addAll(List.of("-storepass:file", passwordFile.toString(), "-storetype", "PKCS12", "-noprompt"));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) throw new IOException("Test certificate generation timed out");
            if (process.exitValue() != 0) {
                throw new IOException("Test certificate generation failed: "
                        + new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
