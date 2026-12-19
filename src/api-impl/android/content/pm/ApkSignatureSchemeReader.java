package android.content.pm;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads and verifies the signer certificates of an APK signed with APK Signature
 * Scheme v2 or v3 (the APK Signing Block before the ZIP central directory).
 *
 * Certificates are returned only when a signer's signature over its signed data is
 * valid for its public key, that key matches its first certificate, and the content
 * digest of the whole APK matches, so a signing block copied onto another APK is
 * refused. Rotation lineage (v3) and v4 are not read. Returns null when the APK has
 * no v2/v3 block or nothing verifies.
 */
final class ApkSignatureSchemeReader {
	private static final int V2_BLOCK_ID = 0x7109871a;
	private static final int V3_BLOCK_ID = 0xf05368c0;
	private static final long MAGIC_LO = 0x20676953204b5041L; // "APK Sig "
	private static final long MAGIC_HI = 0x3234206b636f6c42L; // "Block 42"
	private static final int CHUNK = 1024 * 1024;

	private ApkSignatureSchemeReader() {}

	static Certificate[] certificates(String apkPath) {
		try (RandomAccessFile f = new RandomAccessFile(apkPath, "r")) {
			Layout layout = Layout.of(f);
			if (layout == null)
				return null;
			ByteBuffer block = layout.signingBlock;
			ByteBuffer v2 = null, v3 = null;
			ByteBuffer pairs = slice(block, 8, block.capacity() - 24);
			while (pairs.remaining() >= 8) {
				long len = pairs.getLong();
				if (len < 4 || len > pairs.remaining())
					return null;
				int id = pairs.getInt();
				ByteBuffer value = take(pairs, (int)len - 4);
				if (id == V2_BLOCK_ID)
					v2 = value;
				else if (id == V3_BLOCK_ID)
					v3 = value;
			}
			Certificate[] certs = null;
			if (v2 != null)
				certs = verifySigners(f, layout, v2, false);
			if (certs == null && v3 != null)
				certs = verifySigners(f, layout, v3, true);
			return certs;
		} catch (Exception e) {
			System.err.println("ApkSignatureSchemeReader: " + apkPath + ": " + e);
			return null;
		}
	}

	/** Where the parts of the ZIP are, and the signing block itself. */
	private static final class Layout {
		long blockStart;
		long cdOffset;
		long cdSize;
		long eocdOffset;
		byte[] eocd;
		ByteBuffer signingBlock;

