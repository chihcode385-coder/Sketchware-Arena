package pro.sketchware.core.debug;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * Builds a self-signed X.509 v3 certificate (SHA256withRSA) by writing the DER by hand.
 * <p>
 * No date formatter is involved, so the validity dates are always ASCII digits whatever the device language
 * (SpongyCastle formats them with the default locale: with Arabic digits the certificate is unreadable,
 * "Invalid date string: bfab`eabagde...").
 */
final class SelfSignedCertificate {

    private static final byte[] SHA256_WITH_RSA = {0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b};
    private static final byte[] COMMON_NAME = {0x55, 0x04, 0x03};

    private SelfSignedCertificate() {
    }

    static Certificate create(KeyPair pair, String commonName) throws Exception {
        long now = System.currentTimeMillis();
        byte[] algorithm = sequence(oid(SHA256_WITH_RSA), new byte[]{0x05, 0x00});
        byte[] name = sequence(set(sequence(oid(COMMON_NAME), tlv(0x0c, commonName.getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = sequence(utcTime(now - 86_400_000L), utcTime(now + 10L * 365 * 86_400_000L));
        byte[] serial = tlv(0x02, new BigInteger(127, new SecureRandom()).add(BigInteger.ONE).toByteArray());
        byte[] version = tlv(0xa0, tlv(0x02, new byte[]{0x02}));
        byte[] tbs = sequence(version, serial, algorithm, name, validity, name, pair.getPublic().getEncoded());

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(tbs);
        byte[] signature = signer.sign();
        byte[] bitString = new byte[signature.length + 1];
        System.arraycopy(signature, 0, bitString, 1, signature.length);

        byte[] der = sequence(tbs, algorithm, tlv(0x03, bitString));
        return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    /** UTCTime "YYMMDDHHMMSSZ", digits written by hand (ASCII). */
    private static byte[] utcTime(long millis) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(millis);
        int[] parts = {c.get(Calendar.YEAR) % 100, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND)};
        byte[] text = new byte[13];
        for (int i = 0; i < parts.length; i++) {
            text[i * 2] = (byte) ('0' + parts[i] / 10);
            text[i * 2 + 1] = (byte) ('0' + parts[i] % 10);
        }
        text[12] = 'Z';
        return tlv(0x17, text);
    }

    private static byte[] oid(byte[] encoded) {
        return tlv(0x06, encoded);
    }

    private static byte[] sequence(byte[]... items) {
        return tlv(0x30, concat(items));
    }

    private static byte[] set(byte[]... items) {
        return tlv(0x31, concat(items));
    }

    private static byte[] concat(byte[]... items) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] item : items) out.write(item, 0, item.length);
        return out.toByteArray();
    }

    private static byte[] tlv(int tag, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int length = value.length;
        if (length < 0x80) {
            out.write(length);
        } else if (length < 0x100) {
            out.write(0x81);
            out.write(length);
        } else if (length < 0x10000) {
            out.write(0x82);
            out.write(length >> 8);
            out.write(length & 0xff);
        } else {
            out.write(0x83);
            out.write(length >> 16);
            out.write((length >> 8) & 0xff);
            out.write(length & 0xff);
        }
        out.write(value, 0, value.length);
        return out.toByteArray();
    }
}
