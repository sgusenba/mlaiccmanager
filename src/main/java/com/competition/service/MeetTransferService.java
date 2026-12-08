package com.competition.service;

import com.competition.i18n.Messages;
import com.competition.model.Discipline;
import com.competition.model.DisciplineCatalog;
import com.competition.model.RankingConfig;
import com.competition.model.RankingDefinition;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Moves one meet to another installation as a single file (format mlaic-meet,
 * version 1): the meet's files (meet, rankings, data, teams, relays) and the
 * catalog disciplines they refer to. Unlike a backup restore, an import keeps
 * this installation's catalog and only takes over the disciplines the meet
 * uses (see MeetCatalogPlan); settings, backups and logs are never part of it.
 *
 * <p>Both installations must run the same build: the import is refused when
 * the build times differ. A missing build time (a run from the IDE) is only a
 * warning.
 *
 * <p>Export and import hold every data file's lock through
 * BackupService.locked, so they follow the global lock order. Before an import
 * replaces anything, the current files are saved to
 * backups/pre-meet-import-&lt;time&gt;.zip.
 */
public class MeetTransferService {
    private static final Logger logger = LoggerFactory.getLogger(MeetTransferService.class);
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final ObjectMapper prettyMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public static final String FORMAT = "mlaic-meet";
    public static final int FORMAT_VERSION = 1;
    static final String SAFETY_COPY_PREFIX = "pre-meet-import";

    /** Package section -> the file it holds, in the order they are written. data is required. */
    static final Map<String, String> SECTIONS = new LinkedHashMap<>();
    static {
        SECTIONS.put("meet", "meet.json");
        SECTIONS.put("rankings", "rankings.json");
        SECTIONS.put("data", "data.json");
        SECTIONS.put("teams", "teams.json");
        SECTIONS.put("relays", "relays.json");
    }
    static final String REQUIRED_SECTION = "data";
    /** The fields of each section that must be lists. */
    private static final Map<String, List<String>> LISTS = Map.of(
        "data", List.of("competitors", "results"),
        "teams", List.of("teams"),
        "rankings", List.of("rankings"),
        "relays", List.of("ranges", "days", "relays", "assignments"));

    // Far above any real meet; the same limit as one file of a backup
    private static final long MAX_BYTES = 50L * 1024 * 1024;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    private final Path baseDir;
    private final DataService dataService;
    private final BackupService backupService;
    private final String buildTime;

    /**
     * @param buildTime this installation's build time (BuildInfo.timestamp()), null if unknown
     */
    public MeetTransferService(Path baseDir, DataService dataService, BackupService backupService, String buildTime) {
        this.baseDir = baseDir;
        this.dataService = dataService;
        this.backupService = backupService;
        this.buildTime = buildTime;
    }

    /** An exported package: its file name and content. */
    public record Export(String fileName, byte[] content) {}

    // --- export --------------------------------------------------------------------

    /** The current meet as a package. The files are read as one consistent snapshot. */
    public Export export() throws Exception {
        ObjectNode pkg = backupService.locked(() -> {
            dataService.read(data -> null); // creates data.json if there is none yet
            Map<String, JsonNode> sections = new LinkedHashMap<>();
            for (Map.Entry<String, String> section : SECTIONS.entrySet()) {
                Path file = baseDir.resolve(section.getValue());
                if (Files.exists(file)) {
                    sections.put(section.getKey(), objectMapper.readTree(file.toFile()));
                }
            }
            return buildPackage(sections, dataService.loadCatalog());
        });
        String fileName = fileName(pkg.path("summary").path("meet_name").asText(""));
        logger.info("Exported meet package {}", fileName);
        return new Export(fileName, prettyMapper.writeValueAsBytes(pkg));
    }

