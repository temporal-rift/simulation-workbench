package io.github.temporalrift.workbench.experiment.domain;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;

import io.github.temporalrift.workbench.experiment.ManifestFormat;
import io.github.temporalrift.workbench.experiment.domain.port.out.PolicyReferenceVerifier;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

/**
 * Validates a frozen experiment manifest against the published boundary rules. Structural problems
 * yield {@code INVALID_EXPERIMENT}; malformed portable artifact references (digests, image digests,
 * source revisions, contract versions) yield {@code MANIFEST_MISMATCH}.
 */
public final class ExperimentValidator {

    private static final Set<String> FACTIONS =
            Arrays.stream(Faction.values()).map(Faction::name).collect(Collectors.toUnmodifiableSet());
    private static final Set<Integer> PLAYER_COUNTS = Set.of(3, 4, 5);
    private static final Pattern UINT64 = Pattern.compile("^(0|[1-9]\\d{0,19})$");
    private static final BigInteger MAX_UINT64 = new BigInteger("18446744073709551615");
    /** Bounds that keep one manifest from exhausting the scheduler or the database. */
    static final int MAX_CASES = 100_000;

    public static final int MAX_CONCURRENCY = 64;
    public static final int MAX_CASE_TIMEOUT_SECONDS = 86_400;
    public static final int MAX_REJECTED_CANDIDATES = 1_000;

