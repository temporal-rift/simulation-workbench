package io.github.temporalrift.workbench.analysis.infrastructure.adapter.in.scoring;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.lang.Nullable;

import io.github.temporalrift.workbench.analysis.application.port.in.EvaluateScoringModelUseCase;
import io.github.temporalrift.workbench.analysis.application.port.in.RescoreRunUseCase;
import io.github.temporalrift.workbench.analysis.domain.scoring.BetOutcome;
import io.github.temporalrift.workbench.analysis.domain.scoring.Escalation;
import io.github.temporalrift.workbench.analysis.domain.scoring.ExclusiveGroup;
import io.github.temporalrift.workbench.analysis.domain.scoring.ReasonPoints;
import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringCalculator;
import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringResult;
import io.github.temporalrift.workbench.analysis.domain.scoring.ScoringEngine;
import io.github.temporalrift.workbench.analysis.domain.scoring.ScoringModelResult;
import io.github.temporalrift.workbench.analysis.domain.scoring.SeatEraRates;
import io.github.temporalrift.workbench.analysis.domain.scoring.Standings;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ConfidenceInterval;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.Faction;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.RescoreRequest;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.Rescoring;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.RescoringControl;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.RescoringDifference;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.RescoringPlayerCount;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.RescoringSensitivity;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.RescoringSensitivityCell;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ScoringCell;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ScoringModelEvaluation;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ScoringModelRequest;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ScoringSensitivity;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.SeatEraRatesBetReasonsInner;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.SeatEraRatesOtherReasonsInner;

/** Maps the generated scoring-model request and response to and from the use case. */
final class ScoringModelApiMapper {

    private ScoringModelApiMapper() {}

    static ScoringEngine engine(
            io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ScoringEngine engine) {
        var points = engine.getReasonPoints().stream()
                .map(item -> new ReasonPoints(item.getScoreReason(), item.getPoints()))
                .toList();
        var escalations = engine.getEscalations() == null
                ? List.<Escalation>of()
                : engine.getEscalations().stream()
                        .map(ScoringModelApiMapper::escalation)
                        .toList();
        return new ScoringEngine(
                engine.getMaxEras(),
                points,
                escalations,
                standings(engine.getStandings()),
                groups(engine.getExclusiveGroups()),
                engine.getMinimumEraScore());
    }

    private static Standings standings(
            io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ScoringStandings
                    standings) {
        return standings == null
                ? Standings.TOTAL
                : new Standings(
                        Standings.Format.valueOf(standings.getFormat().getValue()), List.copyOf(standings.getAwards()));
    }

    private static List<ExclusiveGroup> groups(
            List<io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ExclusiveCreditGroup>
                    groups) {
        return groups == null
                ? List.of()
                : groups.stream()
                        .map(group -> new ExclusiveGroup(group.getName(), List.copyOf(group.getReasons())))
                        .toList();
    }

    /** The reasons arrive as an insertion-ordered set, so an item keeps the index the client submitted it at. */
    private static Escalation escalation(
            io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.Escalation escalation) {
        return new Escalation(
                escalation.getName(),
                List.copyOf(escalation.getScoreReasons()),
                escalation.getBase(),
                escalation.getIncrement(),
                escalation.getResetOn().stream()
                        .map(outcome -> BetOutcome.valueOf(outcome.getValue()))
                        .collect(Collectors.toSet()));
    }

    static RescoreRunUseCase.Query rescoreQuery(UUID runId, RescoreRequest request) {
        return new RescoreRunUseCase.Query(
                runId,
                engine(request.getEngine()),
                request.getVariantLabel(),
                request.getTableId(),
                request.getSweep() == null ? null : List.copyOf(request.getSweep()),
                RescoreRunUseCase.SeedSelection.valueOf(request.getSeeds().getValue()),
                request.getBlockBootstrap() == null
                        ? null
                        : new RescoringCalculator.Bootstrap(
                                request.getBlockBootstrap().getSeed(),
                                request.getBlockBootstrap().getResamples()));
    }

    static Rescoring rescoring(RescoringResult result) {
        var response = new Rescoring()
                .complete(result.complete())
                .cells(result.cells().stream()
                        .map(ScoringModelApiMapper::rescoringCell)
                        .toList())
                .playerCounts(result.playerCounts().stream()
                        .map(counts -> new RescoringPlayerCount()
                                .playerCount(counts.playerCount())
                                .judgedCases(counts.judgedCases())
                                .truncatedCases(counts.truncatedCases())
                                .meanEras(counts.meanEras() == null ? null : decimal(counts.meanEras()))
                                .winnerChangedCases(counts.winnerChangedCases())
                                .sharedWinCases(counts.sharedWinCases())
                                .fractionalWinCases(counts.fractionalWinCases()))
                        .toList());
        if (result.sensitivity() != null) {
            response.sensitivity(result.sensitivity().stream()
                    .map(item -> new RescoringSensitivity()
                            .parameter(item.parameter())
                            .direction(RescoringSensitivity.DirectionEnum.fromValue(item.direction()))
                            .status(RescoringSensitivity.StatusEnum.fromValue(
                                    item.status().name()))
                            .cells(item.cells().stream()
                                    .map(cell -> new RescoringSensitivityCell()
                                            .playerCount(cell.playerCount())
                                            .faction(faction(cell.faction()))
                                            .ratio(decimal(cell.ratio()))
                                            .delta(decimal(cell.delta())))
                                    .toList()))
                    .toList());
        }
        return response;
    }

