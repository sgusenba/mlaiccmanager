package com.competition.service;

import com.competition.model.Discipline;
import com.competition.model.DisciplineCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class MeetTransferServiceTest {
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final String BUILD = "2026-12-01T10:00:00Z";
    private static final List<String> MEET_FILES =
        List.of("meet.json", "rankings.json", "data.json", "teams.json", "relays.json");

    @TempDir
    Path tempDir;

    /** One installation: its folder and the services working on it. */
    private record Pc(Path dir, DataService data, TeamService teams, RelayService relays, MeetService meet,
                      BackupService backup, MeetTransferService transfer) {
        static Pc at(Path dir, String buildTime) {
            DataService data = TestFiles.dataService(dir);
            TeamService teams = new TeamService(dir.resolve("teams.json").toString(), data);
            RelayService relays = new RelayService(dir.resolve("relays.json").toString(), data);
            MeetService meet = new MeetService(dir.resolve("meet.json").toString());
            BackupService backup = new BackupService(dir, data, teams, relays, meet);
            return new Pc(dir, data, teams, relays, meet, backup, new MeetTransferService(dir, data, backup, buildTime));
        }

        String file(String name) throws IOException {
            Path path = dir.resolve(name);
            return Files.exists(path) ? Files.readString(path) : null;
        }

        Map<String, String> files() throws IOException {
            Map<String, String> files = new LinkedHashMap<>();
            for (String name : MEET_FILES) {
                files.put(name, file(name));
            }
            files.put("catalog.json", file("catalog.json"));
            return files;
        }

        Discipline discipline(int id) throws IOException {
            return data.loadCatalog().getDisciplines().stream().filter(d -> d.getId() == id).findFirst().orElse(null);
        }

        JsonNode json(String name) throws IOException {
            return objectMapper.readTree(dir.resolve(name).toFile());
        }
    }

    private Pc a;
    private Path bDir;

    private static String individual(int id, String name, String shortName, String distance) {
        return "{\"id\":" + id + ",\"category\":\"rifle\",\"level\":\"individual\",\"type\":\"original\",\"name\":\""
            + name + "\",\"short_name\":\"" + shortName + "\",\"shooting_distance\":\"" + distance + "\"}";
    }

    private static final String MIQUELET = individual(1, "1_Miquelet_O", "MIQO", "m50");
    private static final String MINIE = individual(3, "3_Minie_O", "MINO", "m100");
    private static final String TEAM = "{\"id\":31,\"category\":\"rifle\",\"level\":\"team\",\"type\":\"original\","
        + "\"name\":\"9_Gustav Adolph\",\"team_of\":[1],\"team_size\":3}";
    private static final String UNUSED_PISTOL = "{\"id\":50,\"category\":\"pistol\",\"level\":\"individual\","
        + "\"type\":\"original\",\"name\":\"5_Cominazzo_O\"}";

    private static final String RANKINGS = "{\"max_disciplines_per_ranking\":4,\"next_id\":4,\"rankings\":["
        + "{\"id\":1,\"name\":\"Miquelet\",\"level\":\"individual\",\"entries\":[{\"discipline_ids\":[1]}]},"
        + "{\"id\":2,\"name\":\"Minie\",\"level\":\"individual\",\"entries\":[{\"discipline_ids\":[3]}]},"
        + "{\"id\":3,\"name\":\"Gustav Adolph\",\"level\":\"team\",\"entries\":[{\"discipline_ids\":[31]}]}]}";

    private static String start(String id) {
        return "{\"generated_id\":\"" + id + "\",\"start_number\":" + id.split("-")[2] + ",\"status\":\"registered\"}";
    }

    private static final String DATA = "{\"competitors\":["
        + "{\"id\":1,\"name\":\"Anna\",\"club\":\"SG Wien\",\"starts\":{\"1\":[" + start("1-1-1") + "],\"3\":["
        + start("1-3-1") + "]},\"version\":1},"
        + "{\"id\":2,\"name\":\"Ben\",\"club\":\"SG Wien\",\"starts\":{\"1\":[" + start("2-1-1") + "]},\"version\":1},"
        + "{\"id\":3,\"name\":\"Cara\",\"club\":\"SG Wien\",\"starts\":{\"1\":[" + start("3-1-1") + "]},\"version\":1}"
        + "],\"results\":["
        + "{\"id\":1,\"start_id\":\"1-1-1\",\"value\":19,\"entries\":[10,9],\"override_value\":null,\"version\":1},"
        + "{\"id\":2,\"start_id\":\"2-1-1\",\"value\":17,\"entries\":[9,8],\"override_value\":null,\"version\":1}"
        + "],\"next_ids\":{\"competitor\":4,\"result\":3}}";

    private static void writeCatalog(Path dir, String... disciplines) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("catalog.json"), TestFiles.catalog("[" + String.join(",", disciplines) + "]"));
    }

    @BeforeEach
    void setUp() throws Exception {
        Path aDir = Files.createDirectories(tempDir.resolve("a"));
        writeCatalog(aDir, MIQUELET, MINIE, TEAM, UNUSED_PISTOL);
        Files.writeString(aDir.resolve("rankings.json"), RANKINGS);
        Files.writeString(aDir.resolve("data.json"), DATA);
        a = Pc.at(aDir, BUILD);

        a.meet().update(Map.of("name", "Staatsmeisterschaft 2026", "location", "Bad Zell",
            "date_from", "2026-05-01", "date_to", "2026-05-03"));
        a.teams().createTeam(Map.of("discipline_id", 31, "name", "SG Wien",
            "members", List.of("1-1-1", "2-1-1", "3-1-1")));
        Map<String, Object> day = a.relays().createDay(Map.of("date", "2026-05-01", "start_time", "09:00"));
        List<Map<String, Object>> relays = a.relays().addRelays((String) day.get("id"), Map.of("count", 1));
        a.relays().assign(Map.of("relay_id", relays.get(0).get("id"), "range_id", "m50", "lane_no", 1,
            "start_id", "1-1-1"));

        bDir = Files.createDirectories(tempDir.resolve("b"));
    }

    private byte[] exportA() throws Exception {
        return a.transfer().export().content();
    }

    private static ByteArrayInputStream in(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    private static ByteArrayInputStream in(String text) {
        return in(text.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Map<String, Object> map, String... path) {
        Object node = map;
        for (String key : path) {
            node = ((Map<String, Object>) node).get(key);
        }
        return (List<Object>) node;
    }

    // --- export --------------------------------------------------------------------

    @Test
    void exportCarriesTheMeetAndOnlyTheDisciplinesItUses() throws Exception {
        JsonNode pkg = objectMapper.readTree(exportA());
        assertEquals("mlaic-meet", pkg.path("format").asText());
        assertEquals(1, pkg.path("version").asInt());
        assertEquals(BUILD, pkg.path("app_version").asText());
        for (String section : List.of("meet", "rankings", "data", "teams", "relays")) {
            assertTrue(pkg.path(section).isObject(), section);
        }
        List<Integer> ids = new ArrayList<>();
        pkg.path("catalog").path("disciplines").forEach(d -> ids.add(d.path("id").asInt()));
        assertEquals(List.of(1, 3, 31), ids, "the unused pistol discipline stays home");
        JsonNode summary = pkg.path("summary");
        assertEquals("Staatsmeisterschaft 2026", summary.path("meet_name").asText());
        assertEquals(3, summary.path("competitors").asInt());
        assertEquals(4, summary.path("starts").asInt());
        assertEquals(2, summary.path("results").asInt());
        assertEquals(1, summary.path("teams").asInt());
    }

    @Test
    void exportFileNameIsReadable() {
        String name = MeetTransferService.fileName("Österreichische Staatsmeisterschaft – Großkaliber");
        assertTrue(name.matches("wettkampf-osterreichische-staatsmeisterschaft-gros-\\d{8}-\\d{4}\\.mlaicmeet\\.json"),
            name);
        assertTrue(MeetTransferService.fileName("").matches("wettkampf-\\d{8}-\\d{4}\\.mlaicmeet\\.json"));
    }

    // --- round trip ------------------------------------------------------------------

    @Test
    void importIntoAnEmptyPcGivesTheSameMeet() throws Exception {
        writeCatalog(bDir, MIQUELET, individual(99, "99_Own", "OWN", "m25"));
        Pc b = Pc.at(bDir, BUILD);
        byte[] pkg = exportA();
        Map<String, String> before = b.files();

        Map<String, Object> preview = b.transfer().preview(in(pkg));
        assertEquals(true, preview.get("can_import"));
        assertEquals(false, preview.get("needs_replace"));
        assertEquals(List.of(), preview.get("problems"));
        assertEquals(2, list(preview, "catalog", "added").size(), "3 and 31 are new on B");
        assertEquals(before, b.files(), "a preview changes nothing");

        Map<String, Object> result = b.transfer().importPackage(in(pkg), false);
        assertTrue(result.containsKey("safety_copy"));

        for (String name : MEET_FILES) {
            assertEquals(a.json(name), b.json(name), name);
        }
        assertEquals(new RankingService(a.data(), a.teams()).getAllRankingResults(),
            new RankingService(b.data(), b.teams()).getAllRankingResults());
        assertEquals(a.teams().getTeams(null), b.teams().getTeams(null));
        assertEquals(a.relays().getOverview(), b.relays().getOverview());

        assertEquals("99_Own", b.discipline(99).getName(), "B's own discipline stays");
        assertEquals("3_Minie_O", b.discipline(3).getName());
        assertEquals(List.of(1), b.discipline(31).getTeamOf());
        assertNull(b.discipline(50), "the unused pistol discipline is not brought along");
        assertTrue(b.data().loadCatalog().getNextId() > 99);
    }

    @Test
    void resultsComeBackTheSameWay() throws Exception {
        writeCatalog(bDir, MIQUELET, MINIE, TEAM);
        Pc b = Pc.at(bDir, BUILD);
        b.transfer().importPackage(in(exportA()), false);

        b.data().update(data -> {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> results = (List<Map<String, Object>>) data.get("results");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", DataService.nextId(data, "result", results));
            r.put("start_id", "3-1-1");
            r.put("value", 15);
            r.put("entries", List.of(8, 7));
            results.add(r);
            return null;
        });

        Map<String, Object> back = a.transfer().importPackage(in(b.transfer().export().content()), true);
        assertNotNull(back.get("safety_copy"));
        assertEquals(3, a.json("data.json").path("results").size());
        assertEquals(b.json("data.json"), a.json("data.json"));
    }

    // --- catalog rules ---------------------------------------------------------------

    @Test
    void differentFieldsOfTheSameDisciplineAreWarningsAndTakenOver() throws Exception {
        writeCatalog(bDir, individual(1, "Miquelet (old)", "MIQO", "m100"), MINIE, TEAM);
        Pc b = Pc.at(bDir, BUILD);
        byte[] pkg = exportA();

        Map<String, Object> preview = b.transfer().preview(in(pkg));
        assertEquals(true, preview.get("can_import"));
        assertEquals(2, list(preview, "catalog", "changed").size());
        assertEquals(2, list(preview, "warnings").size());
        assertTrue(list(preview, "warnings").toString().contains("m100"));

        b.transfer().importPackage(in(pkg), false);
        assertEquals("1_Miquelet_O", b.discipline(1).getName());
        assertEquals("m50", b.discipline(1).getShootingDistance());
    }

    @Test
    void anArchivedDisciplineTheMeetUsesIsActiveAgain() throws Exception {
        String archived = MINIE.replace("}", ",\"active\":false}");
        writeCatalog(bDir, MIQUELET, archived, TEAM);
        Pc b = Pc.at(bDir, BUILD);

        Map<String, Object> preview = b.transfer().preview(in(exportA()));
        assertEquals(1, list(preview, "catalog", "reactivated").size());
        b.transfer().importPackage(in(exportA()), false);
        assertTrue(b.discipline(3).isActive());
    }

    @Test
    void anotherLevelUnderTheSameIdIsRefused() throws Exception {
        String otherThree = "{\"id\":3,\"category\":\"rifle\",\"level\":\"team\",\"type\":\"original\","
            + "\"name\":\"Some team\",\"team_of\":[1],\"team_size\":3}";
        writeCatalog(bDir, MIQUELET, otherThree, TEAM);
        Pc b = Pc.at(bDir, BUILD);
        byte[] pkg = exportA();

        Map<String, Object> preview = b.transfer().preview(in(pkg));
        assertEquals(false, preview.get("can_import"));
        assertEquals(1, list(preview, "problems").size());
        assertTrue(list(preview, "problems").get(0).toString().contains("Some team"));

        Map<String, String> before = b.files();
        assertThrows(ConflictException.class, () -> b.transfer().importPackage(in(pkg), true));
        assertEquals(before, b.files());
        assertNoSafetyCopy(b);
    }

    @Test
    void maxDisciplinesIsRaisedWhenATeamCountsMore() throws Exception {
        Files.writeString(a.dir().resolve("catalog.json"), TestFiles.catalog("[" + String.join(",",
            MIQUELET, MINIE, TEAM.replace("[1]", "[1,3]"), UNUSED_PISTOL) + "]"));
        writeCatalog(bDir, MIQUELET, MINIE);
        Files.writeString(bDir.resolve("catalog.json"),
            Files.readString(bDir.resolve("catalog.json")).replace("\"max_disciplines\":4", "\"max_disciplines\":1"));
        Pc b = Pc.at(bDir, BUILD);

        Map<String, Object> preview = b.transfer().preview(in(exportA()));
        assertEquals(Map.of("from", 1, "to", 2), ((Map<?, ?>) preview.get("catalog")).get("max_disciplines"));
        b.transfer().importPackage(in(exportA()), false);
        assertEquals(2, b.data().loadCatalog().getMaxDisciplines());
    }

    // --- existing meet ---------------------------------------------------------------

    @Test
    void anExistingMeetIsOnlyReplacedWhenConfirmed() throws Exception {
        writeCatalog(bDir, MIQUELET, MINIE, TEAM);
        Files.writeString(bDir.resolve("data.json"),
            "{\"competitors\":[{\"id\":1,\"name\":\"Zoe\",\"starts\":{}}],\"results\":[]}");
        Files.writeString(bDir.resolve("meet.json"), "{\"name\":\"Landesmeisterschaft\",\"version\":1}");
        Pc b = Pc.at(bDir, BUILD);
        byte[] pkg = exportA();

        Map<String, Object> preview = b.transfer().preview(in(pkg));
        assertEquals(true, preview.get("needs_replace"));
        assertEquals("Landesmeisterschaft", ((Map<?, ?>) preview.get("this_pc")).get("meet_name"));

        Map<String, String> before = b.files();
        ConflictException refused = assertThrows(ConflictException.class,
            () -> b.transfer().importPackage(in(pkg), false));
        assertTrue(refused.getMessage().contains("Landesmeisterschaft"));
        assertEquals(before, b.files());

        Map<String, Object> result = b.transfer().importPackage(in(pkg), true);
        String safetyCopy = (String) result.get("safety_copy");
        assertTrue(safetyCopy.startsWith("backups/pre-meet-import-"), safetyCopy);
        assertTrue(Files.exists(bDir.resolve(safetyCopy)));
        assertEquals(a.json("data.json"), b.json("data.json"));

        // The safety copy is a normal backup: restoring it brings the old meet back
        b.backup().restore(Files.newInputStream(bDir.resolve(safetyCopy)));
        assertEquals(before.get("data.json"), b.file("data.json"));
    }

    @Test
    void sectionsMissingFromThePackageAreRemoved() throws Exception {
        writeCatalog(bDir, MIQUELET, MINIE, TEAM);
        Files.writeString(bDir.resolve("teams.json"), "{\"teams\":[]}");
        Pc b = Pc.at(bDir, BUILD);
        ObjectNode pkg = (ObjectNode) objectMapper.readTree(exportA());
        pkg.remove("teams");
        pkg.remove("rankings");
        ((ObjectNode) pkg.path("data")).set("competitors", objectMapper.createArrayNode());
        ((ObjectNode) pkg.path("data")).set("results", objectMapper.createArrayNode());

        b.transfer().importPackage(in(objectMapper.writeValueAsBytes(pkg)), false);
        assertFalse(Files.exists(bDir.resolve("teams.json")));
        assertFalse(Files.exists(bDir.resolve("rankings.json")));
    }

    // --- app version -----------------------------------------------------------------

    @Test
    void anotherBuildIsRefused() throws Exception {
        writeCatalog(bDir, MIQUELET, MINIE, TEAM);
        Pc b = Pc.at(bDir, "2026-12-05T08:00:00Z");
        byte[] pkg = exportA();

        Map<String, Object> preview = b.transfer().preview(in(pkg));
        assertEquals(false, preview.get("can_import"));
        assertTrue(list(preview, "problems").get(0).toString().contains(BUILD));

        Map<String, String> before = b.files();
        assertThrows(ConflictException.class, () -> b.transfer().importPackage(in(pkg), true));
        assertEquals(before, b.files());
    }

    @Test
    void anUnknownBuildIsOnlyAWarning() throws Exception {
        writeCatalog(bDir, MIQUELET, MINIE, TEAM);
        Pc b = Pc.at(bDir, null);
        byte[] pkg = exportA();

        Map<String, Object> preview = b.transfer().preview(in(pkg));
        assertEquals(true, preview.get("can_import"));
        assertEquals(1, list(preview, "warnings").size());
        b.transfer().importPackage(in(pkg), false);
        assertEquals(a.json("data.json"), b.json("data.json"));
    }

    // --- broken files ----------------------------------------------------------------

    @Test
    void brokenFilesAreRejectedAndChangeNothing() throws Exception {
        writeCatalog(bDir, MIQUELET, MINIE, TEAM);
        Pc b = Pc.at(bDir, BUILD);
        Map<String, String> before = b.files();
        ObjectNode good = (ObjectNode) objectMapper.readTree(exportA());

        ObjectNode wrongFormat = good.deepCopy();
        wrongFormat.put("format", "mlaic-rankings");
        ObjectNode newer = good.deepCopy();
        newer.put("version", 2);
        ObjectNode noData = good.deepCopy();
        noData.remove("data");
        ObjectNode teamsNotObject = good.deepCopy();
        teamsNotObject.put("teams", "SG Wien");
        ObjectNode noCatalog = good.deepCopy();
        noCatalog.remove("catalog");
        ObjectNode disciplineMissing = good.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) disciplineMissing.path("catalog").path("disciplines")).remove(1);
        ObjectNode unusableData = good.deepCopy();
        ((ObjectNode) unusableData.path("data")).put("competitors", "nobody");

        for (String broken : List.of("not json at all", "[1,2,3]", wrongFormat.toString(), newer.toString(),
                noData.toString(), teamsNotObject.toString(), noCatalog.toString(), disciplineMissing.toString(),
                unusableData.toString())) {
            assertThrows(IllegalArgumentException.class, () -> b.transfer().preview(in(broken)), broken);
            assertThrows(IllegalArgumentException.class, () -> b.transfer().importPackage(in(broken), true), broken);
        }
        assertEquals(before, b.files());
        assertNoSafetyCopy(b);
    }

    private static void assertNoSafetyCopy(Pc pc) throws IOException {
        Path backups = pc.dir().resolve("backups");
        if (Files.exists(backups)) {
            try (Stream<Path> files = Files.list(backups)) {
                assertEquals(0, files.count());
            }
        }
    }

    // --- catalog plan as a unit ------------------------------------------------------

    @Test
    void planLeavesTheCurrentCatalogUntouched() throws Exception {
        DisciplineCatalog current = objectMapper.readValue(TestFiles.catalog("[" + MIQUELET + "]"),
            DisciplineCatalog.class);
        Discipline changed = objectMapper.readValue(individual(1, "Renamed", "MIQO", "m100"), Discipline.class);
        MeetCatalogPlan plan = MeetCatalogPlan.plan(current, List.of(changed));
        assertEquals("1_Miquelet_O", current.getDisciplines().get(0).getName());
        assertEquals("Renamed", plan.catalog.getDisciplines().get(0).getName());
        assertEquals(List.of("name", "shooting_distance"),
            plan.changes.stream().map(MeetCatalogPlan.FieldChange::field).toList());
    }
}
