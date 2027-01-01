package io.github.voicegate.relay;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.voicegate.core.Clock;
import io.github.voicegate.core.HeardFrame;
import io.github.voicegate.core.LinkCodes;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.core.ResumeToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HubTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final byte[] MIC = {0x02, 0x00, 9, 8, 7};

    private long now = 1_700_000_000_000L;
    private final Clock clock = () -> now;
    private final ResumeToken tokens = new ResumeToken(new byte[32], clock);
    private final Path dir;
    private Hub hub;

    HubTest(@TempDir Path dir) throws IOException {
        this.dir = dir;
        hub = newHub();
    }

    /** A hub as after a relay restart: same token secret and data folder, nothing in memory. */
    private Hub newHub() throws IOException {
        return new Hub(new LinkCodes(clock, new Random(42)), tokens, new Revocations(dir.resolve("revoked.txt"), clock), clock);
    }

    private static final class FakeBackend implements BackendLink {
        final String server;
        final List<JsonObject> texts = new ArrayList<>();
        final List<byte[]> frames = new ArrayList<>();
        Integer closed;

        FakeBackend(String server) {
            this.server = server;
        }

        @Override public String server() { return server; }
        @Override public void sendText(String json) { texts.add(JsonParser.parseString(json).getAsJsonObject()); }
        @Override public void sendBinary(byte[] frame) { frames.add(frame); }
        @Override public void close(int code) { closed = code; }

        List<JsonObject> sent(String t) {
            return texts.stream().filter(o -> o.get("t").getAsString().equals(t)).toList();
        }
    }

    private static final class FakeBrowser implements BrowserLink {
        final String id;
        final List<JsonObject> texts = new ArrayList<>();
        final List<byte[]> frames = new ArrayList<>();
        Integer closed;

        FakeBrowser(String id) {
            this.id = id;
        }

        @Override public String id() { return id; }
        @Override public void sendText(String json) { texts.add(JsonParser.parseString(json).getAsJsonObject()); }
        @Override public void sendBinary(byte[] frame) { frames.add(frame); }
        @Override public void close(int code) { closed = code; }

        List<JsonObject> sent(String t) {
            return texts.stream().filter(o -> o.get("t").getAsString().equals(t)).toList();
        }

        JsonObject last() {
            return texts.getLast();
        }
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private FakeBackend backend(String server) {
        FakeBackend link = new FakeBackend(server);
        hub.onBackendHello(link);
        return link;
    }

    private void presence(FakeBackend link, UUID uuid, String state) {
        hub.onBackendText(link, json("{\"t\":\"presence\",\"uuid\":\"" + uuid + "\",\"name\":\"Steve\",\"state\":\"" + state + "\"}"));
    }

    /** A browser that said hello with a token for the player. */
    private FakeBrowser resumed(String id, UUID player) {
        FakeBrowser link = new FakeBrowser(id);
        hub.onBrowserText(link, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + tokens.issue(player) + "\",\"lang\":\"en\"}"));
        return link;
    }

    private static void assertStatus(FakeBrowser link, String state, String server) {
        JsonObject status = link.sent("status").getLast();
        assertEquals(state, status.get("state").getAsString());
        if (server == null) assertTrue(status.get("server").isJsonNull());
        else assertEquals(server, status.get("server").getAsString());
    }

    private static void assertSent(FakeBackend link, String t, UUID uuid) {
        assertEquals(uuid.toString(), link.texts.getLast().get("uuid").getAsString());
        assertEquals(t, link.texts.getLast().get("t").getAsString());
    }

    private static byte[] heard(UUID recipient) {
        UUID channel = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        return new HeardFrame(recipient, channel, ALEX, (byte) 1, false, 24f, 1, 2, 3, 7L, new byte[] {5, 6}).encodeForRelay();
    }

    private void mic(FakeBrowser link) {
        hub.onBrowserBinary(link, ByteBuffer.wrap(MIC));
    }

    private static byte[] micFor(UUID player) {
        return MicFrame.browserToBackend(player, ByteBuffer.wrap(MIC));
    }

    @Test
    void codeLinkFlow() {
        FakeBackend a = backend("survival");
        assertEquals(List.of(json("{\"t\":\"welcome\"}")), a.texts);
        FakeBrowser browser = new FakeBrowser("b1");
        hub.onBrowserText(browser, json("{\"t\":\"hello\",\"v\":1,\"lang\":\"en\"}"));
        JsonObject code = browser.sent("code").getFirst();
        assertTrue(code.get("code").getAsString().matches("\\d{6}"));
        assertEquals(now + LinkCodes.TTL_MILLIS, code.get("expiresAt").getAsLong());

        presence(a, STEVE, "ready");
        hub.onBackendText(a, json("{\"t\":\"link\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"code\":\"" + code.get("code").getAsString() + "\"}"));

        assertEquals(List.of(
                json("{\"t\":\"welcome\"}"),
                json("{\"t\":\"linkResult\",\"uuid\":\"" + STEVE + "\",\"ok\":true}"),
                json("{\"t\":\"enable\",\"uuid\":\"" + STEVE + "\"}")), a.texts);
        JsonObject linked = browser.texts.get(1);
        assertEquals("linked", linked.get("t").getAsString());
        assertEquals(STEVE.toString(), linked.get("uuid").getAsString());
        assertEquals("Steve", linked.get("name").getAsString());
        assertEquals(Optional.of(STEVE), tokens.verify(linked.get("token").getAsString()).map(ResumeToken.Claim::player));
        assertEquals("status", browser.texts.get(2).get("t").getAsString());
        assertStatus(browser, "ready", "survival");
    }

    @Test
    void playerNotReportedYetCannotLink() {
        FakeBackend a = backend("survival");
        FakeBrowser browser = new FakeBrowser("b1");
        hub.onBrowserText(browser, json("{\"t\":\"hello\",\"v\":1}"));
        String code = browser.sent("code").getFirst().get("code").getAsString();
        String link = "{\"t\":\"link\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"code\":\"" + code + "\"}";

        hub.onBackendText(a, json(link));
        assertEquals(json("{\"t\":\"linkResult\",\"uuid\":\"" + STEVE + "\",\"ok\":false,\"reason\":\"unavailable\"}"), a.texts.getLast());
        assertTrue(a.sent("enable").isEmpty());
        assertTrue(browser.sent("linked").isEmpty());

        // That reply left the code untouched, so it still works once the player is reported.
        presence(a, STEVE, "ready");
        hub.onBackendText(a, json(link));
        assertTrue(a.sent("linkResult").getLast().get("ok").getAsBoolean());
    }

    @Test
    void tokenResumeWaitsUntilReady() {
        FakeBackend a = backend("survival");
        String token = tokens.issue(STEVE);
        FakeBrowser browser = new FakeBrowser("b1");
        hub.onBrowserText(browser, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));

        JsonObject linked = browser.texts.getFirst();
        assertEquals("linked", linked.get("t").getAsString());
        assertEquals(STEVE.toString(), linked.get("uuid").getAsString());
        assertEquals(token, linked.get("token").getAsString());
        assertStatus(browser, "waiting", null);
        assertTrue(a.sent("enable").isEmpty());

        presence(a, STEVE, "ready");
        assertSent(a, "enable", STEVE);
        assertStatus(browser, "ready", "survival");
    }

    @Test
    void fastSwitchKeepsNewestBackend() {
        FakeBackend a = backend("lobby");
        FakeBackend b = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);
        assertSent(a, "enable", STEVE);

        presence(b, STEVE, "ready");
        presence(a, STEVE, "gone");

        assertSent(b, "enable", STEVE);
        assertStatus(browser, "ready", "survival");
        mic(browser);
        assertEquals(1, b.frames.size());
        assertArrayEquals(micFor(STEVE), b.frames.getFirst());
        assertTrue(a.frames.isEmpty());
    }

    @Test
    void rosterRebuildsAfterReconnect() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);
        hub.onBackendClosed(a);
        assertStatus(browser, "waiting", null);

        FakeBackend again = backend("survival");
        hub.onBackendText(again, json("{\"t\":\"roster\",\"players\":[{\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"state\":\"ready\"}]}"));

        assertSent(again, "enable", STEVE);
        assertStatus(browser, "ready", "survival");
        mic(browser);
        assertEquals(1, again.frames.size());
    }

    @Test
    void rosterClearsPlayersMissingFromIt() {
        FakeBackend a = backend("lobby");
        FakeBackend b = backend("survival");
        presence(a, STEVE, "ready");
        presence(a, ALEX, "ready");
        FakeBrowser steve = resumed("b1", STEVE);
        FakeBrowser alex = resumed("b2", ALEX);
        presence(b, ALEX, "ready");

        hub.onBackendText(a, json("{\"t\":\"roster\",\"players\":[]}"));

        assertStatus(steve, "waiting", null);
        assertStatus(alex, "ready", "survival");
        mic(steve);
        mic(alex);
        assertTrue(a.frames.isEmpty());
        assertEquals(1, b.frames.size());
        assertArrayEquals(micFor(ALEX), b.frames.getFirst());
    }

    @Test
    void secondSessionReplacesFirst() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser first = resumed("b1", STEVE);
        FakeBrowser second = resumed("b2", STEVE);

        assertEquals(json("{\"t\":\"status\",\"state\":\"replaced\",\"server\":null}"), first.last());
        assertEquals(4002, first.closed);
        assertNull(second.closed);
        assertStatus(second, "ready", "survival");

        hub.onBackendBinary(a, ByteBuffer.wrap(heard(STEVE)));
        assertTrue(first.frames.isEmpty());
        assertEquals(1, second.frames.size());
        mic(first);
        assertTrue(a.frames.isEmpty());

        hub.onBrowserClosed(first);
        assertTrue(a.sent("disable").isEmpty());
        mic(second);
        assertEquals(1, a.frames.size());
    }

    @Test
    void heardFrameRoutedWithoutRecipient() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);
        byte[] frame = heard(STEVE);

        hub.onBackendBinary(a, ByteBuffer.wrap(frame));

        assertEquals(1, browser.frames.size());
        byte[] out = browser.frames.getFirst();
        assertEquals(frame.length - 16, out.length);
        assertEquals(0x01, out[0]);
        assertArrayEquals(Arrays.copyOfRange(frame, 17, frame.length), Arrays.copyOfRange(out, 1, out.length));

        hub.onBackendBinary(a, ByteBuffer.wrap(heard(ALEX)));
        assertEquals(1, browser.frames.size());
    }

    @Test
    void micDroppedWhenNotEnabled() {
        FakeBackend a = backend("survival");
        FakeBrowser stranger = new FakeBrowser("b0");
        hub.onBrowserText(stranger, json("{\"t\":\"hello\",\"v\":1}"));
        presence(a, STEVE, "mod");
        FakeBrowser browser = resumed("b1", STEVE);

        mic(stranger);
        mic(browser);
        assertTrue(a.frames.isEmpty());

        presence(a, STEVE, "ready");
        mic(browser);
        assertEquals(1, a.frames.size());
        assertArrayEquals(micFor(STEVE), a.frames.getFirst());
    }

    @Test
    void modStateDisables() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);

        presence(a, STEVE, "mod");

        assertStatus(browser, "mod", "survival");
        assertSent(a, "disable", STEVE);
        mic(browser);
        assertTrue(a.frames.isEmpty());
    }

    @Test
    void browserControlForwardedWithUuid() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);

        // A uuid sent by the page is overwritten, so a browser cannot act for another player.
        hub.onBrowserText(browser, json("{\"t\":\"deafen\",\"on\":true,\"uuid\":\"" + ALEX + "\"}"));
        assertEquals(json("{\"t\":\"deafen\",\"on\":true,\"uuid\":\"" + STEVE + "\"}"), a.texts.getLast());
        hub.onBrowserText(browser, json("{\"t\":\"group\",\"op\":\"join\",\"id\":\"g1\",\"password\":\"pw\"}"));
        assertEquals(json("{\"t\":\"group\",\"op\":\"join\",\"id\":\"g1\",\"password\":\"pw\",\"uuid\":\"" + STEVE + "\"}"), a.texts.getLast());

        hub.onBackendText(a, json("{\"t\":\"vstate\",\"uuid\":\"" + STEVE + "\",\"disabled\":false,\"group\":null,\"groups\":[]}"));
        JsonObject vstate = browser.last();
        assertEquals("vstate", vstate.get("t").getAsString());
        assertFalse(vstate.has("uuid"));
        assertFalse(vstate.get("disabled").getAsBoolean());
        assertTrue(vstate.get("group").isJsonNull());
        assertEquals(new JsonArray(), vstate.get("groups"));

        hub.onBackendText(a, json("{\"t\":\"pose\",\"uuid\":\"" + STEVE + "\",\"x\":1.5,\"y\":64.0,\"z\":-3.25,\"yaw\":90.0,\"pitch\":0.0}"));
        assertEquals(json("{\"t\":\"pose\",\"x\":1.5,\"y\":64.0,\"z\":-3.25,\"yaw\":90.0,\"pitch\":0.0}"), browser.last());

        hub.onBackendText(a, json("{\"t\":\"groupResult\",\"uuid\":\"" + STEVE + "\",\"ok\":false,\"reason\":\"password\"}"));
        assertEquals(json("{\"t\":\"groupResult\",\"ok\":false,\"reason\":\"password\"}"), browser.last());
    }

    @Test
    void namesForwardedWithoutUuid() {
        FakeBackend a = backend("lobby");
        FakeBackend b = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);

        hub.onBackendText(a, json("{\"t\":\"names\",\"uuid\":\"" + STEVE + "\",\"names\":{\"" + ALEX + "\":\"Alex\"}}"));
        assertEquals(json("{\"t\":\"names\",\"names\":{\"" + ALEX + "\":\"Alex\"}}"), browser.last());

        presence(b, STEVE, "ready");
        hub.onBackendText(a, json("{\"t\":\"names\",\"uuid\":\"" + STEVE + "\",\"names\":{\"" + ALEX + "\":\"Other\"}}"));
        assertEquals(1, browser.sent("names").size(), "only the player's current backend may name speakers");
    }

    @Test
    void unlinkDisables() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        String token = tokens.issue(STEVE);
        FakeBrowser browser = new FakeBrowser("b1");
        hub.onBrowserText(browser, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));

        hub.onBrowserText(browser, json("{\"t\":\"unlink\"}"));

        assertSent(a, "disable", STEVE);
        hub.onBackendBinary(a, ByteBuffer.wrap(heard(STEVE)));
        assertTrue(browser.frames.isEmpty());
        mic(browser);
        assertTrue(a.frames.isEmpty());
        presence(a, STEVE, "ready");
        assertEquals(1, a.sent("enable").size());
    }

    @Test
    void unlinkedTokenCannotRejoinEvenAfterRestart() throws IOException {
        presence(backend("survival"), STEVE, "ready");
        String token = tokens.issue(STEVE);
        FakeBrowser browser = new FakeBrowser("b1");
        hub.onBrowserText(browser, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));
        hub.onBrowserText(browser, json("{\"t\":\"unlink\"}"));
        now += 1000;

        FakeBrowser copy = new FakeBrowser("b2");
        hub.onBrowserText(copy, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));
        assertTrue(copy.sent("linked").isEmpty());
        assertEquals(1, copy.sent("code").size());

        hub = newHub();
        FakeBrowser later = new FakeBrowser("b3");
        hub.onBrowserText(later, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));
        assertTrue(later.sent("linked").isEmpty());

        // Tokens issued after the unlink still work.
        assertEquals(1, resumed("b4", STEVE).sent("linked").size());
    }

    @Test
    void pageUnlinkIsAnswered() {
        presence(backend("survival"), STEVE, "ready");
        FakeBrowser page = resumed("b1", STEVE);
        hub.onBrowserText(page, json("{\"t\":\"unlink\"}"));
        // The page keeps its connection open until this arrives, so the unlink cannot get lost behind a close.
        assertEquals("unlinked", page.last().get("t").getAsString());
    }

    @Test
    void unlinkThatCouldNotBeSavedIsSavedLater() throws IOException {
        // The folder is missing, so nothing can be written yet.
        Path file = dir.resolve("data").resolve("revoked.txt");
        hub = new Hub(new LinkCodes(clock, new Random(42)), tokens, new Revocations(file, clock), clock);
        presence(backend("survival"), STEVE, "ready");
        FakeBrowser page = resumed("b1", STEVE);
        String token = page.sent("linked").getFirst().get("token").getAsString();
        hub.onBrowserText(page, json("{\"t\":\"unlink\"}"));
        String hello = "{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}";
        FakeBrowser copy = new FakeBrowser("b2");
        hub.onBrowserText(copy, json(hello));
        assertTrue(copy.sent("linked").isEmpty(), "held in memory meanwhile");

        Files.createDirectories(file.getParent());
        hub.onBrowserText(new FakeBrowser("b3"), json(hello));
        hub = new Hub(new LinkCodes(clock, new Random(42)), tokens, new Revocations(file, clock), clock);
        FakeBrowser later = new FakeBrowser("b4");
        hub.onBrowserText(later, json(hello));
        assertTrue(later.sent("linked").isEmpty(), "saved once the folder could be written, so it holds after a restart");
    }

    @Test
    void unlinkFromTheGameCutsOffThePage() throws IOException {
        FakeBackend a = backend("survival");
        FakeBackend b = backend("creative");
        presence(a, STEVE, "ready");
        FakeBrowser page = resumed("b1", STEVE);
        String token = page.sent("linked").getFirst().get("token").getAsString();
        String unlink = "{\"t\":\"unlink\",\"uuid\":\"" + STEVE + "\"}";

        hub.onBackendText(b, json(unlink));
        assertTrue(page.sent("code").isEmpty(), "only the server the player is on may unlink them");
        assertTrue(b.sent("unlinked").isEmpty());

        hub.onBackendText(a, json(unlink));
        assertEquals(1, a.sent("disable").size());
        assertEquals(1, a.sent("unlinked").size());
        assertEquals("code", page.last().get("t").getAsString());
        mic(page);
        assertTrue(a.frames.isEmpty());

        hub = newHub();
        FakeBrowser later = new FakeBrowser("b2");
        hub.onBrowserText(later, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));
        assertTrue(later.sent("linked").isEmpty());
    }

    @Test
    void unlinkFromTheGameWorksWithNoPageOpen() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        String token = tokens.issue(STEVE);
        hub.onBackendText(a, json("{\"t\":\"unlink\",\"uuid\":\"" + STEVE + "\"}"));
        assertEquals(1, a.sent("unlinked").size());
        FakeBrowser page = new FakeBrowser("b1");
        hub.onBrowserText(page, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));
        assertEquals("code", page.last().get("t").getAsString());
    }

    @Test
    void anotherRelaysUnlinksSurviveAWrite() throws IOException {
        // Two containers share the file while one replaces the other.
        Hub other = newHub();
        presence(backend("survival"), STEVE, "ready");
        String steve = tokens.issue(STEVE);
        String alex = tokens.issue(ALEX);
        hub.onBrowserText(resumed("b1", STEVE), json("{\"t\":\"unlink\"}"));
        hub = other;
        FakeBrowser stale = new FakeBrowser("b2");
        hub.onBrowserText(stale, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + steve + "\"}"));
        assertEquals("code", stale.last().get("t").getAsString(), "the other relay started before that unlink");
        hub.onBrowserText(resumed("b3", ALEX), json("{\"t\":\"unlink\"}"));

        hub = newHub();
        for (String token : List.of(steve, alex)) {
            FakeBrowser page = new FakeBrowser(token);
            hub.onBrowserText(page, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + token + "\"}"));
            assertEquals("code", page.last().get("t").getAsString());
        }
    }

    @Test
    void damagedRevocationFileStillLoads() throws IOException {
        byte[] good = ("\n" + STEVE + " " + now + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] file = new byte[good.length + 2];
        file[0] = (byte) 0xff;
        file[1] = (byte) 0xc3;
        System.arraycopy(good, 0, file, 2, good.length);
        Files.write(dir.resolve("revoked.txt"), file);
        hub = newHub();
        assertTrue(resumed("b1", STEVE).sent("linked").isEmpty());
    }

    @Test
    void pingIsAnsweredAndASecondHelloIgnored() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser page = resumed("b1", STEVE);
        hub.onBrowserText(page, json("{\"t\":\"ping\"}"));
        assertEquals("pong", page.last().get("t").getAsString());
        hub.onBrowserText(page, json("{\"t\":\"hello\",\"v\":1}"));
        assertTrue(page.sent("code").isEmpty());
        assertTrue(a.sent("disable").isEmpty());
    }

    @Test
    void newLinkVoidsOlderTokens() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        String old = tokens.issue(STEVE);
        now += 1000;
        FakeBrowser browser = new FakeBrowser("b1");
        hub.onBrowserText(browser, json("{\"t\":\"hello\",\"v\":1}"));
        String code = browser.sent("code").getFirst().get("code").getAsString();
        hub.onBackendText(a, json("{\"t\":\"link\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"code\":\"" + code + "\"}"));
        String fresh = browser.sent("linked").getFirst().get("token").getAsString();

        FakeBrowser stale = new FakeBrowser("b2");
        hub.onBrowserText(stale, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + old + "\"}"));
        assertTrue(stale.sent("linked").isEmpty());
        FakeBrowser same = new FakeBrowser("b3");
        hub.onBrowserText(same, json("{\"t\":\"hello\",\"v\":1,\"token\":\"" + fresh + "\"}"));
        assertEquals(1, same.sent("linked").size());
    }

    @Test
    void floodingPageGetsOnlyTheMicBudget() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);

        for (int i = 0; i < 10_000; i++) mic(browser);
        assertEquals(Hub.MIC_BURST, a.frames.size());
        // Ten frames every millisecond for a second: the burst is spent, so only the refill gets through.
        for (int ms = 0; ms < 1000; ms++) {
            now++;
            for (int i = 0; i < 10; i++) mic(browser);
        }
        int budget = Hub.MIC_BURST + Hub.MIC_PER_SECOND;
        assertTrue(a.frames.size() <= budget && a.frames.size() >= budget - 1, String.valueOf(a.frames.size()));
        assertEquals(20_000 - a.frames.size(), hub.takeLimited());
        assertNull(a.closed);
        int sent = a.frames.size();
        now += 1000;

        // A page talking at the normal 50 frames a second loses nothing.
        for (int i = 0; i < 500; i++) {
            now += 20;
            mic(browser);
        }
        assertEquals(sent + 500, a.frames.size());
    }

    @Test
    void floodingPageGetsOnlyTheControlBudget() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);
        for (int i = 0; i < 1000; i++) hub.onBrowserText(browser, json("{\"t\":\"deafen\",\"on\":true}"));
        assertEquals(Hub.CONTROL_BURST, a.sent("deafen").size());

        FakeBrowser codes = new FakeBrowser("b2");
        hub.onBrowserText(codes, json("{\"t\":\"hello\",\"v\":1}"));
        for (int i = 0; i < 1000; i++) hub.onBrowserText(codes, json("{\"t\":\"newCode\"}"));
        // One code from the hello, then one per allowed newCode.
        assertEquals(1 + Hub.CONTROL_BURST, codes.sent("code").size());
        now += 1000;
        for (int i = 0; i < 1000; i++) hub.onBrowserText(codes, json("{\"t\":\"newCode\"}"));
        assertEquals(1 + 2 * Hub.CONTROL_BURST, codes.sent("code").size());
    }

    @Test
    void rosterEndsSessionsWhosePageIsGone() {
        FakeBackend a = backend("survival");
        FakeBrowser steve = resumed("b1", STEVE);
        // The relay restarted: the game server still runs Alex's session, but Alex's page has not come back.
        hub.onBackendText(a, json("{\"t\":\"roster\",\"players\":[{\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"state\":\"ready\"},"
                + "{\"uuid\":\"" + ALEX + "\",\"name\":\"Alex\",\"state\":\"ready\"},"
                + "{\"uuid\":\"00000000-0000-0000-0000-000000000003\",\"name\":\"Kai\",\"state\":\"mod\"}]}"));

        assertEquals(List.of(STEVE.toString()), a.sent("enable").stream().map(m -> m.get("uuid").getAsString()).toList());
        assertEquals(List.of(ALEX.toString()), a.sent("disable").stream().map(m -> m.get("uuid").getAsString()).toList());
        assertStatus(steve, "ready", "survival");

        FakeBrowser alex = resumed("b2", ALEX);
        assertSent(a, "enable", ALEX);
        assertStatus(alex, "ready", "survival");
    }

    @Test
    void statusCarriesTheName() {
        FakeBackend a = backend("survival");
        FakeBrowser browser = resumed("b1", STEVE);
        assertTrue(browser.sent("linked").getFirst().get("name").isJsonNull(), "offline, so the relay does not know the name yet");
        assertTrue(browser.sent("status").getLast().get("name").isJsonNull());
        presence(a, STEVE, "ready");
        assertEquals("Steve", browser.sent("status").getLast().get("name").getAsString());
    }

    @Test
    void badFramesAreDropped() {
        FakeBackend a = backend("survival");
        presence(a, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);

        hub.onBrowserBinary(browser, ByteBuffer.wrap(new byte[] {0x02}));
        hub.onBrowserBinary(browser, ByteBuffer.wrap(new byte[] {0x07, 0x00, 1}));
        hub.onBrowserBinary(browser, ByteBuffer.wrap(new byte[] {0x02, 0x02, 1}));
        hub.onBackendBinary(a, ByteBuffer.wrap(new byte[] {0x01, 0, 0, 0}));
        assertTrue(a.frames.isEmpty());
        assertTrue(browser.frames.isEmpty());

        FakeBrowser odd = new FakeBrowser("b2");
        hub.onBrowserText(odd, json("{\"v\":1}"));
        hub.onBrowserText(odd, json("{\"t\":\"hello\",\"token\":{\"x\":1}}"));
        assertEquals("code", odd.last().get("t").getAsString());
    }

    @Test
    void newerHelloReplacesOlderBackend() {
        FakeBackend old = backend("survival");
        presence(old, STEVE, "ready");
        FakeBrowser browser = resumed("b1", STEVE);

        FakeBackend fresh = backend("survival");
        assertEquals(4002, old.closed);
        assertNull(fresh.closed);
        assertStatus(browser, "waiting", null);
        presence(old, STEVE, "ready");
        assertStatus(browser, "waiting", null);

        presence(fresh, STEVE, "ready");
        hub.onBackendClosed(old);
        assertStatus(browser, "ready", "survival");
        mic(browser);
        assertTrue(old.frames.isEmpty());
        assertEquals(1, fresh.frames.size());
    }
}