		static Layout of(RandomAccessFile f) throws IOException {
			long size = f.length();
			if (size < 22)
				return null;
			int tail = (int)Math.min(size, 22 + 0xffff);
			byte[] end = new byte[tail];
			f.seek(size - tail);
			f.readFully(end);
			ByteBuffer e = ByteBuffer.wrap(end).order(ByteOrder.LITTLE_ENDIAN);
			int eocdPos = -1;
			for (int i = tail - 22; i >= 0; i--) {
				if (e.getInt(i) == 0x06054b50 && (e.getShort(i + 20) & 0xffff) == tail - i - 22) {
					eocdPos = i;
					break;
				}
			}
			if (eocdPos < 0)
				return null;
			Layout l = new Layout();
			l.eocdOffset = size - tail + eocdPos;
			l.eocd = Arrays.copyOfRange(end, eocdPos, tail);
			l.cdSize = e.getInt(eocdPos + 12) & 0xffffffffL;
			l.cdOffset = e.getInt(eocdPos + 16) & 0xffffffffL;
			if (l.cdOffset + l.cdSize != l.eocdOffset || l.cdOffset < 32)
				return null;
			byte[] footer = new byte[24];
			f.seek(l.cdOffset - 24);
			f.readFully(footer);
			ByteBuffer ft = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN);
			if (ft.getLong(8) != MAGIC_LO || ft.getLong(16) != MAGIC_HI)
				return null;
			long blockSize = ft.getLong(0);
			if (blockSize < 24 || blockSize > Integer.MAX_VALUE - 8 || blockSize + 8 > l.cdOffset)
				return null;
			l.blockStart = l.cdOffset - blockSize - 8;
			byte[] block = new byte[(int)(blockSize + 8)];
			f.seek(l.blockStart);
			f.readFully(block);
			ByteBuffer b = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
			if (b.getLong(0) != blockSize)
				return null;
			l.signingBlock = b;
			return l;
		}
	}

	private static Certificate[] verifySigners(RandomAccessFile f, Layout layout, ByteBuffer value, boolean v3) throws Exception {
		ByteBuffer signers = lengthPrefixed(value);
		List<Certificate> all = new ArrayList<Certificate>();
		CertificateFactory cf = CertificateFactory.getInstance("X.509");
		while (signers.hasRemaining()) {
			ByteBuffer signer = lengthPrefixed(signers);
			ByteBuffer signedData = lengthPrefixed(signer);
			if (v3) {
				signer.getInt(); // minSdkVersion
				signer.getInt(); // maxSdkVersion
			}
			ByteBuffer signatures = lengthPrefixed(signer);
			byte[] publicKeyBytes = bytes(lengthPrefixed(signer));

			// Strongest signature we can check.
			int bestAlg = -1;
			byte[] bestSig = null;
			while (signatures.hasRemaining()) {
				ByteBuffer s = lengthPrefixed(signatures);
				int alg = s.getInt();
				byte[] sig = bytes(lengthPrefixed(s));
				if (jcaSignature(alg) != null && (bestAlg == -1 || strength(alg) > strength(bestAlg))) {
					bestAlg = alg;
					bestSig = sig;
				}
			}
			if (bestAlg == -1)
				return null;

			String keyAlg = keyAlgorithm(bestAlg);
			PublicKey key = KeyFactory.getInstance(keyAlg).generatePublic(new X509EncodedKeySpec(publicKeyBytes));
			java.security.Signature verifier = java.security.Signature.getInstance(jcaSignature(bestAlg));
			if (bestAlg == 0x0101 || bestAlg == 0x0102) {
				String md = bestAlg == 0x0101 ? "SHA-256" : "SHA-512";
				verifier.setParameter(new PSSParameterSpec(md, "MGF1", bestAlg == 0x0101 ? MGF1ParameterSpec.SHA256 : MGF1ParameterSpec.SHA512,
				                                           bestAlg == 0x0101 ? 32 : 64, 1));
			}
			verifier.initVerify(key);
			ByteBuffer sd = signedData.duplicate();
			verifier.update(bytes(sd));
			if (!verifier.verify(bestSig))
				return null;

			ByteBuffer digests = lengthPrefixed(signedData);
			ByteBuffer certificates = lengthPrefixed(signedData);
			byte[] expected = null;
			while (digests.hasRemaining()) {
				ByteBuffer d = lengthPrefixed(digests);
				int alg = d.getInt();
				byte[] digest = bytes(lengthPrefixed(d));
				if (alg == bestAlg)
					expected = digest;
			}
			if (expected == null)
				return null;
			List<Certificate> certs = new ArrayList<Certificate>();
			while (certificates.hasRemaining())
				certs.add(cf.generateCertificate(new ByteArrayInputStream(bytes(lengthPrefixed(certificates)))));
			if (certs.isEmpty() || !Arrays.equals(((X509Certificate)certs.get(0)).getPublicKey().getEncoded(), publicKeyBytes))
				return null;
			if (!Arrays.equals(contentDigest(f, layout, contentDigestAlgorithm(bestAlg)), expected))
				return null;
			all.add(certs.get(0));
		}
		return all.isEmpty() ? null : all.toArray(new Certificate[0]);
	}

	/** v2/v3 content digest: 1 MiB chunks of the entries, the central directory and the EOCD. */
	private static byte[] contentDigest(RandomAccessFile f, Layout l, String alg) throws Exception {
		MessageDigest top = MessageDigest.getInstance(alg);
		List<byte[]> chunkDigests = new ArrayList<byte[]>();
		MessageDigest md = MessageDigest.getInstance(alg);
		byte[] buf = new byte[CHUNK];
		long[][] sections = {{0, l.blockStart}, {l.cdOffset, l.cdOffset + l.cdSize}};
		for (long[] section : sections) {
			for (long pos = section[0]; pos < section[1]; pos += CHUNK) {
				int n = (int)Math.min(CHUNK, section[1] - pos);
				f.seek(pos);
				f.readFully(buf, 0, n);
				chunkDigests.add(chunkDigest(md, buf, n));
			}
		}
		byte[] eocd = l.eocd.clone();
		ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, (int)l.blockStart);
		for (int pos = 0; pos < eocd.length; pos += CHUNK) {
			int n = Math.min(CHUNK, eocd.length - pos);
			chunkDigests.add(chunkDigest(md, Arrays.copyOfRange(eocd, pos, pos + n), n));
		}
		top.update((byte)0x5a);
		top.update(le32(chunkDigests.size()));
		for (byte[] d : chunkDigests)
			top.update(d);
		return top.digest();
	}

	private static byte[] chunkDigest(MessageDigest md, byte[] data, int n) {
		md.reset();
		md.update((byte)0xa5);
		md.update(le32(n));
		md.update(data, 0, n);
		return md.digest();
	}

	private static byte[] le32(int v) {
		return new byte[] {(byte)v, (byte)(v >> 8), (byte)(v >> 16), (byte)(v >> 24)};
	}

	private static String jcaSignature(int alg) {
		switch (alg) {
			case 0x0101: return "SHA256withRSA/PSS";
			case 0x0102: return "SHA512withRSA/PSS";
			case 0x0103: return "SHA256withRSA";
			case 0x0104: return "SHA512withRSA";
			case 0x0201: return "SHA256withECDSA";
			case 0x0202: return "SHA512withECDSA";
			case 0x0301: return "SHA256withDSA";
			default: return null;
		}
	}

	private static String keyAlgorithm(int alg) {
		switch (alg >> 8) {
			case 0x01: return "RSA";
			case 0x02: return "EC";
			default: return "DSA";
		}
	}

	private static String contentDigestAlgorithm(int alg) {
		return (alg == 0x0102 || alg == 0x0104 || alg == 0x0202) ? "SHA-512" : "SHA-256";
	}

	private static int strength(int alg) {
		return contentDigestAlgorithm(alg).equals("SHA-512") ? 2 : 1;
	}

	private static ByteBuffer lengthPrefixed(ByteBuffer b) throws IOException {
		if (b.remaining() < 4)
			throw new IOException("truncated length");
		int len = b.getInt();
		if (len < 0 || len > b.remaining())
			throw new IOException("bad length " + len);
		return take(b, len);
	}

	private static ByteBuffer take(ByteBuffer b, int len) {
		ByteBuffer s = b.slice().order(ByteOrder.LITTLE_ENDIAN);
		s.limit(len);
		b.position(b.position() + len);
		return s;
	}

	private static ByteBuffer slice(ByteBuffer b, int from, int to) {
		ByteBuffer d = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		d.position(from);
		d.limit(to);
		return d.slice().order(ByteOrder.LITTLE_ENDIAN);
	}

	private static byte[] bytes(ByteBuffer b) {
		byte[] out = new byte[b.remaining()];
		b.get(out);
		return out;
	}
}
