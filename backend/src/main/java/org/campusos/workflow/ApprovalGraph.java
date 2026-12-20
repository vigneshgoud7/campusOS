package org.campusos.workflow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

public final class ApprovalGraph {
    public static final String DEFAULT = """
            {"nodes":[{"id":"start","type":"START"},{"id":"review","type":"REVIEW","role":"FACULTY","scope":"DEPARTMENT"},{"id":"end","type":"END"}],"edges":[{"from":"start","to":"review"},{"from":"review","to":"end"}]}
            """;
    private static final Set<String> TYPES = Set.of("START", "END", "REVIEW", "CONDITION", "ACTION");
    private static final Map<String, Set<String>> REVIEWERS = Map.of(
            "HOD", Set.of("DEPARTMENT"),
            "FACULTY", Set.of("INSTITUTION", "CAMPUS", "DEPARTMENT"),
            "STUDENT", Set.of("INSTITUTION", "CAMPUS", "DEPARTMENT"),
            "CLUB_ORGANIZER", Set.of("CLUB"),
            "RESOURCE_MANAGER", Set.of("CAMPUS", "DEPARTMENT"),
            "FACILITIES_DISPATCHER", Set.of("CAMPUS"),
            "TECHNICIAN", Set.of("CAMPUS"),
            "AUDITOR", Set.of("INSTITUTION", "CAMPUS"),
            "CAMPUS_ADMIN", Set.of("CAMPUS"));
    private static final Set<String> FIELDS = Set.of("purpose");
    private static final Set<String> OPS = Set.of("EQ", "NEQ");

    public record Node(String id, String type, String role, String scope, String action, String field, String op, String value) {}
    public record Edge(String from, String to, String when) {}
    public record Document(List<Node> nodes, List<Edge> edges) {
        public Node node(String id) {
            return nodes.stream().filter(n -> n.id().equals(id)).findFirst()
                    .orElseThrow(() -> invalid("Unknown node " + id));
        }
    }

    private ApprovalGraph() {}

    public static Document read(JsonNode root) {
        if (root == null || !root.isObject()) throw invalid("Graph must be a JSON object");
        if (!root.path("nodes").isArray() || !root.path("edges").isArray() || root.path("nodes").size() > 256 || root.path("edges").size() > 512)
            throw invalid("Use arrays with at most 256 nodes and 512 edges");
        var nodes = new ArrayList<Node>();
        var seen = new HashSet<String>();
        for (var item : root.path("nodes")) {
            String id = text(item, "id");
            if (id == null || !seen.add(id)) throw invalid("Each node needs a unique id");
            nodes.add(new Node(id, text(item, "type"), text(item, "role"), text(item, "scope"),
                    text(item, "action"), text(item, "field"), text(item, "op"), text(item, "value")));
        }
        var edges = new ArrayList<Edge>();
        for (var item : root.path("edges")) {
            edges.add(new Edge(text(item, "from"), text(item, "to"), text(item, "when")));
        }
        return requireValid(new Document(List.copyOf(nodes), List.copyOf(edges)));
    }

