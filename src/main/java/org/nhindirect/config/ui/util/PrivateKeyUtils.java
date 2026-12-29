package org.nhindirect.config.ui.util;

import java.io.IOException;
import java.security.PrivateKey;

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.nhindirect.config.model.utils.CertUtils;

/**
 * Utilities for private keys uploaded through the UI.
 */
public final class PrivateKeyUtils
{
	private PrivateKeyUtils()
	{
	}

	/**
	 * Creates a private key from an unencrypted PKCS8 structure.  The key algorithm is taken from the structure itself,
	 * so RSA, post-quantum and composite keys are all supported.
	 * @param pkcs8 DER encoded PKCS8 private key.
	 * @return The private key.
	 * @throws IOException Thrown if the data is not a PKCS8 private key or the algorithm is not supported.
	 */
	public static PrivateKey toPrivateKey(byte[] pkcs8) throws IOException
	{
		return new JcaPEMKeyConverter().setProvider(CertUtils.getJCEProviderName())
				.getPrivateKey(PrivateKeyInfo.getInstance(pkcs8));
	}
}
