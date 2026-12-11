package net.airplus.via;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads a 1.7+ server status response using the supplied announced protocol (47 by default), and
 * decides from one or two of them which version to join as (see {@link #decide}). A proxy can tailor
 * its reply to the announcement; status alone does not establish login support. Decisions are kept
 * for a few minutes per address.
 */
public final class ViaDetect {
    private ViaDetect() { }

    private static final long KEEP_MS = 5 * 60 * 1000L;
    private static final Map<String, long[]> CACHE = new ConcurrentHashMap<>();

    /** A recent answer for this address, or null. */
    public static Integer cached(String key) {
        long[] entry = CACHE.get(key);
        if (entry == null || System.currentTimeMillis() - entry[1] > KEEP_MS) return null;
        return (int) entry[0];
    }

    public static void remember(String key, int protocol) {
        CACHE.put(key, new long[]{protocol, System.currentTimeMillis()});
    }

    public static void forget(String key) {
        CACHE.remove(key);
    }

    /**
     * Pings the server; blocks for at most about twice the timeout.
     *
     * <p>The supplied protocol lets diagnostics compare how a proxy responds to different client
     * announcements. Neither response proves that an authenticated login will succeed.</p>
     *
     * @param host  the host name to put in the handshake (what the player typed, after SRV lookup)
     * @param probe the protocol to announce, or null to announce 47
     * @return what the server reported, or null when it did not answer properly
     */
    public static Reply status(InetAddress address, int port, String host, int timeoutMs, Integer probe) {
        int announced = probe == null || probe <= 0 ? 47 : probe;
        ViaClient.debug("ping: {}:{} host={} announcing protocol {}", address.getHostAddress(), port,
                host, announced);
        long started = System.currentTimeMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            OutputStream out = socket.getOutputStream();

            ByteArrayOutputStream handshake = new ByteArrayOutputStream();
            writeVarInt(handshake, 0x00);
            writeVarInt(handshake, announced);
            writeString(handshake, host == null ? address.getHostAddress() : host);
            handshake.write((port >> 8) & 0xFF);
            handshake.write(port & 0xFF);
            writeVarInt(handshake, 1);
            writeFrame(out, handshake.toByteArray());
            writeFrame(out, new byte[]{0x00});
            out.flush();

            DataInputStream in = new DataInputStream(socket.getInputStream());
            int length = readVarInt(in);
            ViaClient.debug("ping: reply frame length={} after {} ms",
                    length, System.currentTimeMillis() - started);
            if (length <= 0 || length > 0x200000) return null;
            byte[] frame = new byte[length];
            in.readFully(frame);
            DataInputStream body = new DataInputStream(new java.io.ByteArrayInputStream(frame));
            int packetId = readVarInt(body);
            ViaClient.debug("ping: reply packet id=0x{}", Integer.toHexString(packetId));
            if (packetId != 0x00) return null;
            int jsonLength = readVarInt(body);
            if (jsonLength <= 0 || jsonLength > length) return null;
            byte[] json = new byte[jsonLength];
            body.readFully(json);
            String text = new String(json, StandardCharsets.UTF_8);
            // Do not dump MOTDs/player samples; only version metadata is relevant to this probe.
            JsonElement root = new JsonParser().parse(text);
            if (root == null || !root.isJsonObject()) return null;
            JsonObject object = root.getAsJsonObject();
            if (!object.has("version") || !object.get("version").isJsonObject()) return null;
            JsonObject version = object.getAsJsonObject("version");
            if (!version.has("protocol")) return null;
            int protocol = version.get("protocol").getAsInt();
            String name = version.has("name") ? version.get("name").getAsString() : "?";
            ViaClient.debug("ping: server says version={} protocol={}", name, protocol);
            return new Reply(protocol, name);
        } catch (Exception e) {
            ViaClient.LOGGER.info("Version check of {}:{} failed after {} ms: {}",
                    host, port, System.currentTimeMillis() - started, e.toString());
            return null;
        }
    }

    /** The protocol number alone (see {@link #status}). */
    public static Integer ping(InetAddress address, int port, String host, int timeoutMs, Integer probe) {
        Reply reply = status(address, port, host, timeoutMs, probe);
        return reply == null ? null : reply.protocol;
    }

    /** A status response's version: the protocol number and the name the server gives itself. */
    public static final class Reply {
        public final int protocol;
        public final String name;

        public Reply(int protocol, String name) {
            this.protocol = protocol;
            this.name = name == null ? "?" : name;
        }
    }

    private static final java.util.regex.Pattern VERSION_IN_NAME =
            java.util.regex.Pattern.compile("(\\d+\\.\\d+(?:\\.\\d+)?)(?:\\.x)?");

    /**
     * Which version to join as, from how the server answered a ping announced as 1.8 and (when 1.8
     * was accepted) one announced as the newest version.
     *
     * <p>A server that does not accept 1.8 answers the first ping with its own number, and that is
     * the answer. A server that accepts 1.8 can be a 1.8 server, or a newer one with its own
     * compatibility layer; the first ping cannot tell them apart. The second can when the server
     * names exactly one version itself ("Paper 26.3") and that version is newer than 1.8: it either
     * echoes the announced number or answers with the number of the version it names. A name with a
     * range or with several versions (proxies, "Requires MC 1.8 / 1.21") stays on native 1.8, whatever
     * number comes back, because there 1.8 is a version the server means to serve.</p>
     *
     * @return the version to translate to, or null for native 1.8
     */
    public static com.viaversion.viaversion.api.protocol.version.ProtocolVersion decide(Reply asNative, Reply asNewest, com.viaversion.viaversion.api.protocol.version.ProtocolVersion newest) {
        if (asNative == null) return null;
        int nativeProtocol = ViaVersions.nativeVersion().getVersion();
        if (asNative.protocol != nativeProtocol) return ViaVersions.fromServerProtocol(asNative.protocol);
        if (asNewest == null || newest == null || asNewest.protocol == nativeProtocol) return null;
        // What the server calls itself, when it names exactly one version.
        java.util.Set<String> named = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher matcher = VERSION_IN_NAME.matcher(asNewest.name);
        while (matcher.find()) named.add(matcher.group(1));
        com.viaversion.viaversion.api.protocol.version.ProtocolVersion single = named.size() == 1 ? ViaVersions.parse(named.iterator().next()) : null;
        if (single == null || !single.newerThan(ViaVersions.nativeVersion())) return null;
        if (asNewest.protocol == newest.getVersion()) return single;
        // Its own number: taken only when the name agrees. A proxy answers a protocol it does not
        // know with the newest one it does, and names a range ("Velocity 1.7.2-1.21.11").
        com.viaversion.viaversion.api.protocol.version.ProtocolVersion own = ViaVersions.fromServerProtocol(asNewest.protocol);
        return single.equals(own) ? own : null;
    }

    private static void writeFrame(OutputStream out, byte[] data) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        writeVarInt(frame, data.length);
        frame.write(data);
        out.write(frame.toByteArray());
    }

    private static void writeString(ByteArrayOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.write(bytes);
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    private static int readVarInt(InputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int b = in.read();
            if (b < 0) throw new IOException("end of stream");
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("VarInt too long");
    }
}
