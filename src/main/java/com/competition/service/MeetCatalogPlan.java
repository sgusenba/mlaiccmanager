package com.competition.service;

import com.competition.i18n.Messages;
import com.competition.model.Discipline;
import com.competition.model.DisciplineCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What importing a meet package does to this installation's catalog. Ids are
 * kept as they are, because every meet file refers to disciplines by id:
 * <ul>
 * <li>an id the catalog lacks is added with the package's values;</li>
 * <li>an id of the same level and category takes the package's values (the
 *     meet was planned with them); each changed field is a warning;</li>
 * <li>an id of another level or category is a conflict: the two catalogs mean
 *     different disciplines by it, and nothing may be imported;</li>
 * <li>an archived discipline the meet uses is made active again;</li>
 * <li>disciplines the meet does not use stay as they are.</li>
 * </ul>
 * max_disciplines is raised if a team discipline of the package counts more,
 * never lowered. Pure: neither argument is changed.
 */
final class MeetCatalogPlan {
    private static final ObjectMapper objectMapper = new ObjectMapper();

    /** A field of an existing discipline that the package changes. */
    record FieldChange(int id, String discipline, String field, Object from, Object to) {
        String text() {
            return Messages.get("transfer.fieldChanged", discipline, Messages.get("transfer.field." + field),
                show(from), show(to));
        }

        private static String show(Object value) {
            return value == null ? "—" : String.valueOf(value);
        }
    }

    final DisciplineCatalog catalog;
    final List<Discipline> added = new ArrayList<>();
    final List<Discipline> reactivated = new ArrayList<>();
    final List<FieldChange> changes = new ArrayList<>();
    final List<String> conflicts = new ArrayList<>();
    final int maxDisciplinesBefore;

    private MeetCatalogPlan(DisciplineCatalog catalog, int maxDisciplinesBefore) {
        this.catalog = catalog;
        this.maxDisciplinesBefore = maxDisciplinesBefore;
    }

    boolean maxDisciplinesRaised() {
        return catalog.getMaxDisciplines() > maxDisciplinesBefore;
    }

    /**
     * The catalog after taking over the package's disciplines. On conflicts the
     * returned plan lists them and its catalog must not be saved.
     *
     * @throws IllegalArgumentException if a package discipline is invalid
     */
    static MeetCatalogPlan plan(DisciplineCatalog current, List<Discipline> incoming) {
        Map<Integer, Discipline> byId = new LinkedHashMap<>();
        for (Discipline d : current.getDisciplines()) {
            byId.put(d.getId(), copy(d));
        }
        DisciplineCatalog next = new DisciplineCatalog();
        next.setMaxDisciplines(current.getMaxDisciplines());
        next.setNextId(current.getNextId());
        MeetCatalogPlan plan = new MeetCatalogPlan(next, current.getMaxDisciplines());

        List<Discipline> taken = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        List<Discipline> sorted = new ArrayList<>(incoming);
        sorted.sort(Comparator.comparingInt(Discipline::getId));
        for (Discipline in : sorted) {
            if (in.getId() <= 0) {
                throw new IllegalArgumentException(Messages.get("discipline.idAboveZero"));
            }
            if (!seen.add(in.getId())) {
                throw new IllegalArgumentException(Messages.get("discipline.idTwice", in.getId()));
            }
            Discipline d = copy(in);
            DisciplineService.normalize(d);
            d.setActive(true);
            Discipline before = byId.get(d.getId());
            if (before != null && (!Objects.equals(before.getLevel(), d.getLevel())
                    || !Objects.equals(before.getCategory(), d.getCategory()))) {
                plan.conflicts.add(Messages.get("transfer.disciplineConflict", d.getId(), before.getName(), d.getName()));
                continue;
            }
            byId.put(d.getId(), d);
            taken.add(d);
            if (d.getTeamOf() != null && d.getTeamOf().size() > next.getMaxDisciplines()) {
                next.setMaxDisciplines(d.getTeamOf().size());
            }
        }
        next.setDisciplines(new ArrayList<>(byId.values()));
        if (!plan.conflicts.isEmpty()) {
            return plan;
        }

        Map<Integer, Discipline> currentById = new LinkedHashMap<>();
        current.getDisciplines().forEach(d -> currentById.put(d.getId(), d));
        for (Discipline d : taken) {
            DisciplineService.check(d, next);
            Discipline before = currentById.get(d.getId());
            if (before == null) {
                plan.added.add(d);
                continue;
            }
            if (!before.isActive()) {
                plan.reactivated.add(d);
            }
            String label = d.label();
            compare(plan, d.getId(), label, "name", before.getName(), d.getName());
            compare(plan, d.getId(), label, "short_name", before.getShortName(), d.getShortName());
            compare(plan, d.getId(), label, "type", before.getType(), d.getType());
            compare(plan, d.getId(), label, "shooting_distance", before.getShootingDistance(), d.getShootingDistance());
            if (d.isTeam()) {
                compare(plan, d.getId(), label, "team_size", TeamService.teamSize(before), TeamService.teamSize(d));
            }
            compare(plan, d.getId(), label, "team_of", before.getTeamOf(), d.getTeamOf());
        }
        next.raiseNextId();
        return plan;
    }

    private static void compare(MeetCatalogPlan plan, int id, String label, String field, Object from, Object to) {
        if (!Objects.equals(from, to)) {
            plan.changes.add(new FieldChange(id, label, field, from, to));
        }
    }

    private static Discipline copy(Discipline d) {
        return objectMapper.convertValue(d, Discipline.class);
    }
}
