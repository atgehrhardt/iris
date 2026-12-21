package com.limelight.nvstream.http;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class NvHTTPPollTest {
    // An unpaired serverinfo poll only needs HTTP.
    private static final LimelightCryptoProvider NO_CERT = new LimelightCryptoProvider() {
        public X509Certificate getClientCertificate() { return null; }
        public PrivateKey getClientPrivateKey() { return null; }
        public byte[] getPemEncodedClientCertificate() { return null; }
        public String encodeBase64String(byte[] data) { throw new AssertionError(); }
    };

    @Test(timeout = 10000)
    public void cancellingStalledServerInfoClosesSocketAndPreventsFollowup() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(4000);
            NvHTTP http = new NvHTTP(new ComputerDetails.AddressTuple("127.0.0.1", server.getLocalPort()),
                    0, "test", null, NO_CERT);
            FutureTask<IOException> poll = new FutureTask<>(() ->
                    assertThrows(IOException.class, () -> http.getServerInfo(false)));
            new Thread(poll).start();
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(2000);
                BufferedReader request = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));
                assertTrue(request.readLine().startsWith("GET /serverinfo?"));
                while (!request.readLine().isEmpty()) {
                    // Drain headers, but leave the response pending.
                }
                http.cancelPoll();
                assertNotNull(poll.get(2, TimeUnit.SECONDS));
                assertEquals(-1, request.read());
                assertThrows(IOException.class, () -> http.getServerInfo(false));
            }
        }
    }
}