    private static final int SCHEMA_VERSION = 2;
    private static final int LEGACY_SCHEMA_VERSION = 1;
    private static final Pattern TABLE_ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,62}$");
    private static final int MAX_SEATS = 5;
    private static final String SERVICES_PREFIX = "services.";
    private static final String SCHEMA_VERSION_FIELD = "schemaVersion";
    private static final String LABEL_FIELD = "label";
    private static final String OVERRIDES_FIELD = "overrides";
    private static final String PARAMETER_SPACE_VERSION_FIELD = "parameterSpaceVersion";
    private static final String SEAT_INDEX_FIELD = "seatIndex";
    private static final String POLICY_ID_FIELD = "policyId";
    private static final String POLICY_VERSION_FIELD = "policyVersion";
    private static final String POLICY_DIGEST_FIELD = "policyDigest";
    private static final List<String> SECRET_KEYS = List.of(
            "password",
            "passwd",
            "secret",
            "token",
            "credentials",
            "authorization",
            "private_key",
            "privatekey",
            "api_key",
            "apikey",
            "client_secret");
    private static final Pattern VARIANT_PATH = Pattern.compile("variants\\[\\d+]");
    private static final List<String> SECRET_VALUE_MARKERS = List.of("-----begin", "ghp_", "gho_", "xoxb-", "sk-");
    private static final List<String> LOCAL_PATH_MARKERS =
            List.of("file://", "/home/", "/root/", "/tmp/", "/var/", "c:\\", "c:/", "c:\\\\", "${home}", "%home%");

    private ExperimentValidator() {}

    /**
     * Structural validation of a request manifest, which is always {@code schemaVersion} 2; policy references are not
     * resolved against defined bundles.
     */
    public static ManifestView validate(JsonNode manifest) {
        return validate(manifest, null);
    }

    /** Structural validation of a request manifest plus resolution of every policy reference through the verifier. */
    public static ManifestView validate(JsonNode manifest, PolicyReferenceVerifier policyVerifier) {
        return validate(manifest, policyVerifier, false);
    }

    /**
     * Reads a manifest that was frozen earlier. A {@code schemaVersion} 1 manifest is still readable: each of its
     * policy entries reads as one uniform table named for the policy.
     */
    public static ManifestView validateStored(JsonNode manifest) {
        return validate(manifest, null, true);
    }

    private static ManifestView validate(JsonNode manifest, PolicyReferenceVerifier policyVerifier, boolean stored) {
        if (manifest == null || !manifest.isObject()) {
            throw invalid("manifest must be a JSON object");
        }
        if (!manifest.has(SCHEMA_VERSION_FIELD)) {
            throw invalid(SCHEMA_VERSION_FIELD, "schemaVersion is required");
        }
        int schemaVersion = manifest.get(SCHEMA_VERSION_FIELD).asInt(-1);
        if (schemaVersion != SCHEMA_VERSION && !(stored && schemaVersion == LEGACY_SCHEMA_VERSION)) {
            throw invalid(SCHEMA_VERSION_FIELD, "schemaVersion must be " + SCHEMA_VERSION);
        }
        boolean legacy = schemaVersion == LEGACY_SCHEMA_VERSION;
        var name = text(manifest, "name");
        if (name == null || name.isBlank() || name.length() > 120) {
            throw invalid("name", "name must be 1..120 characters");
        }
        var variants = validateVariants(manifest.get("variants"));
        validateServices(manifest.get("services"));
        validateContracts(manifest.get("contracts"));
        var policies = validatePolicies(manifest.get("policies"), policyVerifier, legacy);
        var seeds = validateSeeds(manifest.get("seeds"));
        var playerCounts = validatePlayerCounts(manifest.get("playerCounts"));
        var factionSets = validateFactionSets(manifest.get("factionSets"), playerCounts);
        var tables = legacy ? legacyTables(policies) : validateTables(manifest.get("tables"), policies, playerCounts);
        validateEnum(manifest, "seatRotationMode", "CYCLIC");
        validateEnum(manifest, "timingMode", "LOGICAL");
        validateBoundedInt(manifest, "concurrency", MAX_CONCURRENCY);
        validateBoundedInt(manifest, "caseWallTimeoutSeconds", MAX_CASE_TIMEOUT_SECONDS);
        validateBoundedInt(manifest, "maxRejectedCandidatesPerWindow", MAX_REJECTED_CANDIDATES);
        validateMatrixSize(variants, tables, seeds, factionSets);
        rejectSecretsAndLocalPaths(manifest);
        return new ManifestView(name, schemaVersion, variants, policies, tables, seeds, playerCounts, factionSets);
    }

    private static List<String> validateVariants(JsonNode variants) {
        if (variants == null || !variants.isArray() || variants.isEmpty()) {
            throw invalid("variants", "variants must be a nonempty array");
        }
        var labels = new ArrayList<String>();
        var seen = new HashSet<String>();
        for (int i = 0; i < variants.size(); i++) {
            var variant = variants.get(i);
            var path = "variants[" + i + "].";
            var label = text(variant, LABEL_FIELD);
            if (label == null || label.isBlank()) {
                throw invalid(path + LABEL_FIELD, "variant label must be a nonempty string");
            }
            if (!seen.add(label)) {
                throw invalid(path + LABEL_FIELD, "variant labels must be unique: " + label);
            }
            labels.add(label);
            artifact(variant.get("rulesArtifact"), path + "rulesArtifact");
            artifact(variant.get("contentArtifact"), path + "contentArtifact");
            digest(text(variant, "effectiveRulesDigest"), path + "effectiveRulesDigest");
            digest(text(variant, "effectiveContentDigest"), path + "effectiveContentDigest");
            validateOverrides(variant, path);
        }
        return List.copyOf(labels);
    }

    private static void validateOverrides(JsonNode variant, String path) {
        var overrides = variant.get(OVERRIDES_FIELD);
        var version = variant.get(PARAMETER_SPACE_VERSION_FIELD);
        if (version != null && (!version.isIntegralNumber() || version.asInt() < 1)) {
            throw invalid(
                    path + PARAMETER_SPACE_VERSION_FIELD, "parameterSpaceVersion must be an integer of at least 1");
        }
        if (overrides == null) {
            return;
        }
        if (!overrides.isObject()) {
            throw invalid(path + OVERRIDES_FIELD, "overrides must be an object of values keyed by parameter");
        }
        // Whether the value's type fits its parameter is decided against the parameter space, as WRONG_TYPE.
        for (var entry : overrides.properties()) {
            try {
                ParameterValue.of(entry.getValue());
            } catch (IllegalArgumentException _) {
                throw invalid(
                        path + OVERRIDES_FIELD + "." + entry.getKey(),
                        "an override must be a number, a boolean, a string, a list of numbers and strings, or null");
            }
        }
        if (!overrides.isEmpty() && version == null) {
            throw invalid(
                    path + PARAMETER_SPACE_VERSION_FIELD, "parameterSpaceVersion is required when overrides are set");
        }
    }

    private static void artifact(JsonNode artifact, String field) {
        if (artifact == null || !artifact.isObject()) {
            throw invalid(field, field + " is required");
        }
        digest(text(artifact, "digest"), field + ".digest");
    }

    private static String digest(String value, String field) {
        if (!ManifestFormat.isDigest(value)) {
            throw mismatch(field, field + " must be a lowercase SHA-256 hex digest");
        }
        return value;
    }

    private static void validateServices(JsonNode services) {
        if (services == null || !services.isObject()) {
            throw invalid("services", "services is required");
        }
        for (String service : List.of("gameService", "timelineService", "readService")) {
            var path = SERVICES_PREFIX + service;
            var node = services.get(service);
            if (node == null || !node.isObject()) {
                throw invalid(path, path + " is required");
            }
            var image = text(node, "imageDigest");
            if (!ManifestFormat.isImageDigest(image)) {
                throw mismatch(path + ".imageDigest", path + ".imageDigest must match sha256:<hex>");
            }
            var revision = text(node, "sourceRevision");
            if (!ManifestFormat.isSourceRevision(revision)) {
                throw mismatch(path + ".sourceRevision", path + ".sourceRevision must be 7..64 lowercase hex");
            }
        }
    }

    private static void validateContracts(JsonNode contracts) {
        if (contracts == null || !contracts.isObject() || contracts.isEmpty()) {
            throw invalid("contracts", "contracts must carry at least one pinned module version");
        }
        for (var entry : contracts.properties()) {
            if (!entry.getValue().isTextual()
                    || !ManifestFormat.isContractVersion(entry.getValue().asString())) {
                var path = "contracts." + entry.getKey();
                throw mismatch(path, path + " must be an exact semantic version");
            }
        }
    }

    private static List<PolicyRef> validatePolicies(
            JsonNode policies, PolicyReferenceVerifier verifier, boolean legacy) {
        if (policies == null || !policies.isArray() || policies.isEmpty()) {
            throw invalid("policies", "policies must be a nonempty array");
        }
        var refs = new ArrayList<PolicyRef>();
        var seen = new HashSet<PolicyRef>();
        for (int i = 0; i < policies.size(); i++) {
            var ref = validatePolicy(policies.get(i), policyPath(i), verifier, legacy);
            if (!legacy && !seen.add(ref)) {
                throw invalid(policyPath(i), "policies must be unique by id and version: " + ref.key());
            }
            refs.add(ref);
        }
        return List.copyOf(refs);
    }

    private static String policyPath(int index) {
        return "policies[" + index + "]";
    }

    private static PolicyRef validatePolicy(
            JsonNode policy, String path, PolicyReferenceVerifier verifier, boolean legacy) {
        var id = text(policy, "id");
        var version = text(policy, "version");
        if (id == null || id.isBlank()) {
            throw invalid(path + ".id", "policy id must be a nonempty string");
        }
        if (version == null || version.isBlank()) {
            throw invalid(path + ".version", "policy version must be a nonempty string");
        }
        var artifactDigest = digest(text(policy, "artifactDigest"), path + ".artifactDigest");
        var parameters = policy.get("parameters");
        if (parameters == null || !parameters.isObject()) {
            throw invalid(path + ".parameters", "policy parameters must be an object");
        }
        if (verifier != null) {
            verifyReference(verifier, path, id, version, artifactDigest, parameterValues(parameters));
        }
        if (legacy) {
            validateSeatAssignment(policy.get("seatAssignment"), path + ".seatAssignment");
        }
        return new PolicyRef(id, version, artifactDigest, integerParameters(parameters));
    }

    /** A schema-version-1 policy entry plays every seat, so it reads as one uniform table of that policy. */
    private static List<TableRef> legacyTables(List<PolicyRef> policies) {
        return policies.stream()
                .map(policy -> new TableRef(policy.id(), Collections.nCopies(MAX_SEATS, policy)))
                .toList();
    }

    private static List<TableRef> validateTables(JsonNode tables, List<PolicyRef> policies, Set<Integer> playerCounts) {
        if (tables == null || !tables.isArray() || tables.isEmpty()) {
            throw invalid("tables", "tables must be a nonempty array");
        }
        int seatCount = playerCounts.stream().mapToInt(Integer::intValue).max().orElseThrow();
        var known = new HashSet<>(policies);
        var used = new HashSet<PolicyRef>();
        var ids = new HashSet<String>();
        var refs = new ArrayList<TableRef>();
        for (int i = 0; i < tables.size(); i++) {
            refs.add(validateTable(tables.get(i), "tables[" + i + "]", seatCount, known, used, ids));
        }
        for (int i = 0; i < policies.size(); i++) {
            if (!used.contains(policies.get(i))) {
                throw invalid(
                        policyPath(i),
                        "no table seat plays policy " + policies.get(i).key());
            }
        }
        return List.copyOf(refs);
    }

    private static TableRef validateTable(
            JsonNode table, String path, int seatCount, Set<PolicyRef> known, Set<PolicyRef> used, Set<String> ids) {
        var id = text(table, "id");
        if (id == null || !TABLE_ID.matcher(id).matches()) {
            throw invalid(path + ".id", "table id must match " + TABLE_ID.pattern());
        }
        if (!ids.add(id)) {
            throw invalid(path + ".id", "table ids must be unique: " + id);
        }
        var seats = table.get("seats");
        if (seats == null || !seats.isArray()) {
            throw invalid(path + ".seats", "table seats must be an array");
        }
        var bySeat = new PolicyRef[seatCount];
        for (int j = 0; j < seats.size(); j++) {
            var seatPath = path + ".seats[" + j + "]";
            var index = seatIndex(seats.get(j), seatPath, seatCount);
            if (bySeat[index] != null) {
                throw invalid(seatPath, "seat " + index + " repeats");
            }
            bySeat[index] = seatPolicy(seats.get(j), seatPath, known);
            used.add(bySeat[index]);
        }
        for (int seat = 0; seat < seatCount; seat++) {
            if (bySeat[seat] == null) {
                throw invalid(path + ".seats", "table needs an entry for seat " + seat);
            }
        }
        return new TableRef(id, List.of(bySeat));
    }

    private static int seatIndex(JsonNode seat, String seatPath, int seatCount) {
        var index = seat != null && seat.isObject() ? seat.get(SEAT_INDEX_FIELD) : null;
        if (index == null || !index.isInt() || index.asInt() < 0 || index.asInt() >= seatCount) {
            throw invalid(seatPath, "seatIndex must be an integer from 0 to " + (seatCount - 1));
        }
        return index.asInt();
    }

    /**
     * The policies entry a seat names: by id and version, and by artifact digest when it gives one. Two entries that
     * share an id and version, such as two parameter sets of one bundle, are told apart only by the digest.
     */
    private static PolicyRef seatPolicy(JsonNode seat, String seatPath, Set<PolicyRef> known) {
        var policyId = text(seat, POLICY_ID_FIELD);
        var policyVersion = text(seat, POLICY_VERSION_FIELD);
        var policyDigest = text(seat, POLICY_DIGEST_FIELD);
        var matches = known.stream()
                .filter(ref -> ref.id().equals(policyId)
                        && ref.version().equals(policyVersion)
                        && (policyDigest == null || ref.artifactDigest().equals(policyDigest)))
                .toList();
        if (policyId == null || policyVersion == null || matches.isEmpty()) {
            throw invalid(seatPath + "." + POLICY_ID_FIELD, "seat names no policies entry");
        }
        if (matches.size() > 1) {
            throw invalid(
                    seatPath + "." + POLICY_DIGEST_FIELD,
                    "seat names more than one policies entry: give the policyDigest");
        }
        return matches.get(0);
    }

    /** The values of a policy entry's parameters: an integer where the number is whole, else its decimal. */
    private static Map<String, Object> parameterValues(JsonNode parameters) {
        var values = new LinkedHashMap<String, Object>();
        parameters.properties().forEach(entry -> {
            var value = entry.getValue();
            values.put(
                    entry.getKey(),
                    value.isIntegralNumber() && value.canConvertToLong() ? (Object) value.asLong() : value.toString());
        });
        return values;
    }

    /** The whole-number parameters of an entry; the verifier refuses any other value of a bundle that declares them. */
    private static Map<String, Integer> integerParameters(JsonNode parameters) {
        var values = new TreeMap<String, Integer>();
        parameters.properties().forEach(entry -> {
            if (entry.getValue().isIntegralNumber() && entry.getValue().canConvertToInt()) {
                values.put(entry.getKey(), entry.getValue().asInt());
            }
        });
        return values;
    }

    /** How an error names a policy: {@code policy id@version}. */
    private static String policyName(String id, String version) {
        return "policy " + id + "@" + version;
    }

    private static void verifyReference(
            PolicyReferenceVerifier verifier,
            String path,
            String id,
            String version,
            String artifactDigest,
            Map<String, Object> parameters) {
        var result = verifier.verify(id, version, artifactDigest, parameters);
        switch (result.status()) {
            case VALID -> {
                // The reference names a defined bundle; nothing to report.
            }
            case UNKNOWN_POLICY -> throw invalid(path + ".id", "unknown policy " + id + "@" + version);
            case UNSUPPORTED_PARAMETERS ->
                throw invalid(path + ".parameters", policyName(id, version) + " accepts no parameters");
            case UNKNOWN_PARAMETER ->
                throw invalid(
                        path + ".parameters." + result.parameter(),
                        policyName(id, version) + " declares no parameter " + result.parameter());
            case INVALID_PARAMETER_VALUE ->
                throw invalid(
                        path + ".parameters." + result.parameter(),
                        policyName(id, version) + " parameter " + result.parameter()
                                + " must be an integer in its range and on its step");
            case DIGEST_MISMATCH ->
                throw mismatch(
                        path + ".artifactDigest",
                        policyName(id, version) + " artifactDigest does not match the defined bundle");
        }
    }

    private static void validateSeatAssignment(JsonNode seats, String path) {
        if (seats == null || !seats.isArray() || seats.isEmpty()) {
            throw invalid(path, "policy seatAssignment must be a nonempty array");
        }
        var seenSeats = new HashSet<String>();
        for (int i = 0; i < seats.size(); i++) {
            validateSeat(seats.get(i), path + "[" + i + "]", seenSeats);
        }
    }

    private static void validateSeat(JsonNode seat, String path, Set<String> seenSeats) {
        if (!seat.isObject()
                || !seat.has(SEAT_INDEX_FIELD)
                || seat.get(SEAT_INDEX_FIELD).asInt(-1) < 0) {
            throw invalid(path + "." + SEAT_INDEX_FIELD, "seatAssignment seatIndex must be a nonnegative integer");
        }
        var policyId = text(seat, POLICY_ID_FIELD);
        var policyVersion = text(seat, POLICY_VERSION_FIELD);
        if (policyId == null || policyId.isBlank()) {
            throw invalid(path + "." + POLICY_ID_FIELD, "seatAssignment policyId must be nonempty");
        }
        if (policyVersion == null || policyVersion.isBlank()) {
            throw invalid(path + "." + POLICY_VERSION_FIELD, "seatAssignment policyVersion must be nonempty");
        }
        if (!seenSeats.add(seat.get(SEAT_INDEX_FIELD).asInt() + "|" + policyId + "|" + policyVersion)) {
            throw invalid(path, "policy seatAssignment entries must be unique");
        }
    }

    private static List<String> validateSeeds(JsonNode seeds) {
        if (seeds == null || !seeds.isArray() || seeds.isEmpty()) {
            throw invalid("seeds", "seeds must be a nonempty array");
        }
        var values = new ArrayList<String>();
        var seen = new HashSet<String>();
        for (int i = 0; i < seeds.size(); i++) {
            var seed = seeds.get(i);
            var path = "seeds[" + i + "]";
            if (!seed.isTextual()) {
                throw invalid(path, "seeds must be decimal uint64 strings");
            }
            var value = seed.asString();
            if (!UINT64.matcher(value).matches() || new BigInteger(value).compareTo(MAX_UINT64) > 0) {
                throw invalid(path, "seed out of uint64 range: " + value);
            }
            if (!seen.add(value)) {
                throw invalid(path, "seeds must be unique: " + value);
            }
            values.add(value);
        }
        return List.copyOf(values);
    }

    private static Set<Integer> validatePlayerCounts(JsonNode counts) {
        if (counts == null || !counts.isArray() || counts.isEmpty()) {
            throw invalid("playerCounts", "playerCounts must be a nonempty array");
        }
        var values = new HashSet<Integer>();
        for (int i = 0; i < counts.size(); i++) {
            var count = counts.get(i);
            var path = "playerCounts[" + i + "]";
            if (!count.isInt() && !count.isLong()) {
                throw invalid(path, "playerCounts must be integers");
            }
            int value = count.asInt();
            if (!PLAYER_COUNTS.contains(value)) {
                throw invalid(path, "playerCounts must be a subset of [3, 4, 5]: " + value);
            }
            if (!values.add(value)) {
                throw invalid(path, "playerCounts must be unique: " + value);
            }
        }
        return Set.copyOf(values);
    }

    private static List<List<String>> validateFactionSets(JsonNode sets, Set<Integer> playerCounts) {
        if (sets == null || !sets.isArray() || sets.isEmpty()) {
            throw invalid("factionSets", "factionSets must be a nonempty array");
        }
        var normalized = new ArrayList<List<String>>();
        var seen = new HashSet<String>();
        for (int i = 0; i < sets.size(); i++) {
            normalized.add(validateFactionSet(sets.get(i), "factionSets[" + i + "]", playerCounts, seen));
        }
        return List.copyOf(normalized);
    }

    private static List<String> validateFactionSet(
            JsonNode set, String path, Set<Integer> playerCounts, Set<String> seen) {
        if (set == null || !set.isArray() || set.size() < 3 || set.size() > 5) {
            throw invalid(path, "every faction set must carry 3..5 factions");
        }
        var factions = new ArrayList<String>();
        for (int j = 0; j < set.size(); j++) {
            var faction = set.get(j);
            if (!faction.isTextual() || !FACTIONS.contains(faction.asString())) {
                throw invalid(path + "[" + j + "]", "unknown faction: " + faction);
            }
            factions.add(faction.asString());
        }
        if (new HashSet<>(factions).size() != factions.size()) {
            throw invalid(path, "faction set carries a duplicate faction: " + factions);
        }
        if (!playerCounts.contains(factions.size())) {
            throw invalid(path, "faction set size " + factions.size() + " is not a selected player count");
        }
        var sorted = factions.stream().sorted().toList();
        if (!seen.add(String.join(",", sorted))) {
            throw invalid(path, "factionSets must be unique: " + factions);
        }
        return sorted;
    }

    private static void validateEnum(JsonNode manifest, String field, String expected) {
        if (!manifest.has(field) || !expected.equals(text(manifest, field))) {
            throw invalid(field, field + " must be " + expected);
        }
    }

    private static void validateMatrixSize(
            List<String> variants, List<TableRef> tables, List<String> seeds, List<List<String>> factionSets) {
        long coordinatesPerSeed = factionSets.stream().mapToLong(List::size).sum();
        long cases = (long) seeds.size() * variants.size() * tables.size() * coordinatesPerSeed;
        if (cases > MAX_CASES) {
            throw invalid("the manifest expands to " + cases + " cases; at most " + MAX_CASES + " are allowed");
        }
    }

    private static void validateBoundedInt(JsonNode manifest, String field, int max) {
        var node = manifest.get(field);
        if (node == null || !node.isInt() || node.asInt() < 1 || node.asInt() > max) {
            throw invalid(field, field + " must be an integer from 1 to " + max);
        }
    }

    static void rejectSecretsAndLocalPaths(JsonNode manifest) {
        inspect(manifest, "");
    }

    private static void inspect(JsonNode node, String path) {
        if (node.isObject()) {
            for (var entry : node.properties()) {
                var child = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
                rejectSecretFieldName(entry.getKey(), child);
                if (isVariantOverrides(path, entry)) {
                    inspectOverrideValues(entry.getValue(), child);
                } else {
                    inspectValue(entry.getValue(), child);
                }
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                inspectValue(node.get(i), path + "[" + i + "]");
            }
        }
    }

    private static boolean isVariantOverrides(String path, Map.Entry<String, JsonNode> entry) {
        return OVERRIDES_FIELD.equals(entry.getKey())
                && entry.getValue().isObject()
                && VARIANT_PATH.matcher(path).matches();
    }

    /**
     * The keys of a variant's overrides are parameter keys, such as a score delta named for its reason, and are checked
     * against the parameter space; they are not field names that could carry a credential, so only the values are
     * scanned.
     */
    private static void inspectOverrideValues(JsonNode overrides, String path) {
        for (var override : overrides.properties()) {
            inspectValue(override.getValue(), path + "." + override.getKey());
        }
    }

    private static void inspectValue(JsonNode value, String path) {
        if (value.isTextual()) {
            rejectSecretOrLocalValue(value.asString(), path);
        } else {
            inspect(value, path);
        }
    }

    private static void rejectSecretFieldName(String fieldName, String path) {
        var segments = new HashSet<>(List.of(fieldName.toLowerCase().split("[^a-z0-9]+")));
        for (String key : SECRET_KEYS) {
            var keySegments = List.of(key.split("[^a-z0-9]+"));
            if (segments.containsAll(keySegments)) {
                throw invalid(path, "manifest must not carry credentials or secrets: " + fieldName);
            }
        }
    }

    private static void rejectSecretOrLocalValue(String value, String path) {
        var lower = value.toLowerCase();
        for (String marker : SECRET_VALUE_MARKERS) {
            if (lower.startsWith(marker)) {
                throw invalid(path, "manifest must not carry credentials or secrets");
            }
        }
        for (String marker : LOCAL_PATH_MARKERS) {
            if (lower.startsWith(marker)) {
                throw invalid(path, "manifest must not carry machine-local paths: " + marker);
            }
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.has(field)) {
            return null;
        }
        var value = node.get(field);
        return value.isTextual() ? value.asString() : null;
    }

    private static ExperimentValidationException invalid(String message) {
        return new ExperimentValidationException(ExperimentErrorCode.INVALID_EXPERIMENT, message);
    }

    private static ExperimentValidationException invalid(String field, String message) {
        return new ExperimentValidationException(ExperimentErrorCode.INVALID_EXPERIMENT, message, field);
    }

    private static ExperimentValidationException mismatch(String field, String message) {
        return new ExperimentValidationException(ExperimentErrorCode.MANIFEST_MISMATCH, message, field);
    }

    /** Validated, normalized view of a manifest for freeze and matrix enumeration. */
    public record ManifestView(
            String name,
            int schemaVersion,
            List<String> variantLabels,
            List<PolicyRef> policies,
            List<TableRef> tables,
            List<String> seeds,
            Set<Integer> playerCounts,
            List<List<String>> factionSets) {}

    /** A policy bundle by id and version. */
    public record PolicyRef(String id, String version, String artifactDigest, Map<String, Integer> parameters) {

        public PolicyRef {
            parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        }

        public PolicyRef(String id, String version, String artifactDigest) {
            this(id, version, artifactDigest, Map.of());
        }

        /** A reference that names no digest, for the baselines whose id and version already identify them. */
        public PolicyRef(String id, String version) {
            this(id, version, null);
        }

        String key() {
            return id + "@" + version + (artifactDigest == null ? "" : "#" + artifactDigest.substring(0, 12));
        }
    }

    /** A named assignment of a policy to each seat index, in seat order. */
    public record TableRef(String id, List<PolicyRef> seats) {
        public boolean uniform() {
            return seats.stream().distinct().count() == 1;
        }
    }
}
