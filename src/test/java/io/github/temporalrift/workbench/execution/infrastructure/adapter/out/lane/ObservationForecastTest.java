package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ConfirmedConnection;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Faction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ForesightMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ForesightPreviewEvent;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ForesightPreviewOutcome;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.OutcomeTarget;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponseMyForesightPreview;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialAction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialActionAvailability;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.WeaverConnection;
import io.github.temporalrift.workbench.execution.infrastructure.serialization.ObservationJson;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;

class ObservationForecastTest {
    @Test
    void filtersRemovedBranchesAndRetainsOpeningMatchesOnReplay() {
        var state = ProjectionStates.actionRound(1, 1, List.of());
        var outcomes = state.getActiveEvents().getFirst().getOutcomes();
        outcomes.getFirst().setOpeningEligible(false);
        outcomes.getLast().setOpeningWeight(71);
        var link = new ConfirmedConnection(ProjectionStates.GAME, ProjectionStates.OUTCOME_HIGH, 1);
        state.setWeaverConnection(new WeaverConnection(
                        ProjectionStates.GAME,
                        1,
                        ProjectionStates.ME,
                        List.of(link),
                        List.of(link),
                        Set.of(),
                        Set.of(ProjectionStates.EVENT))
                .pendingLink(new OutcomeTarget(ProjectionStates.EVENT, ProjectionStates.OUTCOME_HIGH)));
        var view = ObservationMapper.owed(1, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        var event = view.events().getFirst();
        assertThat(event.openingMatch()).isTrue();
        assertThat(event.outcomes())
                .singleElement()
                .satisfies(o -> assertThat(o.printedWeight()).isEqualTo(71));
        assertThat(view.board().chain().confirmedLinks()).isOne();
        assertThat(ObservationJson.parse(ObservationJson.of(view))).isEqualTo(view);
    }

    @Test
    void privatePreviewKeepsTheIndexOfTheStrongestReservation() {
        var state = ProjectionStates.actionRound(1, 2, List.of());
        state.setMyFaction(Faction.PROPHETS);
        state.setMySpecialActions(List.of(SpecialAction.FORESIGHT));
        state.setMySpecialAvailability(List.of(new SpecialActionAvailability(SpecialAction.FORESIGHT, true)
                .foresightModes(Set.of(ForesightMode.RESERVE))));
        state.setMyWriting(new OutcomeTarget(ProjectionStates.EVENT, ProjectionStates.OUTCOME_HIGH));
        var preview = new ForesightPreviewEvent(
                ProjectionStates.EVENT,
                "Storm",
                List.of(
                        new ForesightPreviewOutcome(ProjectionStates.OUTCOME_LOW, "calm", 40),
                        new ForesightPreviewOutcome(ProjectionStates.OUTCOME_HIGH, "storm", 60)));
        state.setMyForesightPreview(new PlayerGameStateResponseMyForesightPreview(2, List.of(preview)));
        var view = ObservationMapper.owed(1, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        var round = (DecisionWindow.ActionRound) view.window();
        var ability = round.specials().getFirst();
        assertThat(ability.unavailable()).isFalse();
        assertThat(ability.forecast().outcomeIndex()).isOne();
        assertThat(ObservationJson.parse(ObservationJson.of(view))).isEqualTo(view);
    }
}
