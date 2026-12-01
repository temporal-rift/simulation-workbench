package io.github.temporalrift.workbench.analysis.application.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.analysis.application.port.in.RescoreRunUseCase;
import io.github.temporalrift.workbench.analysis.domain.AnalysisResourceNotFoundException;
import io.github.temporalrift.workbench.analysis.domain.game.AnalyzedCase;
import io.github.temporalrift.workbench.analysis.domain.game.CaseOutcome;
import io.github.temporalrift.workbench.analysis.domain.game.GameEvent;
import io.github.temporalrift.workbench.analysis.domain.game.GameRecord;
import io.github.temporalrift.workbench.analysis.domain.port.out.RunSource;
import io.github.temporalrift.workbench.analysis.domain.port.out.VariantScoring;
import io.github.temporalrift.workbench.analysis.domain.scoring.BetOutcome;
import io.github.temporalrift.workbench.analysis.domain.scoring.Escalation;
import io.github.temporalrift.workbench.analysis.domain.scoring.ExclusiveGroup;
import io.github.temporalrift.workbench.analysis.domain.scoring.InvalidScoringModelException;
import io.github.temporalrift.workbench.analysis.domain.scoring.ReasonPoints;
import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringCalculator;
import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringResult;
import io.github.temporalrift.workbench.analysis.domain.scoring.ScoringEngine;
import io.github.temporalrift.workbench.analysis.domain.scoring.Standings;
import io.github.temporalrift.workbench.shared.execution.CaseState;
import io.github.temporalrift.workbench.shared.game.EndReason;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class RescoreRunQueryHandlerTest {

    private static final UUID RUN = new UUID(0, 1);
    private static final List<Faction> TABLE = List.of(Faction.WEAVERS, Faction.ERASERS, Faction.PROPHETS);
    private static final Map<String, Integer> DELTAS =
            Map.of("CHAIN_LINK_ADDED", 3, "CHAIN_LINK_MISSED", -1, "CHAIN_COMPLETED", 10);

    private final List<AnalyzedCase> cases = new ArrayList<>();
    private final Map<UUID, GameRecord> games = new java.util.HashMap<>();
    private int caseReads;
    private final RunSource source = new RunSource() {
        @Override
        public Optional<UUID> experimentOf(UUID runId) {
            return RUN.equals(runId) ? Optional.of(new UUID(9, 9)) : Optional.empty();
        }

        @Override
        public List<AnalyzedCase> cases(UUID runId) {
            caseReads++;
            return List.copyOf(cases);
        }

        @Override
        public Optional<GameRecord> countingGame(UUID runId, AnalyzedCase analyzedCase) {
            return Optional.ofNullable(games.get(analyzedCase.caseId()));
        }
    };
    private final VariantScoring scoring = (experimentId, variant) ->
            "v".equals(variant) ? Optional.of(new VariantScoring.Rules(DELTAS, 5)) : Optional.empty();
    private final RescoreRunQueryHandler handler = new RescoreRunQueryHandler(source, scoring);

    /** Prices exactly what {@link #DELTAS} configures, the Weaver's link as an escalation. */
    private static ScoringEngine engine(int maxEras) {
        return new ScoringEngine(
                maxEras,
                List.of(new ReasonPoints("CHAIN_LINK_MISSED", -1), new ReasonPoints("CHAIN_COMPLETED", 10)),
                List.of(new Escalation("weaver-link", List.of("CHAIN_LINK_ADDED"), 2, 2, Set.of(BetOutcome.MISSED))));
    }

    private void add(String seed, CaseState state, int eras, EndReason endReason) {
        var id = UUID.randomUUID();
        var outcome = state == CaseState.SUCCEEDED
                ? new CaseOutcome(endReason, Set.of(0), List.of(0, 0, 0), eras, 0, 0)
                : null;
        cases.add(new AnalyzedCase(id, "v", "t", seed, 3, List.of(), TABLE, state, outcome));
        if (state == CaseState.SUCCEEDED) {
            games.put(id, weaverGame(eras));
        }
    }

    /** The Weaver wins its link in every recorded era. */
    private static GameRecord weaverGame(int eras) {
        var events = new ArrayList<GameEvent>();
        for (var era = 1; era <= eras; era++) {
            events.add(new GameEvent.SpecialPlayed(0, era, SpecialAction.THREAD));
            events.add(new GameEvent.ScoreRecorded(0, era, "CHAIN_LINK_ADDED", 3));
        }
        return new GameRecord(events, List.of(), List.of());
    }

    private RescoreRunUseCase.Query query(ScoringEngine engine) {
        return new RescoreRunUseCase.Query(RUN, engine, "v", "t");
    }

    @Test
    void sweepMatchesStandaloneAndUsesOneUnfinishedSnapshot() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        var events = new ArrayList<>(games.get(cases.getFirst().caseId()).events());
        for (int era = 1; era <= 3; era++) {
            events.add(new GameEvent.ScoreRecorded(1, era, "CHAIN_COMPLETED", 10));
        }
        games.put(cases.getFirst().caseId(), new GameRecord(events, List.of(), List.of()));
        add("2", CaseState.RUNNING, 0, null);
        var result = handler.handle(new RescoreRunUseCase.Query(
                RUN, engine(5), "v", "t", List.of("reasonPoints.CHAIN_COMPLETED", "escalations.weaver-link.base")));
        assertThat(caseReads).isEqualTo(1);
        assertThat(result.complete()).isFalse();
        assertThat(result.sensitivity()).hasSize(4);
        var neighbors = List.of(
                new ScoringEngine(
                        5,
                        List.of(new ReasonPoints("CHAIN_LINK_MISSED", -1), new ReasonPoints("CHAIN_COMPLETED", 9)),
                        engine(5).escalations()),
                new ScoringEngine(
                        5,
                        List.of(new ReasonPoints("CHAIN_LINK_MISSED", -1), new ReasonPoints("CHAIN_COMPLETED", 11)),
                        engine(5).escalations()),
                new ScoringEngine(
                        5,
                        engine(5).reasonPoints(),
                        List.of(new Escalation(
                                "weaver-link", List.of("CHAIN_LINK_ADDED"), 1, 2, Set.of(BetOutcome.MISSED)))),
                new ScoringEngine(
                        5,
                        engine(5).reasonPoints(),
                        List.of(new Escalation(
                                "weaver-link", List.of("CHAIN_LINK_ADDED"), 3, 2, Set.of(BetOutcome.MISSED)))));
        for (int i = 0; i < neighbors.size(); i++) {
            var standalone = handler.handle(query(neighbors.get(i)));
            var sensitivity = result.sensitivity().get(i);
            assertThat(sensitivity.cells()).hasSize(standalone.cells().size());
            for (var cell : sensitivity.cells()) {
                var base = result.cells().stream()
                        .filter(c -> c.faction() == cell.faction())
                        .findFirst()
                        .orElseThrow();
                var expected = standalone.cells().stream()
                        .filter(c -> c.faction() == cell.faction())
                        .findFirst()
                        .orElseThrow();
                assertThat(cell.ratio()).isEqualTo(expected.ratio());
                assertThat(cell.delta()).isEqualTo(expected.ratio() - base.ratio());
            }
            assertThat(standalone.sensitivity()).isNull();
        }
        assertThat(result.sensitivity().getFirst().cells())
                .filteredOn(cell -> cell.faction() == Faction.WEAVERS)
                .singleElement()
                .satisfies(cell -> assertThat(cell.delta()).isEqualTo(1.5));
    }

    @Test
    void sweepReportsOutOfRangeAndEvaluatesTheOtherDirection() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        var atLimit = new ScoringEngine(
                5,
                engine(5).reasonPoints(),
                List.of(new Escalation("weaver-link", List.of("CHAIN_LINK_ADDED"), 2, 20, Set.of(BetOutcome.MISSED))));
        var result = handler.handle(
                new RescoreRunUseCase.Query(RUN, atLimit, "v", "t", List.of("escalations.weaver-link.increment")));
        assertThat(result.sensitivity().getFirst().status())
                .isEqualTo(io.github.temporalrift.workbench.analysis.domain.scoring.RescoringResult.Status.EVALUATED);
        assertThat(result.sensitivity().getLast().status())
                .isEqualTo(
                        io.github.temporalrift.workbench.analysis.domain.scoring.RescoringResult.Status.OUT_OF_RANGE);
        assertThat(result.sensitivity().getLast().cells()).isEmpty();
    }

    @Test
    void invalidAndDuplicateSweepPathsAreRefusedBeforeReadingCases() {
        for (var paths : List.of(
                List.of("reasonPoints.UNKNOWN"),
                List.of("reasonPoints.CHAIN_COMPLETED", "reasonPoints.CHAIN_COMPLETED"),
                List.of("reasonPoints.CHAIN_COMPLETED", "reasonPoints.UNKNOWN"),
                List.of("maxEras"))) {
            int badIndex = paths.size() - 1;
            assertThatThrownBy(() -> handler.handle(new RescoreRunUseCase.Query(RUN, engine(5), "v", "t", paths)))
                    .isInstanceOfSatisfying(
                            InvalidScoringModelException.class,
                            e -> assertThat(e.field()).isEqualTo("sweep[" + badIndex + "]"));
        }
        assertThat(caseReads).isZero();
    }

    @Test
    void evaluatesMaximumSweepInOneCaseRead() {
        for (int i = 0; i < 1000; i++) {
            add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        }
        var reasons = new ArrayList<ReasonPoints>();
        reasons.add(new ReasonPoints("CHAIN_LINK_ADDED", 2));
        for (int i = 1; i < 24; i++) {
            reasons.add(new ReasonPoints("REASON_" + i, 1));
        }
        var engine = new ScoringEngine(5, reasons, List.of());
        var configured = new java.util.HashMap<String, Integer>();
        reasons.forEach(reason -> configured.put(reason.scoreReason(), reason.points()));
        VariantScoring rules = (experiment, variant) -> Optional.of(new VariantScoring.Rules(configured, 5));
        var paths = reasons.stream()
                .map(reason -> "reasonPoints." + reason.scoreReason())
                .toList();
        var result = new RescoreRunQueryHandler(source, rules)
                .handle(new RescoreRunUseCase.Query(RUN, engine, "v", "t", paths));
        assertThat(result.sensitivity()).hasSize(48);
        assertThat(result.sensitivity())
                .allSatisfy(item -> assertThat(item.cells()).hasSize(3));
        assertThat(caseReads).isEqualTo(1);
    }

    @Test
    void judgesTheCasesTheRaceCanEndInAndCountsTheTruncatedOnes() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        add("2", CaseState.SUCCEEDED, 5, EndReason.WIN_CONDITION_MET);
        add("3", CaseState.SUCCEEDED, 3, EndReason.WIN_CONDITION_MET);

        var result = handler.handle(query(engine(5)));

        assertThat(result.complete()).isTrue();
        assertThat(result.playerCounts()).singleElement().satisfies(counts -> {
            assertThat(counts.judgedCases()).isEqualTo(2);
            assertThat(counts.truncatedCases()).isEqualTo(1);
            assertThat(counts.meanEras()).isEqualTo(5.0);
        });
        assertThat(result.cells()).hasSize(3);
        assertThat(result.cells().stream().filter(cell -> cell.faction() == Faction.WEAVERS))
                .singleElement()
                .satisfies(cell -> assertThat(cell.ratio()).isEqualTo(3.0));
    }

    @Test
    void anUnfinishedCaseMakesTheRescoringIncompleteAndIsNotUsed() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        add("2", CaseState.RUNNING, 0, null);

        var result = handler.handle(query(engine(5)));

        assertThat(result.complete()).isFalse();
        assertThat(result.playerCounts())
                .singleElement()
                .satisfies(counts -> assertThat(counts.judgedCases()).isEqualTo(1));
    }

    @Test
    void aPlayerCountWhoseCasesAreAllTruncatedHasNoCellsAndNoMean() {
        add("1", CaseState.SUCCEEDED, 3, EndReason.WIN_CONDITION_MET);

        var result = handler.handle(query(engine(5)));

        assertThat(result.cells()).isEmpty();
        assertThat(result.playerCounts()).singleElement().satisfies(counts -> {
            assertThat(counts.judgedCases()).isZero();
            assertThat(counts.truncatedCases()).isEqualTo(1);
            assertThat(counts.meanEras()).isNull();
        });
    }

    @Test
    void equalRequestsGiveEqualResults() {
        for (var seed = 1; seed <= 6; seed++) {
            add("" + seed, CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        }

        assertThat(handler.handle(query(engine(9)))).isEqualTo(handler.handle(query(engine(9))));
    }

    @Test
    void anUnknownRunVariantOrTableIsNotFound() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);

        var unknownRun = new RescoreRunUseCase.Query(new UUID(5, 5), engine(5), "v", "t");
        var unknownVariant = new RescoreRunUseCase.Query(RUN, engine(5), "other", "t");
        var unknownTable = new RescoreRunUseCase.Query(RUN, engine(5), "v", "other");

        assertThatThrownBy(() -> handler.handle(unknownRun)).isInstanceOf(AnalysisResourceNotFoundException.class);
        assertThatThrownBy(() -> handler.handle(unknownVariant)).isInstanceOf(AnalysisResourceNotFoundException.class);
        assertThatThrownBy(() -> handler.handle(unknownTable)).isInstanceOf(AnalysisResourceNotFoundException.class);
    }

    @Test
    void anInvalidEngineIsRefusedNamingTheValue() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);

        assertThatThrownBy(() -> handler.handle(query(engine(0))))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        e -> assertThat(e.field()).isEqualTo("engine.maxEras"));
    }

    @Test
    void aReasonTheVariantConfiguresButTheEngineLeavesUnpricedIsRefusedNamingEveryOne() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        var weaverOnly = new ScoringEngine(5, List.of(new ReasonPoints("CHAIN_LINK_MISSED", -1)), List.of());

        assertThatThrownBy(() -> handler.handle(query(weaverOnly)))
                .isInstanceOfSatisfying(InvalidScoringModelException.class, e -> {
                    assertThat(e.field()).isEqualTo("engine");
                    assertThat(e.getMessage()).contains("CHAIN_COMPLETED", "CHAIN_LINK_ADDED");
                });
    }

    @Test
    void aPricedReasonTheVariantDoesNotConfigureIsRefusedNamingTheItem() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        var flat = new ScoringEngine(
                5,
                List.of(
                        new ReasonPoints("CHAIN_LINK_MISSED", -1),
                        new ReasonPoints("CHAIN_COMPLETED", 10),
                        new ReasonPoints("MIMIC_NEVER_TRACED", 1)),
                List.of(new Escalation("weaver-link", List.of("CHAIN_LINK_ADDED"), 2, 2, Set.of(BetOutcome.MISSED))));
        var escalated = new ScoringEngine(
                5,
                List.of(new ReasonPoints("CHAIN_LINK_MISSED", -1), new ReasonPoints("CHAIN_COMPLETED", 10)),
                List.of(new Escalation(
                        "weaver-link",
                        List.of("CHAIN_LINK_ADDED", "MIMIC_NEVER_TRACED"),
                        2,
                        2,
                        Set.of(BetOutcome.MISSED))));

        assertThatThrownBy(() -> handler.handle(query(flat)))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        e -> assertThat(e.field()).isEqualTo("engine.reasonPoints[2].scoreReason"));
        assertThatThrownBy(() -> handler.handle(query(escalated)))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        e -> assertThat(e.field()).startsWith("engine.escalations[0].scoreReasons["));
    }

    @Test
    void theCoverageIsCheckedBeforeAnyCaseOrTableIsRead() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        var unpriced = new ScoringEngine(5, List.of(new ReasonPoints("CHAIN_LINK_MISSED", -1)), List.of());
        var unknownTable = new RescoreRunUseCase.Query(RUN, unpriced, "v", "other");

        assertThatThrownBy(() -> handler.handle(unknownTable)).isInstanceOf(InvalidScoringModelException.class);
    }

    @Test
    void aRecordedReasonTheVariantDoesNotConfigureFailsTheRequestInsteadOfCountingZero() {
        var id = UUID.randomUUID();
        var outcome = new CaseOutcome(EndReason.TIMELINE_STABILIZED, Set.of(0), List.of(0, 0, 0), 5, 0, 0);
        cases.add(new AnalyzedCase(id, "v", "t", "1", 3, List.of(), TABLE, CaseState.SUCCEEDED, outcome));
        games.put(
                id,
                new GameRecord(
                        List.of(new GameEvent.ScoreRecorded(0, 1, "MIMIC_NEVER_TRACED", 2)), List.of(), List.of()));

        assertThatThrownBy(() -> handler.handle(query(engine(5))))
                .isInstanceOfSatisfying(InvalidScoringModelException.class, e -> {
                    assertThat(e.field()).isEqualTo("engine");
                    assertThat(e.getMessage()).contains("MIMIC_NEVER_TRACED");
                });
    }

    @Test
    void theRecordedPointsAreNotUsed() {
        var id = UUID.randomUUID();
        var outcome = new CaseOutcome(EndReason.TIMELINE_STABILIZED, Set.of(0), List.of(0, 0, 0), 5, 0, 0);
        cases.add(new AnalyzedCase(id, "v", "t", "1", 3, List.of(), TABLE, CaseState.SUCCEEDED, outcome));
        // The Erasers' seat records a completion worth 99 in the game, which the engine prices at 10. The Weaver
        // records a link worth 150 in the game, which the engine scores at 2: by recorded points the Weaver would win.
        games.put(
                id,
                new GameRecord(
                        List.of(
                                new GameEvent.ScoreRecorded(1, 1, "CHAIN_COMPLETED", 99),
                                new GameEvent.ScoreRecorded(0, 1, "CHAIN_LINK_ADDED", 150)),
                        List.of(),
                        List.of()));

        var result = handler.handle(query(engine(5)));

        assertThat(result.cells())
                .filteredOn(cell -> cell.faction() == Faction.ERASERS)
                .singleElement()
                .satisfies(cell -> assertThat(cell.ratio()).isEqualTo(3.0));
    }

    private static ScoringEngine placement(int maxEras) {
        var base = engine(maxEras);
        return new ScoringEngine(
                maxEras,
                base.reasonPoints(),
                base.escalations(),
                new Standings(Standings.Format.ERA_PLACEMENT, List.of(2, 1)),
                List.of(),
                null);
    }

    private RescoreRunUseCase.Query query(
            ScoringEngine engine, RescoreRunUseCase.SeedSelection seeds, RescoringCalculator.Bootstrap bootstrap) {
        return new RescoreRunUseCase.Query(RUN, engine, "v", "t", null, seeds, bootstrap);
    }

    @Test
    void seedSelectionCountsPositionsOverEveryCaseOfTheRunBeforeAnyFilter() {
        // Seed 99 belongs to another table: it is still position 0, so ODD takes 100, 102 and 104.
        cases.add(
                new AnalyzedCase(UUID.randomUUID(), "v", "other", "99", 3, List.of(), TABLE, CaseState.PENDING, null));
        for (var seed = 100; seed <= 105; seed++) {
            add("" + seed, CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        }

        var odd = handler.handle(query(engine(5), RescoreRunUseCase.SeedSelection.ODD, null));
        var even = handler.handle(query(engine(5), RescoreRunUseCase.SeedSelection.EVEN, null));
        var all = handler.handle(query(engine(5), RescoreRunUseCase.SeedSelection.ALL, null));

        assertThat(odd.playerCounts().getFirst().judgedCases()).isEqualTo(3);
        assertThat(even.playerCounts().getFirst().judgedCases()).isEqualTo(3);
        assertThat(all.playerCounts().getFirst().judgedCases()).isEqualTo(6);
        assertThat(all).isEqualTo(handler.handle(query(engine(5))));
    }

    @Test
    void aRequestWithoutTheNewFieldsReportsNeitherIntervalsNorPlacementDiagnostics() {
        for (var seed = 1; seed <= 4; seed++) {
            add("" + seed, CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        }

        var result = handler.handle(query(engine(5)));

        assertThat(result.cells()).allSatisfy(cell -> {
            assertThat(cell.bootstrapped()).isFalse();
            assertThat(cell.interval()).isNull();
            assertThat(cell.control()).isNull();
            assertThat(cell.difference()).isNull();
        });
        assertThat(result.playerCounts()).allSatisfy(counts -> {
            assertThat(counts.winnerChangedCases()).isNull();
            assertThat(counts.sharedWinCases()).isNull();
            assertThat(counts.fractionalWinCases()).isNull();
        });
    }

    @Test
    void placementReportsTheControlTheDifferenceAndIdenticalResamplesForARepeatedRequest() {
        for (var seed = 1; seed <= 8; seed++) {
            add("" + seed, CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        }
        var bootstrap = new RescoringCalculator.Bootstrap(42, 1000);

        var first = handler.handle(query(placement(5), RescoreRunUseCase.SeedSelection.ALL, bootstrap));
        var again = handler.handle(query(placement(5), RescoreRunUseCase.SeedSelection.ALL, bootstrap));

        assertThat(first).isEqualTo(again);
        assertThat(first.cells()).allSatisfy(cell -> {
            assertThat(cell.bootstrapped()).isTrue();
            assertThat(cell.control()).isNotNull();
            assertThat(cell.difference().value())
                    .isEqualTo(cell.ratio() - cell.control().ratio());
        });
        var weavers = first.cells().stream()
                .filter(cell -> cell.faction() == Faction.WEAVERS)
                .findFirst()
                .orElseThrow();
        assertThat(weavers.ratio()).isEqualTo(3.0);
        assertThat(weavers.interval()).isNotNull();
        // Placement and control rank the same games alike, so on identical resamples the paired difference is 0.
        assertThat(weavers.difference().interval().lower()).isZero();
        assertThat(weavers.difference().interval().upper()).isZero();
        assertThat(first.playerCounts().getFirst().winnerChangedCases()).isZero();
        assertThat(first.playerCounts().getFirst().sharedWinCases()).isZero();
    }

    @Test
    void aCellSupportedByFewerThanTwoSeedsReportsNullBootstrapIntervals() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);

        var result = handler.handle(
                query(placement(5), RescoreRunUseCase.SeedSelection.ALL, new RescoringCalculator.Bootstrap(7, 1000)));

        assertThat(result.cells()).isNotEmpty().allSatisfy(cell -> {
            assertThat(cell.bootstrapped()).isTrue();
            assertThat(cell.interval()).isNull();
            assertThat(cell.control().interval()).isNull();
            assertThat(cell.difference().interval()).isNull();
        });
    }

    @Test
    void anInvalidGroupOrAwardListIsRefusedNamingItsPosition() {
        add("1", CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        var base = engine(5);
        var escalated = new ScoringEngine(
                5,
                base.reasonPoints(),
                base.escalations(),
                Standings.TOTAL,
                List.of(new ExclusiveGroup("a", List.of("CHAIN_COMPLETED", "CHAIN_LINK_ADDED"))),
                null);
        var repeated = new ScoringEngine(
                5,
                base.reasonPoints(),
                base.escalations(),
                Standings.TOTAL,
                List.of(
                        new ExclusiveGroup("a", List.of("CHAIN_COMPLETED", "CHAIN_LINK_MISSED")),
                        new ExclusiveGroup("b", List.of("CHAIN_COMPLETED", "CHAIN_LINK_MISSED"))),
                null);
        var increasing = new ScoringEngine(
                5,
                base.reasonPoints(),
                base.escalations(),
                new Standings(Standings.Format.ERA_PLACEMENT, List.of(1, 2)),
                List.of(),
                null);

        assertThatThrownBy(() -> handler.handle(query(escalated)))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        e -> assertThat(e.field()).isEqualTo("engine.exclusiveGroups[0].reasons[1]"));
        assertThatThrownBy(() -> handler.handle(query(repeated)))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        e -> assertThat(e.field()).isEqualTo("engine.exclusiveGroups[1].reasons[0]"));
        assertThatThrownBy(() -> handler.handle(query(increasing)))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        e -> assertThat(e.field()).isEqualTo("engine.standings.awards"));
    }

    @Test
    void aSweepKeepsTheStandingsOfTheRequest() {
        for (var seed = 1; seed <= 3; seed++) {
            add("" + seed, CaseState.SUCCEEDED, 5, EndReason.TIMELINE_STABILIZED);
        }
        var result = handler.handle(new RescoreRunUseCase.Query(
                RUN,
                placement(5),
                "v",
                "t",
                List.of("reasonPoints.CHAIN_COMPLETED"),
                RescoreRunUseCase.SeedSelection.ALL,
                null));

        assertThat(result.sensitivity()).hasSize(2);
        assertThat(result.sensitivity().getFirst().status()).isEqualTo(RescoringResult.Status.EVALUATED);
    }

    @Test
    void placementOfAPlayerCountWithNoJudgedCaseReportsZeroDiagnostics() {
        add("1", CaseState.SUCCEEDED, 3, EndReason.TIMELINE_STABILIZED);

        var placed = handler.handle(query(placement(5)));
        var total = handler.handle(query(engine(5)));

        assertThat(placed.playerCounts().getFirst().judgedCases()).isZero();
        assertThat(placed.playerCounts().getFirst().winnerChangedCases()).isZero();
        assertThat(placed.playerCounts().getFirst().sharedWinCases()).isZero();
        assertThat(placed.playerCounts().getFirst().fractionalWinCases()).isZero();
        assertThat(total.playerCounts().getFirst().winnerChangedCases()).isNull();
    }

    @Test
    void theBootstrapIntervalOfADifferenceFollowsTheSeedBlocksWherePlacementAndControlDisagree() {
        // Even seeds: the Weaver alone scores, so both formats give it the win. Odd seeds: four completions in the
        // last era give the Erasers the highest total (40 against 30) while the Weaver wins more eras for placement.
        for (var seed = 1; seed <= 8; seed++) {
            var id = UUID.randomUUID();
            var outcome = new CaseOutcome(EndReason.TIMELINE_STABILIZED, Set.of(0), List.of(0, 0, 0), 5, 0, 0);
            cases.add(new AnalyzedCase(id, "v", "t", "" + seed, 3, List.of(), TABLE, CaseState.SUCCEEDED, outcome));
            var events = new ArrayList<GameEvent>();
            for (var era = 1; era <= 5; era++) {
                events.add(new GameEvent.SpecialPlayed(0, era, SpecialAction.THREAD));
                events.add(new GameEvent.ScoreRecorded(0, era, "CHAIN_LINK_ADDED", 3));
            }
            if (seed % 2 == 1) {
                for (var completion = 0; completion < 4; completion++) {
                    events.add(new GameEvent.ScoreRecorded(1, 5, "CHAIN_COMPLETED", 10));
                }
            }
            games.put(id, new GameRecord(events, List.of(), List.of()));
        }
        var bootstrap = new RescoringCalculator.Bootstrap(11, 2000);

        var result = handler.handle(query(placement(5), RescoreRunUseCase.SeedSelection.ALL, bootstrap));
        var again = handler.handle(query(placement(5), RescoreRunUseCase.SeedSelection.ALL, bootstrap));

        var erasers = result.cells().stream()
                .filter(cell -> cell.faction() == Faction.ERASERS)
                .findFirst()
                .orElseThrow();
        assertThat(erasers.difference().value()).isNotZero();
        assertThat(erasers.difference().interval().lower())
                .isLessThan(erasers.difference().interval().upper());
        assertThat(result).isEqualTo(again);
        assertThat(result.playerCounts().getFirst().winnerChangedCases()).isPositive();
    }
}
