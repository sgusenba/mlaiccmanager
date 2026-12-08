package com.competition.service;

import com.competition.model.Discipline;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The catalog disciplines a meet refers to. Meet files point at disciplines by
 * their catalog id only (AD-6): the start keys of data.json, the discipline of
 * each team in teams.json and the entries of rankings.json. A team discipline
 * also brings the individual disciplines its team_of counts. relays.json refers
 * to rankings, not disciplines, and start ids carry the id of a start already
 * counted, so neither adds anything.
 *
 * <p>This is the one place that knows where the references are; a meet package
 * carries exactly these disciplines.
 */
final class MeetDisciplineRefs {

    private MeetDisciplineRefs() {
    }

    /**
     * Every discipline id the meet refers to, team_of included as far as the
     * catalog knows the team disciplines. Ids the catalog lacks are returned too,
     * so the caller can report them. Any of the nodes may be null (no file).
     */
    static Set<Integer> collect(JsonNode data, JsonNode teams, JsonNode rankings, Map<Integer, Discipline> catalog) {
        Set<Integer> ids = new TreeSet<>();
        if (data != null) {
            for (JsonNode competitor : data.path("competitors")) {
                for (Iterator<String> keys = competitor.path("starts").fieldNames(); keys.hasNext(); ) {
                    addId(ids, keys.next());
                }
            }
        }
        if (teams != null) {
            for (JsonNode team : teams.path("teams")) {
                if (team.hasNonNull("discipline_id")) {
                    addId(ids, team.get("discipline_id").asText());
                }
            }
        }
        if (rankings != null) {
            for (JsonNode ranking : rankings.path("rankings")) {
                for (JsonNode entry : ranking.path("entries")) {
                    for (JsonNode id : entry.path("discipline_ids")) {
                        addId(ids, id.asText());
                    }
                }
            }
        }
        // A team discipline needs the individual disciplines it counts, at any depth
        Deque<Integer> open = new ArrayDeque<>(ids);
        while (!open.isEmpty()) {
            Discipline d = catalog.get(open.pop());
            if (d != null && d.getTeamOf() != null) {
                for (Integer counted : d.getTeamOf()) {
                    if (counted != null && ids.add(counted)) {
                        open.push(counted);
                    }
                }
            }
        }
        return ids;
    }

    private static void addId(Set<Integer> ids, String value) {
        try {
            ids.add(Integer.parseInt(value.trim()));
        } catch (NumberFormatException e) {
            // Not a discipline id; the loaders reject or ignore such a key themselves
        }
    }
}
