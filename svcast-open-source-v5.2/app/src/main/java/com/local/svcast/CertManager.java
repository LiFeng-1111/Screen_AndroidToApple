package com.local.svcast;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Local PKI: a long-lived CA (installed once on the iPad) plus a server certificate
 * whose SAN carries the phone's current LAN IP, so moving between Wi-Fi networks only
 * requires re-issuing the leaf certificate, never reinstalling the CA profile.
 */
public class CertManager {
    private static final String CA_SUBJECT = "CN=SVCast Local CA, O=SVCast, C=CN";
    private static final char[] PASS = "svcast".toCharArray();

    private final File dir;
    private X509Certificate caCert;
    private PrivateKey caKey;
    private X509Certificate srvCert;
    private PrivateKey srvKey;
    private String srvIp;

    public CertManager(File dir) throws Exception {
        this.dir = dir;
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("cannot create " + dir);
        }
        loadOrCreateCa();
    }

    public synchronized String caPem() {
        StringBuilder sb = new StringBuilder();
        try {
            String b64 = android.util.Base64.encodeToString(caCert.getEncoded(),
                    android.util.Base64.NO_WRAP);
            sb.append("-----BEGIN CERTIFICATE-----\n");
            for (int i = 0; i < b64.length(); i += 64) {
                sb.append(b64, i, Math.min(i + 64, b64.length())).append('\n');
            }
            sb.append("-----END CERTIFICATE-----\n");
        } catch (Exception e) {
            return "";
        }
        return sb.toString();
    }

    public synchronized SSLContext serverContext(String ip) throws Exception {
        ensureServerCert(ip);
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("srv", srvKey, PASS,
                new java.security.cert.Certificate[]{srvCert, caCert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASS);
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, new SecureRandom());
        return sc;
    }

    private synchronized void ensureServerCert(String ip) throws Exception {
        if (srvCert != null && ip.equals(srvIp)) return;

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        long now = System.currentTimeMillis();
        Date nb = new Date(now - 86400000L);
        Date na = new Date(now + 365L * 86400000L);
        BigInteger serial = BigInteger.valueOf(now);

        X500Name issuer = new X500Name(CA_SUBJECT);
        X500Name subject = new X500Name("CN=" + ip + ", O=SVCast");
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                issuer, serial, nb, na, subject, kp.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(Extension.keyUsage, false,
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        builder.addExtension(Extension.extendedKeyUsage, false,
                new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName[]{
                new GeneralName(GeneralName.iPAddress, ip),
                new GeneralName(GeneralName.dNSName, "localhost")
        }));

        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(caKey);
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(builder.build(signer));

        srvKey = kp.getPrivate();
        srvCert = cert;
        srvIp = ip;

        write(new File(dir, "srv.key"), srvKey.getEncoded());
        write(new File(dir, "srv.crt"), cert.getEncoded());
        write(new File(dir, "srv.ip"), ip.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized int caBasicConstraints() {
        return caCert.getBasicConstraints();
    }

    public synchronized boolean[] caKeyUsage() {
        return caCert.getKeyUsage();
    }

    /** Configuration profile so Safari can install the CA in one tap. */
    public synchronized String caMobileConfig() {
        String b64;
        try {
            b64 = android.util.Base64.encodeToString(caCert.getEncoded(),
                    android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            b64 = "";
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" "
                + "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>"
                + "<key>PayloadContent</key><array><dict>"
                + "<key>PayloadCertificateFileName</key><string>svcast-ca.cer</string>"
                + "<key>PayloadContent</key><data>" + b64 + "</data>"
                + "<key>PayloadDescription</key><string>农场串流本地根证书</string>"
                + "<key>PayloadDisplayName</key><string>SVCast Local CA</string>"
                + "<key>PayloadIdentifier</key><string>com.local.svcast.ca</string>"
                + "<key>PayloadType</key><string>com.apple.security.root</string>"
                + "<key>PayloadUUID</key><string>6F1E9C2A-3B7D-4E5A-9C10-1A2B3C4D5E6F</string>"
                + "<key>PayloadVersion</key><integer>1</integer>"
                + "</dict></array>"
                + "<key>PayloadDisplayName</key><string>农场串流 本地证书</string>"
                + "<key>PayloadIdentifier</key><string>com.local.svcast.profile</string>"
                + "<key>PayloadType</key><string>Configuration</string>"
                + "<key>PayloadUUID</key><string>7A2F0D3B-4C8E-5F6B-AD21-2B3C4D5E6F70</string>"
                + "<key>PayloadVersion</key><integer>1</integer>"
                + "</dict></plist>";
    }

    private void loadOrCreateCa() throws Exception {
        File crt = new File(dir, "ca.crt");
        File key = new File(dir, "ca.key");
        if (crt.exists() && key.exists()) {
            try {
                caCert = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(read(crt)));
                caKey = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(read(key)));
                caCert.verify(caCert.getPublicKey());
                return;
            } catch (Exception ignored) {
                // fall through and regenerate
            }
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        long now = System.currentTimeMillis();
        Date nb = new Date(now - 86400000L);
        Date na = new Date(now + 3650L * 86400000L);
        X500Name name = new X500Name(CA_SUBJECT);
        JcaX509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), nb, na, name, kp.getPublic());
        b.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        b.addExtension(Extension.keyUsage, true,
                new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(b.build(signer));
        cert.verify(kp.getPublic());

        caKey = kp.getPrivate();
        caCert = cert;
        write(crt, cert.getEncoded());
        write(key, caKey.getEncoded());
    }

    private static void write(File f, byte[] data) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    private static byte[] read(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return buf;
    }
}
