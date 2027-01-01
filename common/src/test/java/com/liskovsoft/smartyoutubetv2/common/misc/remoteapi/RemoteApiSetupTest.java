package com.liskovsoft.smartyoutubetv2.common.misc.remoteapi;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.Looper;

import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.smartyoutubetv2.common.prefs.RemoteApiData;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class RemoteApiSetupTest {
    private static final String LOOPBACK = "127.0.0.1";
    private Context context;
    private RemoteApiData data;
    private RemoteApiServer server;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        GlobalPreferences.instance(context);
        data = RemoteApiData.instance(context);
        data.enableApi(true);
        data.setAllowAllConnections(true);
        server = new RemoteApiServer(context, LOOPBACK, 0, data);
        server.start();
        data.setPort(server.getListeningPort());
        ReflectionHelpers.setStaticField(RemoteApiServer.class, "sInstance", server);
    }

    @After
    public void tearDown() {
        RemoteApiServer.stopRemoteApi(context);
        data.removeAllTokens();
        data.setAllowAllConnections(true);
        data.setPort(RemoteApiConstants.DEFAULT_PORT);
    }

    @Test
    public void changesNameAndPortWhilePreservingTheWorkingListenerOnFailure() throws Exception {
        assertTrue(data.setDeviceName("  Living Room  "));
        assertFalse(data.setDeviceName("  "));
        assertFalse(data.setDeviceName("bad%OB%value"));
        assertEquals("Living Room", request("/api/system/ping", null, null, 200).getString("device_name"));
        assertFalse(RemoteApiServer.changePort(context, 0));
        assertFalse(RemoteApiServer.changePort(context, 65536));
        int port;
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))) {
            port = occupied.getLocalPort();
            assertFalse(RemoteApiServer.changePort(context, port));
            assertSame(server, RemoteApiServer.getInstance());
            assertTrue(server.isAlive());
            assertEquals(server.getListeningPort(), data.getPort());
        }
        assertTrue(RemoteApiServer.changePort(context, port));
        assertFalse(server.isAlive());
        server = RemoteApiServer.getInstance();
        assertEquals(LOOPBACK, server.getHostname());
        assertEquals(port, data.getPort());
        assertEquals(port, server.getListeningPort());
        assertEquals("Living Room", request("/api/system/ping", null, null, 200).getString("device_name"));
        data.enableApi(false);
        assertFalse(RemoteApiServer.startRemoteApi(context));
        assertFalse(server.isAlive());
        assertNull(RemoteApiServer.getInstance());
    }

    @Test
    public void pairingCodeIsOnlyOnTheTvAndCanBeUsedOnce() throws Exception {
        data.setAllowAllConnections(false);
        assertTrue(request("/api/system/ping", null, null, 200).getBoolean("pairing_required"));
        request("/api/player", null, null, 401);
        JSONObject pairing = request("/api/pair", null, null, 200);
        assertFalse(pairing.has("code"));
        assertTrue(pairing.getLong("expires_in") > 0 && pairing.getLong("expires_in") <= 300);
        String code = data.getPairingCode();
        assertTrue(code.matches("[0-9]{3} [0-9]{3}"));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(ShadowToast.getTextOfLatestToast().contains(code));
        assertEquals(code, new RemoteApiAuthProvider(data).getOrCreatePairingCode());
        String body = new JSONObject().put("code", code.replace(" ", "")).toString();
        String token = request("/api/pair/verify", body, null, 200).getString("token");
        assertTrue(data.isTokenValid(token));
        request("/api/pair/verify", body, null, 401);
        // A missing ID is a client error, not a successful command.
        request("/api/content/open", "{}", token, 400);
        data.removeAllTokens();
        request("/api/content/open", "{}", token, 401);
    }

    @Test
    public void udpDiscoveryReportsTheActivePortAndCurrentName() throws Exception {
        assertTrue(data.setDeviceName("Bedroom TV"));
        InetAddress local = InetAddress.getByName(LOOPBACK);
        byte[] probe = new JSONObject().put("action", "discover").toString().getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket(0, local)) {
            socket.setSoTimeout(500);
            DatagramPacket request = new DatagramPacket(probe, probe.length, local, server.getListeningPort());
            DatagramPacket reply = new DatagramPacket(new byte[2048], 2048);
            for (int i = 0; i < 4; i++) {
                // The UDP listener starts asynchronously. All traffic stays on loopback.
                socket.send(request);
                try {
                    socket.receive(reply);
                    JSONObject body = new JSONObject(new String(reply.getData(), 0, reply.getLength(), StandardCharsets.UTF_8));
                    assertEquals("Bedroom TV", body.getString("device_name"));
                    assertEquals(server.getListeningPort(), body.getInt("api_port"));
                    assertEquals(data.getDeviceId(), body.getString("device_id"));
                    return;
                } catch (SocketTimeoutException ignored) {
                    // Retry if the listener had not bound yet.
                }
            }
            fail("No loopback discovery reply");
        }
    }

    @Test
    public void expiredCodeAndRateLimitAreEnforced() throws Exception {
        data.setAllowAllConnections(false);
        data.setPairingCode("123 456", System.currentTimeMillis() - 1);
        String body = new JSONObject().put("code", "123 456").toString();
        for (int i = 0; i < 5; i++) {
            request("/api/pair/verify", body, null, 401);
        }
        request("/api/pair/verify", body, null, 429);
    }

    private JSONObject request(String path, String body, String token, int expected) throws Exception {
        URL url = new URL("http://" + LOOPBACK + ":" + server.getListeningPort() + path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setReadTimeout(4000);
        connection.setConnectTimeout(4000);
        if (token != null) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
        }
        try {
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            assertEquals(path, expected, connection.getResponseCode());
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    expected >= 400 ? connection.getErrorStream() : connection.getInputStream(), StandardCharsets.UTF_8))) {
                return new JSONObject(reader.readLine());
            }
        } finally {
            connection.disconnect();
        }
    }
}
