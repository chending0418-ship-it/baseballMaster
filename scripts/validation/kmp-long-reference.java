import cc.baseballmaster.core.*;
import cc.baseballmaster.scoring.OfflineMatch;
import cc.baseballmaster.scoring.rules.MatchHeader;
import cc.baseballmaster.scoring.rules.MatchRecordKt;
import kotlinx.serialization.json.*;
import static kotlinx.serialization.json.JsonElementKt.JsonPrimitive;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/** Uses the two existing binaries directly. One bounded, synthetic nine-inning series. */
class LongReference {
    static final Json OLD = cc.baseballmaster.core.ScoringKt.getGameJson();
    static final Json SHARED = cc.baseballmaster.scoring.rules.ScoringKt.getGameJson();
    static final List<JsonObject> edits = new ArrayList<>();
    static final Map<String, String> oldAuditIDs = new LinkedHashMap<>();
    static final Map<String, String> newAuditIDs = new LinkedHashMap<>();
    static int step;
    static long androidNanos, kmpNanos;

    static String text(JsonObject item, String key) {
        return ((JsonPrimitive) item.get(key)).getContent();
    }

    static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError("step " + step + " " + message);
    }

    static void compare(String path, JsonElement reference, JsonElement current) {
        if (Objects.equals(reference, current)) return;
        if (reference instanceof JsonObject a && current instanceof JsonObject b) {
            var keys = new TreeSet<>(a.keySet());
            keys.addAll(b.keySet());
            for (String key : keys) compare(path + "." + key, a.get(key), b.get(key));
        }
        if (reference instanceof JsonArray a && current instanceof JsonArray b) {
            require(a.size() == b.size(), path + " sizes " + a.size() + "/" + b.size());
            for (int i = 0; i < a.size(); i++) compare(path + "[" + i + "]", a.get(i), b.get(i));
        }
        throw new AssertionError("step " + step + " " + path + " old=" + brief(reference) + " kmp=" + brief(current));
    }

    static String brief(JsonElement value) {
        String text = String.valueOf(value);
        return text.substring(0, Math.min(text.length(), 180));
    }

    // Only normalize internal revision IDs and creation times, after checking their links.
    // Operation IDs, original pitch timestamps, reasons, applied IDs, summaries and records remain.
    static JsonObject normalized(JsonObject raw, JsonObject op, Map<String, String> mapping) {
        var revisions = (JsonArray) raw.get("historyRevisions");
        var labels = (JsonArray) raw.get("correctionRevisions");
        require(revisions.size() == edits.size() && labels.size() == edits.size(), "audit length");
        if (edits.isEmpty()) return raw;
        var copy = new LinkedHashMap<>(raw);
        var recorded = new ArrayList<JsonElement>();
        var descriptions = new ArrayList<JsonElement>();
        for (int i = 0; i < edits.size(); i++) {
            var rev = (JsonObject) revisions.get(i);
            var change = edits.get(i);
            String key = text(change, "id");
            String id = text(rev, "id");
            String reason = text(rev, "reason");
            String at = text(rev, "at");
            require(!id.isBlank() && Long.parseLong(at) > 0, "missing audit identity or time");
            require(reason.equals(text(change, "reason")), "correction reason");
            require(labels.get(i).equals(JsonPrimitive(at + " · " + reason)), "unlinked correction label");
            String link = key + "@" + at;
            String previous = mapping.putIfAbsent(id, link);
            require(previous == null || previous.equals(link), "reused audit ID or unstable creation time");
            var line = new LinkedHashMap<>(rev);
            line.put("id", change.get("id"));
            line.put("at", change.get("at"));
            recorded.add(new JsonObject(line));
            descriptions.add(JsonPrimitive(text(change, "at") + " · " + reason));
        }
        require(mapping.size() == edits.size(), "audit ID changed on a later step");
        copy.put("historyRevisions", new JsonArray(recorded));
        copy.put("correctionRevisions", new JsonArray(descriptions));
        if (op == edits.get(edits.size() - 1)) {
            JsonElement expectedTime = mapping == oldAuditIDs
                ? ((JsonObject) revisions.get(revisions.size() - 1)).get("at") : op.get("at");
            require(raw.get("updatedAt").equals(expectedTime), "unlinked game update time");
            copy.put("updatedAt", op.get("at"));
        }
        return new JsonObject(copy);
    }

    static Game applyNative(Game game, JsonObject op) {
        String action = text(op, "action");
        String id = text(op, "id");
        if (action.equals("correct")) {
            int index = 0;
            while (!game.getJournal().get(index).getId().equals(text(op, "target"))) index++;
            var old = game.getJournal().get(index).getCommand();
            require(old.getKind().equals("pitch"), "wrong correction target");
            var fields = new LinkedHashMap<>((JsonObject) OLD.encodeToJsonElement(Command.Companion.serializer(), old));
            fields.put("pitch", op.get("replacement"));
            var command = OLD.decodeFromJsonElement(Command.Companion.serializer(), new JsonObject(fields));
            return MatchEngine.INSTANCE.correct(game, index, command, text(op, "reason"), false);
        }
        if (action.equals("revert")) {
            var draft = History.INSTANCE.revertingDraft(game);
            return History.INSTANCE.commit(game, draft.copy(draft.getGameID(), draft.getBaseRevision(),
                draft.getCheckpoint(), draft.getRecords(), text(op, "reason"),
                draft.getAddedHomePlayers(), draft.getAddedAwayPlayers()));
        }
        var fields = new LinkedHashMap<String, JsonElement>();
        fields.put("at", op.get("at"));
        switch (action) {
            case "ball", "calledStrike", "swingingStrike", "foul" -> {
                fields.put("kind", JsonPrimitive("pitch"));
                fields.put("pitch", op.get("action"));
            }
            case "pitcher", "pinchRunner" -> {
                fields.put("kind", op.get("action"));
                fields.put("playerID", op.get("playerID"));
                if (action.equals("pinchRunner")) fields.put("position", op.get("position"));
            }
            case "confirm" -> {
                fields.put("kind", JsonPrimitive("decision"));
                fields.put("flag", JsonPrimitive(true));
            }
            default -> throw new IllegalArgumentException(action);
        }
        var command = OLD.decodeFromJsonElement(Command.Companion.serializer(), new JsonObject(fields));
        return MatchEngine.INSTANCE.apply(game, command, id, false);
    }

    static void verifyState(Game old, cc.baseballmaster.scoring.rules.Game game, JsonObject op) throws Exception {
        var reference = (JsonObject) OLD.encodeToJsonElement(Game.Companion.serializer(), old);
        var actual = (JsonObject) SHARED.encodeToJsonElement(
            cc.baseballmaster.scoring.rules.Game.Companion.serializer(), game);
        var normalized = normalized(actual, op, newAuditIDs);
        compare("game", normalized(reference, op, oldAuditIDs), normalized);
        // Both projections are derived getters. The ordinary Game serializer omits them.
        require(old.getPitcher().getId().equals(game.getPitcher().getId()), "pitcher");
        require(old.getBatter().getId().equals(game.getBatter().getId()), "batter");
        var digest = MessageDigest.getInstance("SHA-256").digest(normalized.toString().getBytes(StandardCharsets.UTF_8));
        var row = new LinkedHashMap<String, JsonElement>();
        row.put("step", JsonPrimitive(step));
        if (op != null) row.put("id", op.get("id"));
        row.put("action", op == null ? JsonPrimitive("opening") : op.get("action"));
        row.put("fields", JsonPrimitive(normalized.size()));
        row.put("entries", JsonPrimitive(old.getEntries().size()));
        row.put("journal", JsonPrimitive(old.getJournal().size()));
        row.put("audit", JsonPrimitive(edits.size()));
        row.put("stateSha256", JsonPrimitive(HexFormat.of().formatHex(digest)));
        row.put("frame", MatchRecordKt.frame(game));
        System.out.println(new JsonObject(row));
    }

    static JsonObject evaluate(OfflineMatch engine, Map<String, JsonElement> request) {
        return (JsonObject) Json.Default.parseToJsonElement(engine.evaluate(new JsonObject(request).toString()));
    }

    // Four pitches only. The sandbox denies network and file writes before either engine loads.
    static void guard(Game old, JsonArray groups, Path destination) throws Exception {
        require(!Files.exists(destination), "guard must target a fresh temporary path");
        try {
            Files.createFile(destination);
            throw new AssertionError("sandbox permitted file creation");
        } catch (java.nio.file.FileSystemException denied) {
            require(!Files.exists(destination), "sandbox probe wrote data");
        }
        var first = (JsonObject) ((JsonObject) groups.get(0)).get("request");
        var pitches = (JsonArray) first.get("steps");
        require(pitches.size() == 4, "expected four original pitches");
        for (JsonElement input : pitches) old = applyNative(old, (JsonObject) input);
        var snapshot = OLD.encodeToString(Game.Companion.serializer(), old);
        var engine = new OfflineMatch();
        var saved = evaluate(engine, first);
        require(saved.get("ok").equals(JsonPrimitive(true)), "first walk failed");
        var retry = new LinkedHashMap<>((JsonObject) ((JsonObject) groups.get(1)).get("request"));
        retry.put("steps", new JsonArray(List.of()));
        retry.put("record", saved.get("record"));
        var unexpected = new LinkedHashMap<>((JsonObject) pitches.get(0));
        unexpected.put("action", JsonPrimitive("calledStrike"));
        var access = new LinkedHashMap<>((JsonObject) retry.get("access"));
        access.put("canWrite", JsonPrimitive(false));
        var failures = new LinkedHashMap<String, JsonElement>();
        for (String error : List.of("ID_CONFLICT", "ACCESS_DENIED", "DAMAGED_RECORD")) {
            var invalid = new LinkedHashMap<>(retry);
            switch (error) {
                case "ID_CONFLICT" -> invalid.put("steps", new JsonArray(List.of(new JsonObject(unexpected))));
                case "ACCESS_DENIED" -> invalid.put("access", new JsonObject(access));
                case "DAMAGED_RECORD" -> invalid.put("record", JsonPrimitive(text(saved, "record") + "!"));
            }
            var response = evaluate(engine, invalid);
            require(error.equals(text(response, "error")) && response.get("ok").equals(JsonPrimitive(false)),
                "unexpected rejection " + response.get("error"));
            require(Collections.disjoint(response.keySet(), Set.of("record", "state", "trace", "result")),
                "failed action returned a partial match");
            var restored = evaluate(engine, retry);
            compare("unchanged record", saved.get("record"), restored.get("record"));
            compare("unchanged frame", saved.get("result"), restored.get("result"));
            require(snapshot.equals(OLD.encodeToString(Game.Companion.serializer(), old)), "native match was changed");
            failures.put(error, JsonPrimitive(true));
        }
        System.out.println(new JsonObject(failures));
    }

    public static void main(String[] args) throws Exception {
        var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var opening = OLD.parseToJsonElement(in.readLine());
        var groups = (JsonArray) Json.Default.parseToJsonElement(in.readLine());
        var header = ((JsonObject) ((JsonObject) groups.get(0)).get("request")).get("opening");
        Game old = OLD.decodeFromJsonElement(Game.Companion.serializer(), opening);
        old.validate();
        boolean measure = args.length == 0;
        if (!measure && !args[0].equals("--parity-only")) {
            guard(old, groups, Path.of(args[0]));
            return;
        }
        var game = SHARED.decodeFromJsonElement(MatchHeader.Companion.serializer(), header).initial();
        verifyState(old, game, null);
        OfflineMatch engine = new OfflineMatch();
        JsonElement record = null;
        for (JsonElement group : groups) {
            var row = (JsonObject) group;
            var request = new LinkedHashMap<>((JsonObject) row.get("request"));
            var steps = (JsonArray) request.get("steps");
            if (record != null) request.put("record", record);
            if (text(row, "name").equals("restored")) {
                old = OLD.decodeFromString(Game.Companion.serializer(), OLD.encodeToString(Game.Companion.serializer(), old));
                engine = new OfflineMatch();
            }
            request.put("includeState", JsonPrimitive(true));
            var response = evaluate(engine, request);
            require(response.get("ok").equals(JsonPrimitive(true)), "public replay " + response.get("error"));
            record = Objects.requireNonNull(response.get("record"));
            var trace = (JsonArray) response.get("trace");
            require(trace.size() == steps.size(), "trace length");
            for (int i = 0; i < steps.size(); i++) {
                var op = (JsonObject) steps.get(i);
                step++;
                if (Set.of("correct", "revert").contains(text(op, "action"))) edits.add(op);
                long start = measure ? System.nanoTime() : 0;
                old = applyNative(old, op);
                long split = measure ? System.nanoTime() : 0;
                game = MatchRecordKt.consume(game, op);
                if (measure) {
                    long end = System.nanoTime();
                    androidNanos += split - start;
                    kmpNanos += end - split;
                }
                var observed = new LinkedHashMap<>(MatchRecordKt.frame(game));
                observed.put("id", op.get("id"));
                observed.put("action", op.get("action"));
                compare("trace", new JsonObject(observed), trace.get(i));
                verifyState(old, game, op);
            }
            compare("manual", row.get("expected"), response.get("result"));
            var projected = SHARED.encodeToJsonElement(cc.baseballmaster.scoring.rules.Game.Companion.serializer(), game);
            compare("restoredState", projected, response.get("state"));
        }
        require(step == 305 && edits.size() == 2 && old.getTotalPitches() == 300 && old.isFinal(), "terminal state");
        if (measure) {
            var metrics = Map.of("androidApplyNanos", JsonPrimitive(androidNanos), "kmpConsumeNanos", JsonPrimitive(kmpNanos));
            System.out.println(new JsonObject(metrics));
        }
    }
}
