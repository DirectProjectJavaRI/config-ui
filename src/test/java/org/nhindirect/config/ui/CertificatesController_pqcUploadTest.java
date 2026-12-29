package org.nhindirect.config.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.stream.Stream;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;

import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.nhind.config.rest.CertificateService;
import org.nhindirect.common.crypto.impl.BootstrappedKeyStoreProtectionManager;
import org.nhindirect.config.model.Certificate;
import org.nhindirect.config.model.utils.CertUtils;
import org.nhindirect.config.model.utils.CertUtils.CertContainer;
import org.nhindirect.config.ui.form.CertificateForm;
import org.nhindirect.config.ui.util.PrivateKeyType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.multipart.commons.CommonsMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.ui.ExtendedModelMap;

/**
 * Uploads post-quantum, composite and RSA (control) certificates with their private keys through the certificate
 * controller, in each supported private key file format.
 */
public class CertificatesController_pqcUploadTest
{
	private static final String FILE_PASSPHRASE = "file pass phrase";

	// a valid AES key length; the default configured pass phrase is not
	private static final String PROTECTION_PASSPHRASE = "thirtyTwoBytePassPhraseForAes256";

	private static KeyPair caKeyPair;

	@BeforeAll
	public static void setUpProvider() throws Exception
	{
		Security.addProvider(new BouncyCastleProvider());
		caKeyPair = KeyPairGenerator.getInstance("ML-DSA-65", "BC").generateKeyPair();
	}

	private static Stream<String> algorithms()
	{
		return Stream.of("RSA",
				"ML-DSA-44", "ML-DSA-65", "ML-DSA-87",
				"MLDSA65-ECDSA-P256-SHA512", "MLDSA65-ECDSA-P384-SHA512", "MLDSA65-Ed25519-SHA512",
				"ML-KEM-512", "ML-KEM-768", "ML-KEM-1024",
				"MLKEM768-X25519-SHA3-256", "MLKEM768-ECDH-P256-SHA3-256", "MLKEM768-ECDH-P384-SHA3-256");
	}

	private static Stream<Arguments> algorithmsAndKeyFormats()
	{
		return algorithms().flatMap(alg -> Stream.of(PrivateKeyType.PKCS8_UNPROTECT, PrivateKeyType.PKCS8_PASSPHRASE,
				PrivateKeyType.PKCS_12_UNPROTECTED, PrivateKeyType.PKCS_12_PASSPHRASE).map(type -> Arguments.of(alg, type)));
	}

	@ParameterizedTest
	@MethodSource("algorithmsAndKeyFormats")
	public void upload_withKeyProtection_storesWrappedKey(String alg, PrivateKeyType type) throws Exception
	{
		final BootstrappedKeyStoreProtectionManager keyManager = 
				new BootstrappedKeyStoreProtectionManager(PROTECTION_PASSPHRASE, PROTECTION_PASSPHRASE);
		final KeyPair keyPair = generateKeyPair(alg);
		final X509Certificate cert = createCert(keyPair);

		final CertContainer stored = CertUtils.toCertContainer(upload(keyManager, cert, keyPair, type).getData());

		assertEquals(cert, stored.getCert());
		assertNotNull(stored.getWrappedKeyData(), "private key was not wrapped");

		// unwrap the way the gateway does, using the algorithm of the public key
		final Key unwrapped = keyManager.unwrapWithSecretKey((SecretKey)keyManager.getPrivateKeyProtectionKey(),
				stored.getWrappedKeyData(), cert.getPublicKey().getAlgorithm(), Cipher.PRIVATE_KEY);
		assertArrayEquals(keyPair.getPrivate().getEncoded(), unwrapped.getEncoded());
	}

	@ParameterizedTest
	@MethodSource("algorithms")
	public void upload_pkcs8WithoutKeyProtection_storesPkcs12(String alg) throws Exception
	{
		final KeyPair keyPair = generateKeyPair(alg);
		final X509Certificate cert = createCert(keyPair);

		final CertContainer stored = CertUtils.toCertContainer(
				upload(null, cert, keyPair, PrivateKeyType.PKCS8_UNPROTECT).getData());

		assertEquals(cert, stored.getCert());
		assertNotNull(stored.getKey(), "private key missing");
		assertArrayEquals(keyPair.getPrivate().getEncoded(), stored.getKey().getEncoded());
	}

	@ParameterizedTest
	@MethodSource("algorithms")
	public void upload_alreadyWrappedKey_passedThroughUntouched(String alg) throws Exception
	{
		final KeyPair keyPair = generateKeyPair(alg);
		final X509Certificate cert = createCert(keyPair);

		// wrapped outside of the UI, as an operator would supply it
		final BootstrappedKeyStoreProtectionManager wrapper =
				new BootstrappedKeyStoreProtectionManager(PROTECTION_PASSPHRASE, PROTECTION_PASSPHRASE);
		final byte[] wrappedKey = wrapper.wrapWithSecretKey((SecretKey)wrapper.getPrivateKeyProtectionKey(), keyPair.getPrivate());

		// with and without a key manager, the UI must not use it for an already wrapped key
		for (BootstrappedKeyStoreProtectionManager keyManager : new BootstrappedKeyStoreProtectionManager[]
				{mock(BootstrappedKeyStoreProtectionManager.class), null})
		{
			final Certificate stored = upload(keyManager, cert, wrappedKey, PrivateKeyType.PKCS8_WRAPPED);

			assertArrayEquals(CertUtils.certAndWrappedKeyToRawByteFormat(wrappedKey, cert), stored.getData());
			assertArrayEquals(wrappedKey, CertUtils.toCertContainer(stored.getData()).getWrappedKeyData());
			if (keyManager != null)
				verifyNoInteractions(keyManager);
		}
	}

