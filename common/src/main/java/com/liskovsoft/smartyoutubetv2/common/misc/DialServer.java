package com.liskovsoft.smartyoutubetv2.common.misc;

import android.annotation.TargetApi;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;

import com.liskovsoft.mediaserviceinterfaces.RemoteControlService;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal DIAL server (http://www.dial-multiscreen.org) that makes the app show up in the cast dialog of
 * YouTube senders on the same network, the way smart TVs do.
 *
 * <p>The sender finds us with an SSDP M-SEARCH for {@link #DIAL_ST}, reads the device description
 * (which carries the {@code Application-URL} header) and the state of the "YouTube" app, and launches it with
 * {@code POST /apps/YouTube} and a body of {@code pairingCode=...&theme=cl&dialLaunch=watch|browse}.
 * We register that pairing code for our lounge screen, after which the sender controls us through the lounge
 * session the app already listens to for "Link with TV code".
 */
public class DialServer {
    private static final String TAG = DialServer.class.getSimpleName();
    private static final String SSDP_ADDRESS = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String DIAL_ST = "urn:dial-multiscreen-org:service:dial:1";
    private static final String APP_NAME = "YouTube";
    private static final int HTTP_PORT = 8765;
    private static final int MAX_BODY_SIZE = 16 * 1024;
    private static final int RETRY_MS = 3_000;
    private static final int MAX_RETRY_MS = 30_000;
    private static final int NETWORK_CHECK_MS = 15_000;
    private static final int FALLBACK_CHECK_MS = 3_000;
    private static final int NETWORK_SETTLE_MS = 350;
    private static final int MAX_SETTLE_MS = 1_500;
    private static final int REPLY_FAILURE_LIMIT = 3;
    private static final int REPLY_FAILURE_WINDOW_MS = 10_000;
    // A socket may stay open while the Wi-Fi multicast filter or membership is stale.
    // Renew only SSDP, not the HTTP listener or the Lounge pairing/playback session.
    private static final int SSDP_REFRESH_MS = 60_000;
    private static final int PARTIAL_REFRESH_MS = 15_000;
    private static DialServer sInstance;

    private final Context mContext;
    private final String mUdn;
    private final String mFriendlyName;
    private final RemoteControlService mRemoteControlService;
    private final Runnable mOnLaunch;
    private final LanAddressSource mLanAddressSource;
    private final Object mSocketLock = new Object();
    private final AtomicLong mNetworkGeneration = new AtomicLong();
    private final Set<Socket> mHttpClients = new HashSet<>();
    private volatile Set<String> mObservedLanNames = Collections.emptySet();
    private volatile boolean mNetworkCallbackAvailable;
    private long mLastNetworkChange = Long.MIN_VALUE;
    private volatile String mRefreshReason = "initial start";
    // The HTTP worker publishes readiness under the same lock used by SSDP.
    private boolean mHttpReady;
    // Published under mSocketLock so disabling DIAL also cancels an in-flight bind.
    private MulticastSocket mSsdpSocket;
    private ServerSocket mHttpSocket;
    private Thread mSsdpThread;
    private Thread mHttpThread;
    private Runnable mUnregisterNetworkCallback;
    private BroadcastReceiver mScreenReceiver;
    private volatile boolean mRunning;
    private volatile boolean mAppRunning;

    public interface Factory {
        DialServer create();
    }

    public DialServer(Context context, String udn, String friendlyName, RemoteControlService remoteControlService, Runnable onLaunch) {
        this(context, udn, friendlyName, remoteControlService, onLaunch, null);
    }

    // The injectable address source allows listener recovery to be tested on a loopback network.
    interface LanAddressSource {
        List<LanAddress> get() throws SocketException;
    }

    DialServer(Context context, String udn, String friendlyName, RemoteControlService remoteControlService, Runnable onLaunch,
               LanAddressSource lanAddressSource) {
        mContext = context.getApplicationContext();
        mUdn = udn;
        mFriendlyName = friendlyName;
        mRemoteControlService = remoteControlService;
        mOnLaunch = onLaunch;
        mLanAddressSource = lanAddressSource != null ? lanAddressSource : this::getLanAddresses;
    }

    public static synchronized void startStop(boolean enable, Factory factory) {
        if (enable && sInstance == null) {
            sInstance = factory.create();
            sInstance.start();
        } else if (!enable && sInstance != null) {
            sInstance.stop();
            sInstance = null;
        }
    }

    private void start() {
        mRunning = true;

        if (Build.VERSION.SDK_INT >= 21) {
            try {
                mUnregisterNetworkCallback = Api21NetworkWatcher.register(mContext, this::onNetworkChanged);
                mNetworkCallbackAvailable = mUnregisterNetworkCallback != null;
            } catch (RuntimeException e) {
                Log.e(TAG, "Network callback unavailable, using polling: %s", e.getMessage());
            }
        }

        // Screen-on is a protected system broadcast; renew membership even if the LAN kept its IP.
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                        requestSsdpRefresh("screen wake");
                    }
                }
            };
            mContext.registerReceiver(receiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
            mScreenReceiver = receiver;
        } catch (RuntimeException e) {
            Log.e(TAG, "Screen wake observer unavailable: %s", e.getMessage());
        }

        mHttpThread = new Thread(this::runHttp, "DialHttp");
        mHttpThread.setDaemon(true);
        mHttpThread.start();

        mSsdpThread = new Thread(this::runSsdp, "DialSsdp");
        mSsdpThread.setDaemon(true);
        mSsdpThread.start();
    }

    private void stop() {
        synchronized (mSocketLock) {
            mRunning = false;
            mHttpReady = false;
            if (mSsdpSocket != null) {
                mSsdpSocket.close();
            }
            closeHttpSocket(mHttpSocket);
            for (Socket client : mHttpClients) {
                closeClient(client);
            }
            mHttpClients.clear();
            mSocketLock.notifyAll();
        }
        if (mUnregisterNetworkCallback != null) {
            try {
                mUnregisterNetworkCallback.run();
            } catch (RuntimeException e) {
                Log.e(TAG, "Network callback cleanup failed: %s", e.getMessage());
            }
            mUnregisterNetworkCallback = null;
        }
        if (mScreenReceiver != null) {
            try {
                mContext.unregisterReceiver(mScreenReceiver);
            } catch (RuntimeException e) {
                Log.e(TAG, "Screen observer cleanup failed: %s", e.getMessage());
            }
            mScreenReceiver = null;
        }
        if (mSsdpThread != null) {
            mSsdpThread.interrupt();
        }
        if (mHttpThread != null) {
            mHttpThread.interrupt();
        }
    }

    private void onNetworkChanged(Set<String> names, String reason) {
        mObservedLanNames = names;
        requestSsdpRefresh(reason);
    }

    private void requestSsdpRefresh(String reason) {
        synchronized (mSocketLock) {
            if (!mRunning) {
                return;
            }
            mRefreshReason = reason;
            mNetworkGeneration.incrementAndGet();
            mLastNetworkChange = SystemClock.elapsedRealtime();
            // Unblock a quiet receive (or retry wait) now, not after the polling interval.
            if (mSsdpSocket != null) {
                mSsdpSocket.close();
            }
            mSocketLock.notifyAll();
        }
    }

    interface NetworkChangeListener {
        void onChange(Set<String> names, String reason);
    }

    // Keep API 21 classes out of the pre-Lollipop path. Compare only IPv4 LAN topology,
    // not changes to DNS, proxy, IPv6 addresses, or other irrelevant LinkProperties.
    @TargetApi(21)
    private static class Api21NetworkWatcher {
        private static class Topology {
            final String name;
            final String signature;

            Topology(LinkProperties properties) {
                name = properties.getInterfaceName();
                List<String> addresses = new ArrayList<>();
                for (LinkAddress link : properties.getLinkAddresses()) {
                    if (link.getAddress() instanceof Inet4Address) {
                        addresses.add(link.getAddress().getHostAddress() + "/" + link.getPrefixLength());
                    }
                }
                Collections.sort(addresses);
                signature = name + ":" + addresses;
            }
        }

        static Runnable register(Context context, NetworkChangeListener listener) {
            ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager == null) {
                return null;
            }
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build();
            ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
                private final Map<Network, Topology> networks = new HashMap<>();

                private void changed(String reason) {
                    Set<String> names = new HashSet<>();
                    for (Topology topology : networks.values()) {
                        if (topology != null && topology.name != null) {
                            names.add(topology.name);
                        }
                    }
                    listener.onChange(Collections.unmodifiableSet(names), reason);
                }

                @Override
                public synchronized void onAvailable(Network network) {
                    if (!networks.containsKey(network)) {
                        networks.put(network, null);
                        changed("LAN available");
                    }
                }

                @Override
                public synchronized void onLost(Network network) {
                    if (networks.containsKey(network)) {
                        networks.remove(network);
                        changed("LAN lost");
                    }
                }

                @Override
                public synchronized void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                    Topology next = new Topology(properties);
                    Topology previous = networks.put(network, next);
                    if (previous == null || !previous.signature.equals(next.signature)) {
                        changed("LAN IPv4 topology changed");
                    }
                }
            };
            // Passive observation, including LANs without validated Internet access.
            manager.registerNetworkCallback(request, callback);
            return () -> manager.unregisterNetworkCallback(callback);
        }
    }

    static int nextRetry(int delay) {
        return Math.min(MAX_RETRY_MS, delay * 2);
    }

    private void waitLocked(long delay) {
        try {
            mSocketLock.wait(delay);
        } catch (InterruptedException ignored) {
            // stop() sets mRunning false and wakes both workers.
        }
    }

    private void waitBeforeRetry(int delay, long generation, boolean wakeOnNetworkChange) {
        long deadline = SystemClock.elapsedRealtime() + delay;
        synchronized (mSocketLock) {
            while (mRunning && (!wakeOnNetworkChange || generation == mNetworkGeneration.get())) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) {
                    break;
                }
                waitLocked(remaining);
            }
        }
    }

    // Collapse bursts of callbacks during DHCP/reassociation, but bound the wait so discovery
    // cannot be starved indefinitely by a noisy firmware/network.
    private long awaitSettledNetwork() {
        long deadline = SystemClock.elapsedRealtime() + MAX_SETTLE_MS;
        synchronized (mSocketLock) {
            while (mRunning && mLastNetworkChange != Long.MIN_VALUE) {
                long remaining = Math.min(deadline, mLastNetworkChange + NETWORK_SETTLE_MS) - SystemClock.elapsedRealtime();
                if (remaining <= 0) {
                    break;
                }
                waitLocked(remaining);
            }
            return mNetworkGeneration.get();
        }
    }

    private static class RetryState {
        int delay = RETRY_MS;
    }

    private void runSsdp() {
        RetryState retry = new RetryState();
        while (mRunning) {
            long generation = awaitSettledNetwork();
            if (!mRunning) {
                break;
            }
            try {
                if (runSsdpSession(generation, retry)) {
                    retry.delay = RETRY_MS;
                    continue;
                }
            } catch (IOException | RuntimeException e) {
                if (!mRunning) {
                    break;
                }
                if (generation != mNetworkGeneration.get()) {
                    retry.delay = RETRY_MS;
                    continue; // Intentional close by network/wake event, not a socket failure.
                }
                Log.e(TAG, "SSDP listener failed; retry in %s ms: %s", retry.delay, e.getMessage());
            }
            if (generation != mNetworkGeneration.get()) {
                retry.delay = RETRY_MS;
                continue;
            }
            waitBeforeRetry(retry.delay, generation, true);
            retry.delay = generation == mNetworkGeneration.get() ? nextRetry(retry.delay) : RETRY_MS;
        }
    }

    private static Map<String, NetworkInterface> lanInterfaces(List<LanAddress> addresses) {
        Map<String, NetworkInterface> result = new HashMap<>();
        for (LanAddress address : addresses) {
            result.put(address.networkInterface.getName(), address.networkInterface);
        }
        return result;
    }

    private static void joinMissing(MulticastSocket socket, InetSocketAddress group,
                                    Map<String, NetworkInterface> interfaces, Set<String> joined) {
        for (Map.Entry<String, NetworkInterface> entry : interfaces.entrySet()) {
            if (!joined.contains(entry.getKey())) {
                try {
                    socket.joinGroup(group, entry.getValue());
                    joined.add(entry.getKey());
                    Log.d(TAG, "SSDP multicast joined on %s", entry.getKey());
                } catch (IOException e) {
                    Log.e(TAG, "SSDP join failed on %s: %s", entry.getKey(), e.getMessage());
                }
            }
        }
    }

    private static void refreshInterface(MulticastSocket socket, InetSocketAddress group,
                                         NetworkInterface networkInterface, Set<String> joined) {
        String name = networkInterface.getName();
        if (joined.remove(name)) {
            try {
                socket.leaveGroup(group, networkInterface);
            } catch (IOException e) {
                Log.d(TAG, "SSDP leave failed on %s: %s", name, e.getMessage());
            }
        }
        joinMissing(socket, group, Collections.singletonMap(name, networkInterface), joined);
    }

    static class ReplyFailures {
        int count;
        long firstAt;
        long lastRefresh = Long.MIN_VALUE;

        boolean record(long now) {
            if (count == 0 || now - firstAt > REPLY_FAILURE_WINDOW_MS) {
                count = 0;
                firstAt = now;
            }
            count++;
            if (count >= REPLY_FAILURE_LIMIT && (lastRefresh == Long.MIN_VALUE || now - lastRefresh >= PARTIAL_REFRESH_MS)) {
                count = 0;
                lastRefresh = now;
                return true;
            }
            return false;
        }
    }

    private boolean runSsdpSession(long generation, RetryState retry) throws IOException {
        List<LanAddress> addresses = mLanAddressSource.get();
        if (addresses.isEmpty()) {
            Log.d(TAG, "SSDP waiting for IPv4 LAN");
            return false;
        }

        WifiManager.MulticastLock lock = null;
        try (MulticastSocket socket = new MulticastSocket(null)) {
            synchronized (mSocketLock) {
                if (!mRunning) {
                    return false;
                }
                if (generation != mNetworkGeneration.get()) {
                    return true;
                }
                mSsdpSocket = socket;
                Log.d(TAG, "Opening SSDP (reason: %s)", mRefreshReason);
            }

            // Re-acquire the Wi-Fi multicast lock on a full renewal to recover firmware filters.
            WifiManager wifiManager = (WifiManager) mContext.getSystemService(Context.WIFI_SERVICE);
            if (wifiManager != null) {
                lock = wifiManager.createMulticastLock(TAG);
                lock.setReferenceCounted(false);
                lock.acquire();
            }

            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(SSDP_PORT));
            InetSocketAddress group = new InetSocketAddress(InetAddress.getByName(SSDP_ADDRESS), SSDP_PORT);
            Map<String, NetworkInterface> interfaces = lanInterfaces(addresses);
            Set<String> joined = new HashSet<>();
            joinMissing(socket, group, interfaces, joined);
            if (joined.isEmpty()) {
                throw new IOException("No LAN multicast group could be joined");
            }

            retry.delay = RETRY_MS;
            Log.d(TAG, "SSDP listening on %s", joined);
            String signature = lanSignature(addresses);
            int checkInterval = mNetworkCallbackAvailable ? NETWORK_CHECK_MS : FALLBACK_CHECK_MS;
            long nextCheck = SystemClock.elapsedRealtime() + checkInterval;
            long refreshAt = SystemClock.elapsedRealtime() + SSDP_REFRESH_MS;
            long partialAt = SystemClock.elapsedRealtime() + PARTIAL_REFRESH_MS;
            Map<String, ReplyFailures> failures = new HashMap<>();

            byte[] buffer = new byte[2048];
            while (mRunning && generation == mNetworkGeneration.get()) {
                long now = SystemClock.elapsedRealtime();
                if (now >= refreshAt) {
                    mRefreshReason = "scheduled multicast renewal";
                    Log.d(TAG, "Refreshing SSDP multicast membership");
                    return true;
                }
                if (now >= nextCheck) {
                    if (!signature.equals(lanSignature(mLanAddressSource.get()))) {
                        mRefreshReason = "LAN address polling";
                        Log.d(TAG, "LAN interfaces or addresses changed; reopening SSDP");
                        return true;
                    }
                    nextCheck = now + checkInterval;
                }
                if (now >= partialAt) {
                    // Retry only missing memberships, without dropping healthy interfaces.
                    joinMissing(socket, group, interfaces, joined);
                    partialAt = now + PARTIAL_REFRESH_MS;
                }

                long deadline = Math.min(nextCheck, refreshAt);
                if (joined.size() < interfaces.size()) {
                    deadline = Math.min(deadline, partialAt);
                }
                socket.setSoTimeout((int) Math.max(1, deadline - now));
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException ignored) {
                    continue; // Silence is normal; it is NOT evidence of a failed receiver.
                }
                if (!mRunning || generation != mNetworkGeneration.get()) {
                    break;
                }
                String request = new String(packet.getData(), 0, packet.getLength(), "UTF-8");
                if (!request.startsWith("M-SEARCH")) {
                    continue;
                }
                String st = getHeader(request, "ST");
                if (!DIAL_ST.equals(st) && !"ssdp:all".equals(st)) {
                    continue;
                }

                if (!httpReady()) {
                    continue; // Never advertise a port we do not currently own.
                }
                LanAddress local = replyLanAddress(addresses, joined, packet.getAddress());
                if (local == null) {
                    continue; // No matching IPv4 LAN. Do not advertise a guessed address.
                }
                String name = local.networkInterface.getName();
                try {
                    answerSearch(packet.getAddress(), packet.getPort(), local.address);
                    ReplyFailures tracker = failures.get(name);
                    if (tracker != null) {
                        tracker.count = 0;
                    }
                } catch (IOException | RuntimeException e) {
                    if (!mRunning || generation != mNetworkGeneration.get()) {
                        break;
                    }
                    ReplyFailures tracker = failures.get(name);
                    if (tracker == null) {
                        tracker = new ReplyFailures();
                        failures.put(name, tracker);
                    }
                    Log.d(TAG, "SSDP reply failed on %s: %s", name, e.getMessage());
                    if (tracker.record(SystemClock.elapsedRealtime())) {
                        // One bad reply must not destroy the shared listener. Only refresh the
                        // affected group after repeated failures, or reopen upon real LAN change.
                        if (!signature.equals(lanSignature(mLanAddressSource.get()))) {
                            mRefreshReason = "LAN changed during SSDP replies";
                            return true;
                        }
                        Log.d(TAG, "SSDP repeated reply failures on %s; renewing that membership", name);
                        refreshInterface(socket, group, local.networkInterface, joined);
                        if (joined.isEmpty()) {
                            throw new IOException("SSDP has no usable multicast membership");
                        }
                    }
                }
            }
            return generation != mNetworkGeneration.get();
        } finally {
            synchronized (mSocketLock) {
                mSsdpSocket = null;
            }
            if (lock != null) {
                try {
                    if (lock.isHeld()) {
                        lock.release();
                    }
                } catch (RuntimeException e) {
                    Log.e(TAG, "Multicast lock cleanup failed: %s", e.getMessage());
                }
            }
        }
    }

    private boolean httpReady() {
        synchronized (mSocketLock) {
            return mRunning && mHttpReady && mHttpSocket != null && !mHttpSocket.isClosed();
        }
    }

    private void answerSearch(InetAddress address, int port, Inet4Address local) throws IOException {
        String response = "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "EXT:\r\n" +
                "LOCATION: http://" + local.getHostAddress() + ":" + HTTP_PORT + "/dd.xml\r\n" +
                "SERVER: Linux/" + Build.VERSION.RELEASE + " UPnP/1.0 SmartTube/1.0\r\n" +
                "ST: " + DIAL_ST + "\r\n" +
                "USN: uuid:" + mUdn + "::" + DIAL_ST + "\r\n" +
                "BOOTID.UPNP.ORG: 1\r\n" +
                "\r\n";
        byte[] data = response.getBytes("UTF-8");
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(local, 0))) {
            if (httpReady()) {
                socket.send(new DatagramPacket(data, data.length, address, port));
            }
        }
    }

    // HTTP: unexpected listener failure or port collision is recoverable independently.
    private void runHttp() {
        int delay = RETRY_MS;
        while (mRunning) {
            try (ServerSocket socket = new ServerSocket()) {
                synchronized (mSocketLock) {
                    if (!mRunning) {
                        break;
                    }
                    mHttpSocket = socket;
                }
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(HTTP_PORT));
                synchronized (mSocketLock) {
                    if (!mRunning) {
                        break;
                    }
                    mHttpReady = true;
                }
                delay = RETRY_MS;
                Log.d(TAG, "HTTP listening on %s", HTTP_PORT);
                while (mRunning) {
                    Socket client = socket.accept();
                    synchronized (mSocketLock) {
                        if (!mRunning) {
                            closeClient(client);
                            break;
                        }
                        mHttpClients.add(client);
                    }
                    try {
                        Thread thread = new Thread(() -> handle(client), "DialClient");
                        thread.setDaemon(true);
                        thread.start();
                    } catch (RuntimeException e) {
                        closeClient(client);
                        synchronized (mSocketLock) {
                            mHttpClients.remove(client);
                        }
                        Log.e(TAG, "HTTP client start failed: %s", e.getMessage());
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (mRunning) {
                    Log.e(TAG, "HTTP listener failed; retry in %s ms: %s", delay, e.getMessage());
                }
            } finally {
                synchronized (mSocketLock) {
                    mHttpReady = false;
                    mHttpSocket = null;
                }
            }
            waitBeforeRetry(delay, 0, false);
            delay = nextRetry(delay);
        }
    }

    private void handle(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(10_000);
            InputStream in = socket.getInputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String requestLine = reader.readLine();
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            String method = parts[0];
            String path = parts[1];
            int contentLength = 0;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(colon + 1).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            String body = "";
            if (contentLength > 0 && contentLength <= MAX_BODY_SIZE) {
                char[] chars = new char[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int count = reader.read(chars, read, contentLength - read);
                    if (count < 0) {
                        break;
                    }
                    read += count;
                }
                body = new String(chars, 0, read);
            }

            if (!mRunning) {
                return; // Ignore a late request belonging to a disabled DIAL instance.
            }
            OutputStream out = socket.getOutputStream();
            InetAddress local = socket.getLocalAddress();
            String host = local.getHostAddress();
            if (!(local instanceof Inet4Address)) {
                host = "[" + host + "]";
            }
            String base = "http://" + host + ":" + HTTP_PORT;
            String appPath = "/apps/" + APP_NAME;

            if ("GET".equals(method) && path.startsWith("/dd.xml")) {
                respond(out, "200 OK", "text/xml; charset=utf-8", deviceDescription(),
                        Collections.singletonMap("Application-URL", base + "/apps/"));
            } else if ("GET".equals(method) && stripSlash(path).equals(appPath)) {
                respond(out, "200 OK", "text/xml; charset=utf-8", appStatus(), null);
            } else if ("POST".equals(method) && stripSlash(path).equals(appPath)) {
                String pairingCode = parseForm(body).get("pairingCode");
                mAppRunning = true;
                respond(out, "201 Created", null, null, Collections.singletonMap("Location", base + appPath + "/run"));
                onLaunch(pairingCode);
            } else if ("DELETE".equals(method) && path.startsWith(appPath)) {
                mAppRunning = false;
                respond(out, "200 OK", null, null, null);
            } else {
                respond(out, "404 Not Found", null, null, null);
            }
        } catch (IOException e) {
            if (mRunning) {
                Log.d(TAG, "HTTP client error: %s", e.getMessage());
            }
        } finally {
            synchronized (mSocketLock) {
                mHttpClients.remove(client);
            }
        }
    }

    private void onLaunch(String pairingCode) {
        Log.d(TAG, "Launch requested, pairing code present: %s", pairingCode != null);
        if (!mRunning || pairingCode == null) {
            return;
        }
        Thread thread = new Thread(() -> {
            // An already-started remote request cannot be undone, but must not open the UI
            // after this DIAL instance was disabled/replaced.
            if (mRunning && mRemoteControlService.registerPairingCode(pairingCode)
                    && mRunning && mOnLaunch != null) {
                mOnLaunch.run();
            }
        }, "DialPairing");
        thread.setDaemon(true);
        thread.start();
    }

    private String deviceDescription() {
        return "<?xml version=\"1.0\"?>\n" +
                "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">\n" +
                "  <specVersion><major>1</major><minor>0</minor></specVersion>\n" +
                "  <device>\n" +
                "    <deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>\n" +
                "    <friendlyName>" + escapeXml(mFriendlyName) + "</friendlyName>\n" +
                "    <manufacturer>SmartTube</manufacturer>\n" +
                "    <modelName>" + escapeXml(Build.MODEL) + "</modelName>\n" +
                "    <UDN>uuid:" + mUdn + "</UDN>\n" +
                "  </device>\n" +
                "</root>";
    }

    private String appStatus() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<service xmlns=\"urn:dial-multiscreen-org:schemas:dial\" dialVer=\"1.7\">\n" +
                "  <name>" + APP_NAME + "</name>\n" +
                "  <options allowStop=\"false\"/>\n" +
                "  <state>" + (mAppRunning ? "running" : "stopped") + "</state>\n" +
                "</service>";
    }

    private static void respond(OutputStream out, String status, String contentType, String body, Map<String, String> headers) throws IOException {
        byte[] data = body != null ? body.getBytes("UTF-8") : new byte[0];
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append("\r\n");
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
        }
        if (contentType != null) {
            head.append("Content-Type: ").append(contentType).append("\r\n");
        }
        head.append("Content-Length: ").append(data.length).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        out.write(data);
        out.flush();
    }

    // Helpers

    private static String getHeader(String message, String name) {
        for (String line : message.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(name)) {
                return line.substring(colon + 1).trim();
            }
        }
        return null;
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> result = new HashMap<>();
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            try {
                result.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    private static String stripSlash(String path) {
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private static String escapeXml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static final class LanAddress {
        final NetworkInterface networkInterface;
        final Inet4Address address;
        final short prefixLength;

        LanAddress(NetworkInterface networkInterface, Inet4Address address, short prefixLength) {
            this.networkInterface = networkInterface;
            this.address = address;
            this.prefixLength = prefixLength;
        }

        boolean contains(InetAddress remote) {
            if (!(remote instanceof Inet4Address) || prefixLength < 0 || prefixLength > 32) {
                return false;
            }
            byte[] a = address.getAddress();
            byte[] b = remote.getAddress();
            int bits = prefixLength;
            for (int i = 0; i < a.length && bits > 0; i++, bits -= 8) {
                int mask = 0xff << (8 - Math.min(bits, 8)) & 0xff;
                if (((a[i] ^ b[i]) & mask) != 0) {
                    return false;
                }
            }
            return true;
        }

        String signature() {
            int index = Build.VERSION.SDK_INT >= 19 ? networkInterface.getIndex() : -1;

            return networkInterface.getName() + "#" + index + ":" +
                    address.getHostAddress() + "/" + prefixLength;
        }
    }

    private List<LanAddress> getLanAddresses() throws SocketException {
        List<LanAddress> result = new ArrayList<>();
        Set<String> observed = mObservedLanNames;
        Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
        if (all == null) {
            return result;
        }
        for (NetworkInterface networkInterface : Collections.list(all)) {
            if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                continue;
            }
            String name = networkInterface.getName().toLowerCase(Locale.ROOT);
            boolean knownLan = observed.contains(networkInterface.getName());
            // Callback-reported interface names support unusual OEM/USB LAN adapters.
            // Fall back to the original name check on old firmware or missed callbacks.
            if (!knownLan && (networkInterface.isVirtual() || (!name.startsWith("wlan") && !name.startsWith("eth")))) {
                continue;
            }
            for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                InetAddress address = interfaceAddress.getAddress();
                if (address instanceof Inet4Address && !address.isLoopbackAddress() && !address.isAnyLocalAddress()) {
                    result.add(new LanAddress(networkInterface, (Inet4Address) address, interfaceAddress.getNetworkPrefixLength()));
                }
            }
        }
        // Deterministic order for equally specific addresses, preferring Wi-Fi.
        Collections.sort(result, (a, b) -> {
            boolean aw = a.networkInterface.getName().startsWith("wlan");
            boolean bw = b.networkInterface.getName().startsWith("wlan");
            return aw == bw ? a.signature().compareTo(b.signature()) : aw ? -1 : 1;
        });
        return result;
    }

    private static String lanSignature(List<LanAddress> addresses) {
        List<String> signatures = new ArrayList<>();
        for (LanAddress address : addresses) {
            signatures.add(address.signature());
        }
        Collections.sort(signatures);
        return signatures.toString();
    }

    private static LanAddress replyLanAddress(List<LanAddress> addresses, Set<String> joined, InetAddress remote) {
        LanAddress best = null;
        for (LanAddress address : addresses) {
            if ((joined == null || joined.contains(address.networkInterface.getName()))
                    && address.contains(remote) && (best == null || address.prefixLength > best.prefixLength)) {
                best = address;
            }
        }
        return best;
    }

    static Inet4Address replyAddress(List<LanAddress> addresses, InetAddress remote) {
        LanAddress best = replyLanAddress(addresses, null, remote);
        return best != null ? best.address : null;
    }

    private static void closeClient(Socket client) {
        try {
            client.close();
        } catch (IOException ignored) {
        }
    }

    private static void closeHttpSocket(ServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
