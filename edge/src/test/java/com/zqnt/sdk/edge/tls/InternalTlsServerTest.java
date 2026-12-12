package com.zqnt.sdk.edge.tls;

import com.zqnt.protos.edge.v3.EdgeGatewayServiceGrpc;
import com.zqnt.protos.edge.v3.PublishCommandEventRequest;
import com.zqnt.protos.edge.v3.PublishCommandEventResponse;
import com.zqnt.sdk.edge.testing.TestPki;
import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.grpc.Status.Code.UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An adapter serving the platform over mutual TLS with {@link InternalTlsServer}. */
class InternalTlsServerTest {

	@TempDir
	static Path dir;
	static TestPki pki;
	static TestPki other;
	static Server server;

	@BeforeAll
	static void serveOverTls() throws Exception {
		pki = TestPki.generate(Files.createDirectories(dir.resolve("installation")));
		other = TestPki.generate(Files.createDirectories(dir.resolve("other")));
		InternalTlsServer tls = InternalTlsServer.of(pki.cert(), pki.key(), pki.ca(), 0, true);
		server = Grpc.newServerBuilderForPort(0, tls.serverCredentials())
				.addService(new EdgeGatewayServiceGrpc.EdgeGatewayServiceImplBase() {
					@Override
					public void publishCommandEvent(PublishCommandEventRequest request,
							StreamObserver<PublishCommandEventResponse> observer) {
						observer.onNext(PublishCommandEventResponse.getDefaultInstance());
						observer.onCompleted();
					}
				})
				.build().start();
	}

	@AfterAll
	static void stop() throws InterruptedException {
		server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
	}

	@Test
	void thePlatformWithItsCertificateReachesTheAdapter() throws Exception {
		assertNotNull(call(TlsChannelCredentials.newBuilder()
				.keyManager(pki.cert().toFile(), pki.key().toFile())
				.trustManager(pki.ca().toFile()).build()));
	}

	@Test
	void aCallerWithoutACertificateIsRefused() {
		StatusRuntimeException failure = assertThrows(StatusRuntimeException.class,
				() -> call(InternalTls.withCa(pki.ca()).channelCredentials()));
		assertEquals(UNAVAILABLE, failure.getStatus().getCode(), failure.getMessage());
	}

	@Test
	void aCertificateFromAnotherCaIsRefused() {
		StatusRuntimeException failure = assertThrows(StatusRuntimeException.class,
				() -> call(TlsChannelCredentials.newBuilder()
						.keyManager(other.cert().toFile(), other.key().toFile())
						.trustManager(pki.ca().toFile()).build()));
		assertEquals(UNAVAILABLE, failure.getStatus().getCode(), failure.getMessage());
	}

	@Test
	void itIsServedOnlyWithInternalTlsAndACertificate() {
		assertFalse(InternalTlsServer.fromEnv(name -> null).enabled());
		assertFalse(InternalTlsServer.fromEnv(Map.of("ZQNT_INTERNAL_TLS", "true")::get).enabled(),
				"internal TLS for outgoing calls alone keeps the adapter starting as before");
		assertFalse(InternalTlsServer.fromEnv(Map.of("ZQNT_INTERNAL_TLS_CERT", "/x/tls.crt")::get).enabled());

		InternalTlsServer on = InternalTlsServer.fromEnv(Map.of("ZQNT_INTERNAL_TLS", "true",
				"ZQNT_INTERNAL_TLS_CERT", "/etc/zqnt/internal-tls/tls.crt", "ZQNT_INTERNAL_TLS_CA", "/ca.crt")::get);
		assertTrue(on.enabled());
		assertEquals(Path.of("/etc/zqnt/internal-tls/tls.key"), on.keyFile());
		assertEquals(Path.of("/ca.crt"), on.caFile());
		assertEquals(8443, on.port());
		assertTrue(on.servesPlaintext());

		InternalTlsServer required = InternalTlsServer.fromEnv(Map.of("ZQNT_INTERNAL_TLS", "true",
				"ZQNT_INTERNAL_TLS_CERT", "/c.crt", "ZQNT_INTERNAL_TLS_KEY", "/k.key",
				"ZQNT_INTERNAL_TLS_PORT", "9443", "ZQNT_INTERNAL_TLS_REQUIRE", "true")::get);
		assertEquals(Path.of("/k.key"), required.keyFile());
		assertEquals(9443, required.port());
		assertFalse(required.servesPlaintext());
	}

	@Test
	void theTlsEndpointIsAdvertised() {
		InternalTlsServer on = InternalTlsServer.of(pki.cert(), pki.key(), pki.ca(), 8443, false);
		assertEquals("grpcs://edge-adapter-dji:8443", on.advertisedEndpoint("edge-adapter-dji:9001"));
		assertEquals("grpcs://edge-adapter-dji:8443", on.advertisedEndpoint("grpc://edge-adapter-dji:9001"));
		assertEquals("grpcs://edge-adapter-dji:8443", on.advertisedEndpoint("edge-adapter-dji"));
		assertEquals("grpcs://10.0.0.7:8443", on.advertisedEndpoint("10.0.0.7:9001"));
		assertEquals("edge-adapter-dji:9001", InternalTlsServer.off().advertisedEndpoint("edge-adapter-dji:9001"));
	}

	@Test
	void anUnreadableFileNamesItsVariable() {
		Path missing = dir.resolve("missing.pem");
		IllegalStateException cert = assertThrows(IllegalStateException.class,
				() -> InternalTlsServer.of(missing, pki.key(), pki.ca(), 0, false).serverCredentials());
		assertTrue(cert.getMessage().contains("ZQNT_INTERNAL_TLS_CERT"), cert.getMessage());
		IllegalStateException key = assertThrows(IllegalStateException.class,
				() -> InternalTlsServer.of(pki.cert(), missing, pki.ca(), 0, false).serverCredentials());
		assertTrue(key.getMessage().contains("ZQNT_INTERNAL_TLS_KEY"), key.getMessage());
		IllegalStateException ca = assertThrows(IllegalStateException.class,
				() -> InternalTlsServer.of(pki.cert(), pki.key(), missing, 0, false).serverCredentials());
		assertTrue(ca.getMessage().contains("ZQNT_INTERNAL_TLS_CA"), ca.getMessage());
	}

	private static PublishCommandEventResponse call(ChannelCredentials credentials) throws InterruptedException {
		ManagedChannel channel = Grpc.newChannelBuilder("localhost:" + server.getPort(), credentials).build();
		try {
			return EdgeGatewayServiceGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS)
					.publishCommandEvent(PublishCommandEventRequest.getDefaultInstance());
		} finally {
			channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
		}
	}
}