    private ObjectNode buildPackage(Map<String, JsonNode> sections, DisciplineCatalog catalog) {
        Map<Integer, Discipline> byId = byId(catalog.getDisciplines());
        Set<Integer> refs = MeetDisciplineRefs.collect(sections.get("data"), sections.get("teams"),
            sections.get("rankings"), byId);

        ObjectNode pkg = objectMapper.createObjectNode();
        pkg.put("format", FORMAT);
        pkg.put("version", FORMAT_VERSION);
        pkg.put("created_at", OffsetDateTime.now().toString());
        pkg.put("app_version", buildTime);
        pkg.set("summary", objectMapper.valueToTree(summary(sections)));
        sections.forEach(pkg::set);
        ObjectNode packageCatalog = pkg.putObject("catalog");
        packageCatalog.put("max_disciplines", catalog.getMaxDisciplines());
        ArrayNode disciplines = packageCatalog.putArray("disciplines");
        // An id the catalog lacks is left out; such a package is refused on import
        refs.stream().map(byId::get).filter(d -> d != null).forEach(d -> disciplines.add(objectMapper.valueToTree(d)));
        return pkg;
    }

    /** e.g. wettkampf-staatsmeisterschaft-2026-20261208-1015.mlaicmeet.json */
    static String fileName(String meetName) {
        String slug = Normalizer.normalize(meetName, Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "")
            .replace("ß", "ss")
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-+|-+$", "");
        if (slug.length() > 40) {
            slug = slug.substring(0, 40).replaceAll("-+$", "");
        }
        return "wettkampf-" + (slug.isEmpty() ? "" : slug + "-") + LocalDateTime.now().format(FILE_TIME)
            + ".mlaicmeet.json";
    }

    // --- preview / import ------------------------------------------------------

    /** What importing the package would do, without changing anything. */
    public Map<String, Object> preview(InputStream in) throws Exception {
        Package pkg = readPackage(in);
        return check(pkg, dataService.loadCatalog()).view();
    }

    /**
     * Replaces this installation's meet with the package's. Refused (409) if the
     * package conflicts with the catalog, comes from another build, or if this
     * installation holds a meet and replaceExisting is false. Nothing is changed
     * then.
     *
     * @return the preview of what was imported and the name of the safety copy
     */
    public Map<String, Object> importPackage(InputStream in, boolean replaceExisting) throws Exception {
        Package pkg = readPackage(in);
        check(pkg, dataService.loadCatalog()); // the slow dry run, outside the locks
        return backupService.locked(() -> {
            // Checked again under the locks against the catalog and meet as they are now
            Check check = check(pkg, dataService.loadCatalog());
            if (!check.problems.isEmpty()) {
                throw new ConflictException(Messages.get("transfer.refused", String.join("; ", check.problems)),
                    check.view());
            }
            if (!check.current.isEmpty() && !replaceExisting) {
                throw new ConflictException(Messages.get("transfer.replaceExisting", check.current.label()),
                    check.view());
            }
            String safetyCopy = backupService.saveSafetyCopy(SAFETY_COPY_PREFIX);
            for (Map.Entry<String, String> section : SECTIONS.entrySet()) {
                Path target = baseDir.resolve(section.getValue());
                JsonNode content = pkg.sections.get(section.getKey());
                if (content == null) {
                    Files.deleteIfExists(target);
                } else {
                    writeAtomically(target, prettyMapper.writeValueAsBytes(content));
                }
            }
            writeAtomically(baseDir.resolve(DataService.CATALOG_FILE), prettyMapper.writeValueAsBytes(check.plan.catalog));
            logger.info("Imported meet package '{}' ({} disciplines added, {} changed); previous data saved to {}",
                pkg.summary.get("meet_name"), check.plan.added.size(), check.plan.changes.size(), safetyCopy);

            Map<String, Object> result = check.view();
            result.put("safety_copy", safetyCopy);
            return result;
        });
    }

