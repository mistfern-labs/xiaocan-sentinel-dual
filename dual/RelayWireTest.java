package com.xiaocan.sentinel.dual;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

public final class RelayWireTest {
    public static void main(String[] args) throws Exception {
        String code = RelayWire.generate();
        long now = System.currentTimeMillis();
        JSONObject sample = new JSONObject(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8));
        JSONObject row = firstActive(sample.getJSONArray("rows"));
        String realTitle = row.getString("name");
        RelayWire sender = new RelayWire(code);
        String packet = sender.seal(realTitle, "真实活动样本 active=true", 2, now, false);
        JSONObject event = sender.open(packet, now + 1000);
        if (!realTitle.equals(event.getString("title"))) throw new AssertionError("real sample round trip");
        String ack = new RelayWire(code).sealAck(event.getString("id"), now + 1000);
        if (!"ack".equals(sender.open(ack, now + 1000).getString("kind")))
            throw new AssertionError("ack round trip");
        try { sender.open(packet, now + RelayWire.CACHE_WINDOW + 1); throw new AssertionError("expired accepted"); }
        catch (IOException expected) { }

        JSONArray ledger = new JSONArray();
        int notifications = 0;
        for (int replay = 0; replay < 3; replay++) {
            if (!RelaySeen.notified(ledger, event.getString("id"))) {
                if (!RelaySeen.rememberPending(ledger, event.getString("id"), now, 512))
                    throw new AssertionError("pending dedup state lost");
                notifications++;
                if (!RelaySeen.markNotified(ledger, event.getString("id")))
                    throw new AssertionError("notification state not saved");
            }
        }
        if (notifications != 1) throw new AssertionError("duplicate notification count=" + notifications);

        ArrayList<String> stored = new ArrayList<>();
        AtomicInteger serverIds = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                if ("POST".equals(exchange.getRequestMethod())) {
                    stored.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.US_ASCII));
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    String query = exchange.getRequestURI().getRawQuery();
                    String since = query == null ? "all" : URLDecoder.decode(query.substring(query.indexOf("since=") + 6), StandardCharsets.UTF_8);
                    int start = 0;
                    if (!"all".equals(since)) {
                        for (int i = 0; i < stored.size(); i++) if (stored.get(i).startsWith(since + "\t")) start = i + 1;
                    }
                    StringBuilder body = new StringBuilder();
                    for (int i = start; i < stored.size(); i++) {
                        String[] parts = stored.get(i).split("\t", 2);
                        body.append(new JSONObject().put("event", "message").put("id", parts[0])
                                .put("message", parts[1])).append('\n');
                    }
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            } finally { exchange.close(); }
        });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            RelayWire localSender = new RelayWire(code, origin);
            RelayWire localReceiver = new RelayWire(code, origin);
            localSender.exchange(packet, null);
            stored.set(0, "m1\t" + stored.get(0));
            AtomicInteger received = new AtomicInteger();
            String[] cursor = {""};
            localReceiver.exchange(null, cursor[0], e -> {
                received.incrementAndGet();
                cursor[0] = e.getString("_server_id");
            });
            if (received.get() != 1 || !"m1".equals(cursor[0])) throw new AssertionError("local message poll");
            localReceiver.exchange(ack, null);
            stored.set(1, "m2\t" + stored.get(1));
            AtomicInteger acknowledgements = new AtomicInteger();
            localSender.exchange(null, "m1", e -> {
                if ("ack".equals(e.optString("kind"))) acknowledgements.incrementAndGet();
            });
            if (acknowledgements.get() != 1) throw new AssertionError("local acknowledgement replay");
        } finally { server.stop(0); }
        System.out.println("PASS real sample encryption, local catch-up replay, ack, expiry, duplicate suppression");
    }

    private static JSONObject firstActive(JSONArray rows) throws Exception {
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.getJSONObject(index);
            if (row.optBoolean("active", false)) return row;
        }
        throw new AssertionError("sample contains no active row");
    }
}