	private Certificate upload(BootstrappedKeyStoreProtectionManager keyManager, X509Certificate cert, KeyPair keyPair,
			PrivateKeyType type) throws Exception
	{
		final boolean pkcs12 = type == PrivateKeyType.PKCS_12_UNPROTECTED || type == PrivateKeyType.PKCS_12_PASSPHRASE;
		final boolean protectedFile = type == PrivateKeyType.PKCS8_PASSPHRASE || type == PrivateKeyType.PKCS_12_PASSPHRASE;

		if (pkcs12)
			return upload(keyManager, type, file("application/x-pkcs12", pkcs12(cert, keyPair, protectedFile ? FILE_PASSPHRASE : "")),
					null, protectedFile);

		return upload(keyManager, type, file("application/x-x509-ca-cert", cert.getEncoded()),
				file("application/octet-stream", pkcs8(keyPair, protectedFile)), protectedFile);
	}

	private Certificate upload(BootstrappedKeyStoreProtectionManager keyManager, X509Certificate cert, byte[] wrappedKey,
			PrivateKeyType type) throws Exception
	{
		return upload(keyManager, type, file("application/x-x509-ca-cert", cert.getEncoded()),
				file("application/octet-stream", wrappedKey), false);
	}

	private Certificate upload(BootstrappedKeyStoreProtectionManager keyManager, PrivateKeyType type,
			CommonsMultipartFile certFile, CommonsMultipartFile keyFile, boolean protectedFile) throws Exception
	{
		final CertificateService certService = mock(CertificateService.class);
		final CertificatesController controller = new CertificatesController();
		controller.setCertificateService(certService);
		ReflectionTestUtils.setField(controller, "keyManager", keyManager);

		final CertificateForm form = new CertificateForm();
		form.setStatus(org.nhindirect.config.model.EntityStatus.ENABLED);
		form.setPrivKeyType(type.toString());

		if (protectedFile)
			form.setKeyPassphrase(FILE_PASSPHRASE);
		form.setFileData(certFile);
		if (keyFile != null)
			form.setPrivKeyData(keyFile);

		controller.addCertificate(null, new MockHttpSession(), form, new ExtendedModelMap(), "newcertificate");

		final ArgumentCaptor<Certificate> stored = ArgumentCaptor.forClass(Certificate.class);
		verify(certService).addCertificate(stored.capture());
		return stored.getValue();
	}

	private static CommonsMultipartFile file(String contentType, byte[] content)
	{
		final CommonsMultipartFile file = mock(CommonsMultipartFile.class);
		when(file.getBytes()).thenReturn(content);
		when(file.getContentType()).thenReturn(contentType);
		when(file.getOriginalFilename()).thenReturn("file");
		when(file.getSize()).thenReturn((long)content.length);
		when(file.isEmpty()).thenReturn(content.length == 0);
		return file;
	}

	private static byte[] pkcs8(KeyPair keyPair, boolean encrypt) throws Exception
	{
		if (!encrypt)
			return keyPair.getPrivate().getEncoded();

		// PBES2 with AES-256, the form written by current OpenSSL
		return new JcaPKCS8Generator(keyPair.getPrivate(), new JceOpenSSLPKCS8EncryptorBuilder(NISTObjectIdentifiers.id_aes256_CBC)
				.setPRF(org.bouncycastle.openssl.PKCS8Generator.PRF_HMACSHA256).setProvider("BC")
				.setPassword(FILE_PASSPHRASE.toCharArray()).build()).generate().getContent();
	}

	private static byte[] pkcs12(X509Certificate cert, KeyPair keyPair, String passphrase) throws Exception
	{
		final KeyStore store = KeyStore.getInstance("PKCS12", "BC");
		store.load(null, null);
		store.setKeyEntry("privCert", keyPair.getPrivate(), passphrase.toCharArray(), new java.security.cert.Certificate[] {cert});

		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		store.store(out, passphrase.toCharArray());
		return out.toByteArray();
	}

	private static KeyPair generateKeyPair(String alg) throws Exception
	{
		final KeyPairGenerator generator = KeyPairGenerator.getInstance(alg, "BC");
		if (alg.equals("RSA"))
			generator.initialize(2048);
		return generator.generateKeyPair();
	}

	private static X509Certificate createCert(KeyPair subject) throws Exception
	{
		final Date notBefore = new Date((System.currentTimeMillis() / 1000 - 86400) * 1000);
		return new JcaX509CertificateConverter().setProvider("BC").getCertificate(new JcaX509v3CertificateBuilder(
				new X500Name("CN=PQC Test CA"), BigInteger.valueOf(System.nanoTime()), notBefore,
				new Date(notBefore.getTime() + 365L * 86400000L), new X500Name("CN=upload@pqc.test"), subject.getPublic())
				.build(new JcaContentSignerBuilder("ML-DSA-65").setProvider("BC").build(caKeyPair.getPrivate())));
	}
}
