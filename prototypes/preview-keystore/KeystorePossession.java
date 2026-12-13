package com.alroy.pointify.preview.keystore;

import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.util.regex.Pattern;

/** Proof of possession only. The official Key Attestation verifier must validate the key first. */
public final class KeystorePossession {
    private static final String DOMAIN = "pointify-preview-keystore-possession-v1\0";
    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private KeystorePossession() {}

    public static byte[] signedMessage(String challenge) {
        if (challenge == null || !CHALLENGE.matcher(challenge).matches()) {
            throw new IllegalArgumentException("Invalid scoped challenge");
        }
        return (DOMAIN + challenge).getBytes(StandardCharsets.US_ASCII);
    }

    public static boolean verifies(PublicKey verifiedKey, String scopedChallenge, byte[] signature)
            throws GeneralSecurityException {
        if (!(verifiedKey instanceof ECPublicKey key) || signature == null
                || signature.length < 8 || signature.length > 72) return false;
        AlgorithmParameters algorithm = AlgorithmParameters.getInstance("EC");
        algorithm.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec expected = algorithm.getParameterSpec(ECParameterSpec.class);
        ECParameterSpec actual = key.getParams();
        if (actual == null || !expected.getCurve().equals(actual.getCurve())
                || !expected.getGenerator().equals(actual.getGenerator())
                || !expected.getOrder().equals(actual.getOrder())
                || expected.getCofactor() != actual.getCofactor()) return false;
        try {
            Signature proof = Signature.getInstance("SHA256withECDSA");
            proof.initVerify(key);
            proof.update(signedMessage(scopedChallenge));
            return proof.verify(signature);
        } catch (IllegalArgumentException | java.security.SignatureException failure) {
            return false;
        }
    }
}