    public static Document requireValid(Document graph) {
        if (graph.nodes().isEmpty()) throw invalid("Add at least a start and an end node");
        var ids = new HashSet<String>();
        int starts = 0, ends = 0;
        for (var node : graph.nodes()) {
            if (node.id() == null || node.id().isBlank() || !ids.add(node.id())) throw invalid("Each node needs a unique id");
            if (node.type() == null || !TYPES.contains(node.type())) throw invalid("Unknown node type");
            switch (node.type()) {
                case "START" -> starts++;
                case "END" -> ends++;
                case "REVIEW" -> {
                    var scopes = node.role() == null ? null : REVIEWERS.get(node.role());
                    if (scopes == null || node.scope() == null || !scopes.contains(node.scope())) throw invalid("Reviewer role or scope is not allowed");
                }
                case "CONDITION" -> {
                    if (node.field() == null || node.op() == null || !FIELDS.contains(node.field()) || !OPS.contains(node.op()) || node.value() == null || node.value().isBlank())
                        throw invalid("Conditions need a purpose comparison and a value");
                }
                case "ACTION" -> {
                    if (!"COMPLETE".equals(node.action())) throw invalid("Only the COMPLETE action is allowed");
                }
                default -> throw invalid("Unknown node type");
            }
        }
        if (starts != 1 || ends < 1) throw invalid("A graph needs one START and at least one END");
        var outgoing = new HashMap<String, List<Edge>>();
        var incoming = new HashMap<String, Integer>();
        ids.forEach(id -> { outgoing.put(id, new ArrayList<>()); incoming.put(id, 0); });
        for (var edge : graph.edges()) {
            if (edge.from() == null || edge.to() == null || !ids.contains(edge.from()) || !ids.contains(edge.to()))
                throw invalid("Every edge must connect existing nodes");
            outgoing.get(edge.from()).add(edge);
            incoming.merge(edge.to(), 1, Integer::sum);
        }
        for (var node : graph.nodes()) {
            var next = outgoing.get(node.id());
            switch (node.type()) {
                case "START" -> {
                    if (incoming.get(node.id()) != 0 || next.size() != 1 || next.getFirst().when() != null)
                        throw invalid("START has no inbound edges and exactly one successor");
                }
                case "END" -> {
                    if (!next.isEmpty()) throw invalid("END cannot have outbound edges");
                }
                case "REVIEW", "ACTION" -> {
                    if (next.size() != 1 || next.getFirst().when() != null)
                        throw invalid("REVIEW and ACTION nodes need exactly one unlabeled successor");
                }
                case "CONDITION" -> {
                    boolean match = next.stream().anyMatch(e -> "MATCH".equals(e.when()));
                    boolean fallback = next.stream().anyMatch(e -> "ELSE".equals(e.when()));
                    if (next.size() != 2 || !match || !fallback) throw invalid("CONDITION nodes need MATCH and ELSE successors");
                }
                default -> throw invalid("Unknown node type");
            }
        }
        String start = graph.nodes().stream().filter(n -> "START".equals(n.type())).findFirst().orElseThrow().id();
        var reachable = walk(start, outgoing);
        if (reachable.size() != ids.size()) throw invalid("Every node must be reachable from START");
        if (cycle(ids, outgoing)) throw invalid("Cycles are not allowed");
        // Every sink is an END, so acyclicity guarantees termination from every node.
        return graph;
    }

    public static String successor(Document graph, String nodeId, JsonNode snapshot) {
        var node = graph.node(nodeId);
        var next = graph.edges().stream().filter(e -> e.from().equals(nodeId)).toList();
        if ("CONDITION".equals(node.type())) {
            boolean matched = compare(node, snapshot);
            return next.stream().filter(e -> (matched ? "MATCH" : "ELSE").equals(e.when())).findFirst().orElseThrow().to();
        }
        return next.getFirst().to();
    }

    public static String start(Document graph) {
        return graph.nodes().stream().filter(n -> "START".equals(n.type())).findFirst().orElseThrow().id();
    }

    private static boolean compare(Node node, JsonNode snapshot) {
        String actual = snapshot == null ? "" : snapshot.path(node.field()).asString("");
        return "EQ".equals(node.op()) ? actual.equals(node.value()) : !actual.equals(node.value());
    }

    private static Set<String> walk(String start, Map<String, List<Edge>> outgoing) {
        var seen = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String id = queue.removeFirst();
            if (!seen.add(id)) continue;
            for (var edge : outgoing.get(id)) queue.add(edge.to());
        }
        return seen;
    }

    private static boolean cycle(Set<String> ids, Map<String, List<Edge>> outgoing) {
        var indegree = new HashMap<String, Integer>();
        ids.forEach(id -> indegree.put(id, 0));
        outgoing.values().stream().flatMap(List::stream).forEach(e -> indegree.merge(e.to(), 1, Integer::sum));
        var queue = new ArrayDeque<String>();
        indegree.forEach((id, n) -> { if (n == 0) queue.add(id); });
        int seen = 0;
        while (!queue.isEmpty()) {
            String id = queue.removeFirst();
            seen++;
            for (var edge : outgoing.get(id)) {
                int remaining = indegree.merge(edge.to(), -1, Integer::sum);
                if (remaining == 0) queue.add(edge.to());
            }
        }
        return seen != ids.size();
    }

    private static String text(JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isString()) throw invalid(field + " must be a string");
        return value.asString();
    }

    static ResponseStatusException invalid(String detail) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, detail);
    }
}