    private static void writeAtomically(Path target, byte[] content) throws IOException {
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(temp, content);
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // --- reading a package ---------------------------------------------------------

    /** A package as read from a file: its sections by name and its disciplines. */
    record Package(Map<String, JsonNode> sections, List<Discipline> disciplines, String appVersion,
                   String createdAt, Map<String, Object> summary) {}

    /**
     * Reads and checks the outer form of a package: JSON, format and version,
     * data present, every section an object, the catalog a list of disciplines.
     */
    static Package readPackage(InputStream in) throws IOException {
        byte[] bytes = readLimited(in);
        JsonNode root;
        try {
            root = objectMapper.readTree(bytes);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(Messages.get("transfer.notJson"));
        }
        if (root == null || !root.isObject() || !FORMAT.equals(root.path("format").asText())) {
            throw new IllegalArgumentException(Messages.get("transfer.notAPackage", FORMAT));
        }
        if (root.path("version").asInt() > FORMAT_VERSION) {
            throw new IllegalArgumentException(Messages.get("transfer.newerVersion"));
        }
        Map<String, JsonNode> sections = new LinkedHashMap<>();
        for (String name : SECTIONS.keySet()) {
            JsonNode section = root.get(name);
            if (section == null || section.isNull()) {
                continue;
            }
            if (!section.isObject()) {
                throw new IllegalArgumentException(Messages.get("transfer.notObject", name));
            }
            sections.put(name, section);
        }
        if (!sections.containsKey(REQUIRED_SECTION)) {
            throw new IllegalArgumentException(Messages.get("transfer.missingData"));
        }
        // The loaders tolerate odd shapes of old files; a package must have the lists where they belong
        for (Map.Entry<String, List<String>> lists : LISTS.entrySet()) {
            JsonNode section = sections.get(lists.getKey());
            for (String field : section == null ? List.<String>of() : lists.getValue()) {
                JsonNode value = section.get(field);
                if (value != null && !value.isNull() && !value.isArray()) {
                    throw new IllegalArgumentException(Messages.get("transfer.notList", field, lists.getKey()));
                }
            }
        }
        JsonNode disciplines = root.path("catalog").path("disciplines");
        if (!disciplines.isArray()) {
            throw new IllegalArgumentException(Messages.get("transfer.noCatalog"));
        }
        List<Discipline> list = new ArrayList<>();
        try {
            for (JsonNode d : disciplines) {
                list.add(objectMapper.treeToValue(d, Discipline.class));
            }
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(Messages.get("transfer.noCatalog"));
        }
        String appVersion = root.hasNonNull("app_version") ? root.get("app_version").asText() : null;
        String createdAt = root.hasNonNull("created_at") ? root.get("created_at").asText() : null;
        return new Package(sections, list, appVersion, createdAt, summary(sections));
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        for (int n; (n = in.read(buffer)) > 0; ) {
            total += n;
            if (total > MAX_BYTES) {
                throw new IllegalArgumentException(Messages.get("transfer.tooLarge"));
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    // --- checking a package against this installation ------------------------------

    /** What this installation holds now. */
    record Current(String meetName, int competitors, int results, int teams) {
        boolean isEmpty() {
            return competitors == 0 && results == 0 && teams == 0 && (meetName == null || meetName.isBlank());
        }

        String label() {
            String name = meetName == null || meetName.isBlank() ? Messages.get("transfer.unnamedMeet") : meetName;
            return Messages.get("transfer.currentLabel", name, competitors);
        }
    }

    private final class Check {
        final Package pkg;
        final MeetCatalogPlan plan;
        final Current current;
        final List<String> warnings = new ArrayList<>();
        final List<String> problems = new ArrayList<>();

        Check(Package pkg, MeetCatalogPlan plan, Current current) {
            this.pkg = pkg;
            this.plan = plan;
            this.current = current;
        }

        Map<String, Object> view() {
            Map<String, Object> view = new LinkedHashMap<>();
            Map<String, Object> packageInfo = new LinkedHashMap<>(pkg.summary);
            packageInfo.put("created_at", pkg.createdAt);
            packageInfo.put("app_version", pkg.appVersion);
            view.put("package", packageInfo);

            Map<String, Object> here = new LinkedHashMap<>();
            here.put("app_version", buildTime);
            here.put("meet_name", current.meetName);
            here.put("competitors", current.competitors);
            here.put("results", current.results);
            here.put("teams", current.teams);
            here.put("empty", current.isEmpty());
            view.put("this_pc", here);

            Map<String, Object> catalog = new LinkedHashMap<>();
            catalog.put("added", plan.added.stream().map(MeetTransferService::brief).toList());
            catalog.put("reactivated", plan.reactivated.stream().map(MeetTransferService::brief).toList());
            catalog.put("changed", plan.changes.stream().map(c -> {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("id", c.id());
                change.put("discipline", c.discipline());
                change.put("field", c.field());
                change.put("from", c.from());
                change.put("to", c.to());
                return change;
            }).toList());
            if (plan.maxDisciplinesRaised()) {
                Map<String, Object> max = new LinkedHashMap<>();
                max.put("from", plan.maxDisciplinesBefore);
                max.put("to", plan.catalog.getMaxDisciplines());
                catalog.put("max_disciplines", max);
            }
            view.put("catalog", catalog);
            view.put("warnings", warnings);
            view.put("problems", problems);
            view.put("can_import", problems.isEmpty());
            view.put("needs_replace", !current.isEmpty());
            return view;
        }
    }

    private static Map<String, Object> brief(Discipline d) {
        Map<String, Object> brief = new LinkedHashMap<>();
        brief.put("id", d.getId());
        brief.put("name", d.getName());
        brief.put("short_name", d.getShortName());
        return brief;
    }

    /**
     * Everything that decides whether the package can be imported: the build
     * times, the disciplines it refers to, the catalog plan, and a dry run of
     * the services on a copy of the files that would be written.
     *
     * @throws IllegalArgumentException if the package itself is broken
     */
    private Check check(Package pkg, DisciplineCatalog currentCatalog) throws Exception {
        Map<Integer, Discipline> packageCatalog = byId(pkg.disciplines);
        Set<Integer> refs = MeetDisciplineRefs.collect(pkg.sections.get("data"), pkg.sections.get("teams"),
            pkg.sections.get("rankings"), packageCatalog);
        List<String> missing = refs.stream().filter(id -> !packageCatalog.containsKey(id)).map(String::valueOf).toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(Messages.get("transfer.disciplineMissing", String.join(", ", missing)));
        }
        // Only the disciplines the meet uses are taken over, even if the file carries more
        List<Discipline> used = pkg.disciplines.stream().filter(d -> refs.contains(d.getId())).toList();
        MeetCatalogPlan plan = MeetCatalogPlan.plan(currentCatalog, used);
        Check check = new Check(pkg, plan, current());

        if (pkg.appVersion == null || buildTime == null) {
            check.warnings.add(Messages.get("transfer.buildTimeUnknown"));
        } else if (!pkg.appVersion.equals(buildTime)) {
            check.problems.add(Messages.get("transfer.buildTimeDiffers", pkg.appVersion, buildTime));
        }
        check.problems.addAll(plan.conflicts);
        plan.changes.forEach(c -> check.warnings.add(c.text()));
        if (plan.conflicts.isEmpty()) {
            dryRun(pkg, plan.catalog);
        }
        return check;
    }

    /**
     * Writes the files an import would write to a temp folder and reads them
     * through the services, so a package the app could not work with fails here
     * the same way a broken data file fails on start.
     */
    private static void dryRun(Package pkg, DisciplineCatalog catalog) throws Exception {
        Path dir = Files.createTempDirectory("mlaic-meet-import");
        try {
            for (Map.Entry<String, JsonNode> section : pkg.sections.entrySet()) {
                Files.write(dir.resolve(SECTIONS.get(section.getKey())), objectMapper.writeValueAsBytes(section.getValue()));
            }
            Files.write(dir.resolve(DataService.CATALOG_FILE), objectMapper.writeValueAsBytes(catalog));
            DataService data = new DataService(dir.resolve("data.json").toString(),
                dir.resolve(DataService.CATALOG_FILE).toString(), dir.resolve("rankings.json").toString(),
                dir.resolve(DataService.DEFAULT_CATALOG_FILE).toString());
            TeamService teams = new TeamService(dir.resolve("teams.json").toString(), data);
            RelayService relays = new RelayService(dir.resolve("relays.json").toString(), data);
            try {
                data.read(d -> null);
                RankingConfig config = data.loadRankingConfig();
                for (RankingDefinition ranking : config.getRankings()) {
                    RankingConfigService.check(ranking, config.getMaxDisciplinesPerRanking(), catalog.getDisciplines());
                }
                teams.getTeams(null);
                relays.getOverview();
                new MeetService(dir.resolve("meet.json").toString()).get();
                new RankingService(data, teams).getAllRankingResults();
            } catch (IllegalArgumentException | ConflictException e) {
                throw new IllegalArgumentException(Messages.get("transfer.unusable", e.getMessage()));
            } catch (IOException | RuntimeException e) {
                logger.warn("Meet package failed the dry run", e);
                throw new IllegalArgumentException(Messages.get("transfer.unusable", e.getClass().getSimpleName()));
            }
        } finally {
            try (Stream<Path> files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** The meet this installation holds now. */
    private Current current() throws Exception {
        // Read from the files directly (they are only ever replaced atomically), so a preview creates none
        int competitors = 0;
        int results = 0;
        Path dataFile = baseDir.resolve("data.json");
        if (Files.exists(dataFile)) {
            JsonNode data = objectMapper.readTree(dataFile.toFile());
            competitors = data.path("competitors").size();
            results = data.path("results").size();
        }
        int teams = 0;
        Path teamsFile = baseDir.resolve("teams.json");
        if (Files.exists(teamsFile)) {
            teams = objectMapper.readTree(teamsFile.toFile()).path("teams").size();
        }
        String meetName = null;
        Path meetFile = baseDir.resolve("meet.json");
        if (Files.exists(meetFile)) {
            JsonNode name = objectMapper.readTree(meetFile.toFile()).get("name");
            meetName = name != null && !name.isNull() ? name.asText() : null;
        }
        return new Current(meetName, competitors, results, teams);
    }

    /** Counts shown before an import; recomputed from the sections, never taken from the file. */
    private static Map<String, Object> summary(Map<String, JsonNode> sections) {
        JsonNode data = sections.get("data");
        JsonNode meet = sections.get("meet");
        int starts = 0;
        if (data != null) {
            for (JsonNode competitor : data.path("competitors")) {
                for (JsonNode list : competitor.path("starts")) {
                    starts += list.isArray() ? list.size() : 0;
                }
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("meet_name", meet != null && meet.hasNonNull("name") ? meet.get("name").asText() : null);
        summary.put("date_from", meet != null && meet.hasNonNull("date_from") ? meet.get("date_from").asText() : null);
        summary.put("date_to", meet != null && meet.hasNonNull("date_to") ? meet.get("date_to").asText() : null);
        summary.put("competitors", data != null ? data.path("competitors").size() : 0);
        summary.put("starts", starts);
        summary.put("results", data != null ? data.path("results").size() : 0);
        JsonNode teams = sections.get("teams");
        summary.put("teams", teams != null ? teams.path("teams").size() : 0);
        return summary;
    }

    private static Map<Integer, Discipline> byId(List<Discipline> disciplines) {
        Map<Integer, Discipline> byId = new LinkedHashMap<>();
        disciplines.forEach(d -> byId.put(d.getId(), d));
        return byId;
    }
}
