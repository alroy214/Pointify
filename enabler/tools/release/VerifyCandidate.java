import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Same SDK verifier API and signer policy as the existing Pointify Main publisher. */
class VerifyCandidate {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[1].matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Expected APK and public SHA-256 pin");
        }
        var result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        if (!result.isVerified()) {
            throw new SecurityException("APK signature verification failed: " + result.getErrors());
        }
        var signers = result.getSignerCertificates();
        if (signers.size() != 1 || result.isVerifiedUsingV31Scheme()) {
            throw new SecurityException("Expected a single non-rotated signer");
        }
        var actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(signers.get(0).getEncoded()));
        if (!actual.equalsIgnoreCase(args[1])) {
            throw new SecurityException("APK signing certificate pin mismatch");
        }
        System.out.println("Verified single pinned certificate: " + actual);
    }
}
