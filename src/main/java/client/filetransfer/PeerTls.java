package client.filetransfer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.Certificate;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x509.Time;
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;

/** A room-local server key and a client context scoped to one certificate from signaling. */
record PeerTls(SSLContext context, String fingerprint) {
    static PeerTls create() throws IOException {
        try {
            SecureRandom random = new SecureRandom();
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"), random);
            var keys = generator.generateKeyPair();
            var algorithm = new AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256);
            var subject = new X500Name("CN=Mini Meeting Room file peer");
            var structure = new V3TBSCertificateGenerator();
            structure.setSerialNumber(new ASN1Integer(new BigInteger(127, random).setBit(126)));
            structure.setIssuer(subject);
            structure.setSubject(subject);
            structure.setSignature(algorithm);
            structure.setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()));
            Instant now = Instant.now();
            structure.setStartDate(new Time(Date.from(now.minus(Duration.ofHours(1)))));
            structure.setEndDate(new Time(Date.from(now.plus(Duration.ofDays(7)))));
            var toSign = structure.generateTBSCertificate();
            var signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(keys.getPrivate(), random);
            signer.update(toSign.getEncoded("DER"));
            var encoded = new Certificate(toSign, algorithm, new DERBitString(signer.sign())).getEncoded("DER");
            var certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(encoded));

            var store = KeyStore.getInstance("PKCS12");
            char[] password = new char[0];
            store.load(null, password);
            store.setKeyEntry("peer", keys.getPrivate(), password, new X509Certificate[] {certificate});
            var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(store, password);
            var context = SSLContext.getInstance("TLSv1.3");
            context.init(managers.getKeyManagers(), null, random);
            return new PeerTls(context, HexFormat.of().formatHex(digest(certificate)));
        } catch (GeneralSecurityException failure) {
            throw new IOException("Không tạo được kết nối TLS trực tiếp.", failure);
        }
    }

    static SSLContext client(String fingerprint) throws IOException {
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}"))
            throw new IOException("Dấu vân tay TLS của máy gửi không hợp lệ.");
        byte[] expected = HexFormat.of().parseHex(fingerprint);
        var trust = new X509TrustManager() {
            @Override
            public void checkServerTrusted(X509Certificate[] chain, String type)
                    throws CertificateException {
                try {
                    if (chain == null || chain.length != 1
                            || !MessageDigest.isEqual(expected, digest(chain[0])))
                        throw new CertificateException("Peer certificate fingerprint mismatch");
                    chain[0].checkValidity();
                } catch (GeneralSecurityException failure) {
                    throw new CertificateException("Peer file certificate was not trusted", failure);
                }
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String type)
                    throws CertificateException {
                throw new CertificateException("Client authenticates with a file ticket");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            var context = SSLContext.getInstance("TLSv1.3");
            context.init(null, new TrustManager[] {trust}, null);
            return context;
        } catch (GeneralSecurityException failure) {
            throw new IOException("Không khởi tạo được TLS cho lượt tải trực tiếp.", failure);
        }
    }

    private static byte[] digest(X509Certificate certificate) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
    }
}