    /** A cell that always carries its {@code interval} once block bootstrap is requested, even when it is null. */
    private static final class BootstrapCell extends ScoringCell {
        @Override
        @JsonInclude(JsonInclude.Include.ALWAYS)
        public @Nullable ConfidenceInterval getInterval() {
            return super.getInterval();
        }
    }

    /** The control's {@code interval} is required and nullable, so it is written even when null. */
    private static final class ControlWithInterval extends RescoringControl {
        @Override
        @JsonInclude(JsonInclude.Include.ALWAYS)
        public ConfidenceInterval getInterval() {
            return super.getInterval();
        }
    }

    /** The difference's {@code interval} is required and nullable, so it is written even when null. */
    private static final class DifferenceWithInterval extends RescoringDifference {
        @Override
        @JsonInclude(JsonInclude.Include.ALWAYS)
        public ConfidenceInterval getInterval() {
            return super.getInterval();
        }
    }

    private static ScoringCell rescoringCell(RescoringResult.Cell cell) {
        var response = cell.bootstrapped() ? new BootstrapCell() : new ScoringCell();
        response.playerCount(cell.playerCount())
                .faction(faction(cell.faction()))
                .ratio(decimal(cell.ratio()))
                .lower(decimal(cell.lower()))
                .upper(decimal(cell.upper()));
        if (cell.bootstrapped()) {
            response.interval(interval(cell.interval()));
        }
        if (cell.control() != null) {
            response.control(new ControlWithInterval()
                    .ratio(decimal(cell.control().ratio()))
                    .lower(decimal(cell.control().lower()))
                    .upper(decimal(cell.control().upper()))
                    .interval(interval(cell.control().interval())));
            response.difference(new DifferenceWithInterval()
                    .value(decimal(cell.difference().value()))
                    .interval(interval(cell.difference().interval())));
        }
        return response;
    }

    private static ConfidenceInterval interval(RescoringResult.Interval interval) {
        return interval == null
                ? null
                : new ConfidenceInterval()
                        .level(ConfidenceInterval.LevelEnum.NUMBER_0_DOT_95)
                        .lower(decimal(interval.lower()))
                        .upper(decimal(interval.upper()))
                        .method(ConfidenceInterval.MethodEnum.BLOCK_BOOTSTRAP);
    }

    static EvaluateScoringModelUseCase.Query query(ScoringModelRequest request) {
        var factions = request.getFactions().stream()
                .map(ScoringModelApiMapper::faction)
                .sorted(Comparator.naturalOrder())
                .toList();
        var rates =
                request.getRates().stream().map(ScoringModelApiMapper::rates).toList();
        var sweep = request.getSweep() == null
                ? List.<EvaluateScoringModelUseCase.SweepParameter>of()
                : request.getSweep().stream()
                        .map(item -> new EvaluateScoringModelUseCase.SweepParameter(
                                item.getParameter(), item.getStep().doubleValue()))
                        .toList();
        return new EvaluateScoringModelUseCase.Query(
                engine(request.getEngine()),
                factions,
                request.getPlayerCounts().stream().sorted().toList(),
                rates,
                request.getGamesPerPlayerCount(),
                request.getSeed(),
                sweep);
    }

    private static SeatEraRates rates(
            io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.SeatEraRates item) {
        var betReasons = item.getBetReasons().stream()
                .map(ScoringModelApiMapper::betReason)
                .toList();
        var others = item.getOtherReasons() == null
                ? List.<SeatEraRates.OtherReason>of()
                : item.getOtherReasons().stream()
                        .map(ScoringModelApiMapper::otherReason)
                        .toList();
        return new SeatEraRates(
                item.getPlayerCount(),
                faction(item.getFaction()),
                betReasons,
                item.getVoidedRate().doubleValue(),
                others);
    }

    private static SeatEraRates.BetReasonRate betReason(SeatEraRatesBetReasonsInner item) {
        return new SeatEraRates.BetReasonRate(
                item.getScoreReason(), item.getRate().doubleValue());
    }

    private static SeatEraRates.OtherReason otherReason(SeatEraRatesOtherReasonsInner item) {
        return new SeatEraRates.OtherReason(
                item.getScoreReason(), item.getPerEra().doubleValue());
    }

    static ScoringModelEvaluation evaluation(ScoringModelResult result) {
        return new ScoringModelEvaluation()
                .cells(result.evaluation().cells().stream()
                        .map(ScoringModelApiMapper::cell)
                        .toList())
                .sensitivity(result.sensitivity().stream()
                        .map(item -> new ScoringSensitivity()
                                .parameter(item.parameter())
                                .delta(decimal(item.delta()))
                                .playerCount(item.playerCount())
                                .faction(faction(item.faction()))
                                .ratioChange(decimal(item.ratioChange())))
                        .toList());
    }

    private static ScoringCell cell(
            io.github.temporalrift.workbench.analysis.domain.scoring.ScoringEvaluation.Cell cell) {
        return new ScoringCell()
                .playerCount(cell.playerCount())
                .faction(faction(cell.faction()))
                .ratio(decimal(cell.ratio()))
                .lower(decimal(cell.lower()))
                .upper(decimal(cell.upper()));
    }

    private static io.github.temporalrift.workbench.shared.game.Faction faction(Faction faction) {
        return io.github.temporalrift.workbench.shared.game.Faction.valueOf(faction.getValue());
    }

    private static Faction faction(io.github.temporalrift.workbench.shared.game.Faction faction) {
        return Faction.fromValue(faction.name());
    }

    private static BigDecimal decimal(double value) {
        return BigDecimal.valueOf(value);
    }
}
