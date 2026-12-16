package pro.sketchware.core.debug;

import android.content.Context;
import android.util.AtomicFile;

import androidx.annotation.NonNull;


import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import java.util.concurrent.TimeUnit;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;

/** The same private, non-backed-up identity is used for pairing and every later connection. */
final class RemoteAdbClient extends AbsAdbConnectionManager {
    private final PrivateKey privateKey;
    private final Certificate certificate;

    RemoteAdbClient(Context context) throws Exception {
        AtomicFile identity = new AtomicFile(new File(context.getNoBackupFilesDir(), "remote-adb-identity"));
        PrivateKey loadedKey = null;
        Certificate loadedCertificate = null;
        if (identity.getBaseFile().exists()) {
            try (DataInputStream input = new DataInputStream(identity.openRead())) {
                loadedKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(readBytes(input)));
                loadedCertificate = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new java.io.ByteArrayInputStream(readBytes(input)));
                checkCertificate(loadedCertificate);
            } catch (Exception broken) {
                // e.g. an identity made by an older version under the Arabic locale, whose dates were written
                // with Arabic digits ("Invalid date string"): throw it away and make a new one (pair again).
                android.util.Log.w("RemoteAdbClient", "Discarding unusable ADB identity", broken);
                loadedKey = null;
                loadedCertificate = null;
                identity.delete();
            }
        }
        if (loadedKey == null) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048, new SecureRandom());
            var pair = generator.generateKeyPair();
            loadedKey = pair.getPrivate();
            loadedCertificate = SelfSignedCertificate.create(pair, "Sketchware Pro Wireless Debugging");
            checkCertificate(loadedCertificate);
            FileOutputStream file = identity.startWrite();
            try {
                DataOutputStream output = new DataOutputStream(file);
                writeBytes(output, loadedKey.getEncoded());
                writeBytes(output, loadedCertificate.getEncoded());
                output.flush();
                identity.finishWrite(file);
            } catch (Exception error) {
                identity.failWrite(file);
                throw error;
            }
        }
        privateKey = loadedKey;
        certificate = loadedCertificate;
        // This is the minimum supported REMOTE version, not the version of the programming phone.
        setApi(30);
        setTimeout(15, TimeUnit.SECONDS);
        setThrowOnUnauthorised(true);
    }

    /**
     * For the plain TCP connection inside the phone (port 5555), which uses the old RSA authorisation: send the
     * public key so the phone can show "Allow debugging?", and wait for the user's answer.
     */
    void allowConfirmation(int seconds) {
        setThrowOnUnauthorised(false);
        setTimeout(seconds, TimeUnit.SECONDS);
    }

    /** Throws if the certificate's dates can't be read (and makes sure they are parsed now, not during pairing). */
    private static void checkCertificate(Certificate certificate) throws Exception {
        java.security.cert.X509Certificate x509 = (java.security.cert.X509Certificate) certificate;
        if (x509.getNotBefore() == null || x509.getNotAfter() == null) throw new IllegalStateException("No validity");
        x509.checkValidity(new Date());
        // Round trip through the platform parser, like the TLS stack does
        CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(x509.getEncoded()));
    }

    private static byte[] readBytes(DataInputStream input) throws java.io.IOException {
        int size = input.readInt();
        if (size <= 0 || size > 16384) throw new java.io.IOException("Invalid ADB identity");
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return bytes;
    }

    private static void writeBytes(DataOutputStream output, byte[] bytes) throws java.io.IOException {
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    @NonNull @Override protected PrivateKey getPrivateKey() { return privateKey; }
    @NonNull @Override protected Certificate getCertificate() { return certificate; }
    @NonNull @Override protected String getDeviceName() { return "SketchwarePro"; }
}
