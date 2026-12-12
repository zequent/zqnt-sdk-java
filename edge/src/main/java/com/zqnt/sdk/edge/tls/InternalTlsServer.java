package com.zqnt.sdk.edge.tls;

import io.grpc.ServerCredentials;
import io.grpc.TlsServerCredentials;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * How an adapter serves the platform's commands inside an installation whose traffic is encrypted
 * (zqnt-core #820). With {@code ZQNT_INTERNAL_TLS=true} and its own certificate in
 * {@code ZQNT_INTERNAL_TLS_CERT} (key in {@code ZQNT_INTERNAL_TLS_KEY}, default {@code tls.key} next
 * to the certificate) the adapter serves its gRPC API over TLS on {@code ZQNT_INTERNAL_TLS_PORT}
 * (default 8443) and accepts only callers presenting a certificate from the installation's CA
 * ({@code ZQNT_INTERNAL_TLS_CA}): the core services. It registers {@code grpcs://host:port}, which
 * the platform dials over mutual TLS. {@code ZQNT_INTERNAL_TLS_REQUIRE=true} closes the plaintext
 * port. Without a certificate the adapter serves plaintext as before, even with internal TLS on
 * for its own calls into the platform.
 * <pre>{@code
 * InternalTlsServer tls = InternalTlsServer.fromEnv();
 * if (tls.enabled()) {
 *     Grpc.newServerBuilderForPort(tls.port(), tls.serverCredentials()).addService(service).build().start();
 * }
 * registerEndpoint(tls.advertisedEndpoint("grpc://my-adapter:9090"));
 * }</pre>
 */
public record InternalTlsServer(boolean enabled, Path certFile, Path keyFile, Path caFile, int port, boolean require) {

	public static final String CERT_ENV = "ZQNT_INTERNAL_TLS_CERT";
	public static final String KEY_ENV = "ZQNT_INTERNAL_TLS_KEY";
	public static final String PORT_ENV = "ZQNT_INTERNAL_TLS_PORT";
	public static final String REQUIRE_ENV = "ZQNT_INTERNAL_TLS_REQUIRE";
	public static final int DEFAULT_PORT = 8443;

	private static final Set<String> TRUE = Set.of("1", "true", "yes", "on");

	public static InternalTlsServer fromEnv() {
		return fromEnv(System::getenv);
	}

	/** {@link #fromEnv()} against another source of variables (tests, a loaded .env). */
	public static InternalTlsServer fromEnv(Function<String, String> env) {
		InternalTls client = InternalTls.fromEnv(env);
		String cert = blankToNull(env.apply(CERT_ENV));
		if (!client.enabled() || cert == null) {
			return new InternalTlsServer(false, null, null, client.caFile(), DEFAULT_PORT, false);
		}
		Path certFile = Path.of(cert);
		String key = blankToNull(env.apply(KEY_ENV));
		Path keyFile = key != null ? Path.of(key) : certFile.resolveSibling("tls.key");
		String port = blankToNull(env.apply(PORT_ENV));
		String require = blankToNull(env.apply(REQUIRE_ENV));
		return new InternalTlsServer(true, certFile, keyFile, client.caFile(), port == null ? DEFAULT_PORT : parsePort(port),
				require != null && TRUE.contains(require.toLowerCase(Locale.ROOT)));
	}

	/** Serves with {@code certFile}/{@code keyFile} and accepts only callers certified by {@code caFile}. */
	public static InternalTlsServer of(Path certFile, Path keyFile, Path caFile, int port, boolean require) {
		return new InternalTlsServer(true, certFile, keyFile, caFile, port, require);
	}

	public static InternalTlsServer off() {
		return new InternalTlsServer(false, null, null, InternalTls.DEFAULT_CA, DEFAULT_PORT, false);
	}

	/** The plaintext port stays open: internal TLS is not served, or not required yet. */
	public boolean servesPlaintext() {
		return !enabled || !require;
	}

	/** TLS with this certificate, a client certificate from the installation's CA required. */
	public ServerCredentials serverCredentials() {
		if (!enabled) {
			throw new IllegalStateException("Internal TLS is not served: " + CERT_ENV + " is not set");
		}
		Path cert = readable(certFile, CERT_ENV);
		Path key = readable(keyFile, KEY_ENV);
		Path ca = readable(caFile, InternalTls.CA_ENV);
		try {
			return TlsServerCredentials.newBuilder()
					.keyManager(cert.toFile(), key.toFile())
					.trustManager(ca.toFile())
					.clientAuth(TlsServerCredentials.ClientAuth.REQUIRE)
					.build();
		} catch (IOException | IllegalArgumentException e) {
			throw new IllegalStateException("Internal TLS: cannot serve with " + CERT_ENV + "=" + cert + ", "
					+ KEY_ENV + "=" + key + ", " + InternalTls.CA_ENV + "=" + ca + ": " + e.getMessage(), e);
		}
	}

	/**
	 * The endpoint to register for this adapter: {@code grpcs://host:port} on the TLS port when TLS
	 * is served, the configured one unchanged otherwise. {@code configured} is {@code host},
	 * {@code host:port} or either with a {@code grpc://} / {@code grpcs://} scheme.
	 */
	public String advertisedEndpoint(String configured) {
		if (!enabled) {
			return configured;
		}
		if (configured == null || configured.isBlank()) {
			throw new IllegalArgumentException("No endpoint to advertise");
		}
		String target = configured.trim().replaceFirst("^grpcs?://", "");
		String host = URI.create("grpc://" + target).getHost();
		if (host == null) {
			throw new IllegalArgumentException("Not a host[:port] endpoint: " + configured);
		}
		return "grpcs://" + host + ":" + port;
	}

	private static Path readable(Path file, String variable) {
		if (!Files.isReadable(file)) {
			throw new IllegalStateException("Internal TLS is served but " + variable + " (" + file + ") cannot be read");
		}
		return file;
	}

	private static int parsePort(String port) {
		try {
			return Integer.parseInt(port);
		} catch (NumberFormatException e) {
			throw new IllegalStateException(PORT_ENV + " is not a port: " + port, e);
		}
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}
}
