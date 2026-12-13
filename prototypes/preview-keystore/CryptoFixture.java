package com.alroy.pointify.preview.keystore;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertStore;
import java.security.cert.CertificateFactory;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.PKIXCertPathBuilderResult;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Local subproof: actual published chain signatures and JCA possession, no live trust result. */
public final class CryptoFixture {
    private static final Path VECTOR = Path.of("testdata/tegu/sdk36/TEE_EC_2026_ROOT.pem");
    private static final String CHALLENGE = "A".repeat(43);

    public static void main(String[] args) throws Exception {
        Path upstream = Path.of(args[0]);
        var factory = CertificateFactory.getInstance("X.509");
        Set<TrustAnchor> anchors = new HashSet<>();
        String roots = Files.readString(upstream.resolve("roots.json")).replace("\\n", "\n");
        var matcher = Pattern.compile("-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", Pattern.DOTALL)
                .matcher(roots);
        while (matcher.find()) {
            var bytes = matcher.group().getBytes(StandardCharsets.US_ASCII);
            anchors.add(new TrustAnchor((X509Certificate) factory.generateCertificate(new ByteArrayInputStream(bytes)), null));
        }
        try (var pem = Files.newInputStream(upstream.resolve(VECTOR))) {
            var chain = factory.generateCertificates(pem).stream().map(X509Certificate.class::cast).toList();
            check(anchors.size() >= 2 && chain.size() >= 3);
            var selector = new X509CertSelector();
            selector.setCertificate(chain.get(0));
            var params = new PKIXBuilderParameters(anchors, selector);
            params.addCertStore(CertStore.getInstance("Collection", new CollectionCertStoreParameters(chain)));
            // Historical published fixture only. The real verifier requires fresh revocation.
            params.setDate(Date.from(Instant.ofEpochMilli(1771894563060L)));
            params.setRevocationEnabled(false);
            var result = (PKIXCertPathBuilderResult) CertPathBuilder.getInstance("PKIX").build(params);
            check(anchors.contains(result.getTrustAnchor()));
            check(result.getPublicKey().equals(chain.get(0).getPublicKey()));
            System.out.println("Published upstream Google-rooted chain: JCA path verified at fixture date (no live revocation assertion)");
        }
        var keys = KeyPairGenerator.getInstance("EC");
        keys.initialize(new ECGenParameterSpec("secp256r1"));
        var expected = keys.generateKeyPair();
        var signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(expected.getPrivate());
        signer.update(KeystorePossession.signedMessage(CHALLENGE));
        byte[] proof = signer.sign();
        check(KeystorePossession.verifies(expected.getPublic(), CHALLENGE, proof));
        check(!KeystorePossession.verifies(expected.getPublic(), "B".repeat(43), proof));
        check(!KeystorePossession.verifies(keys.generateKeyPair().getPublic(), CHALLENGE, proof));
        check(!KeystorePossession.verifies(expected.getPublic(), "invalid", proof));
        check(!KeystorePossession.verifies(expected.getPublic(), CHALLENGE, new byte[73]));
        var changed = proof.clone();
        changed[changed.length - 1] ^= 1;
        check(!KeystorePossession.verifies(expected.getPublic(), CHALLENGE, changed));
        System.out.println("JCA possession: genuine signature accepted; wrong challenge/key/signature/malformed input rejected");
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
}
