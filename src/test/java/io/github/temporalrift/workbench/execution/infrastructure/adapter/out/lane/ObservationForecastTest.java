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
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponseMyForesightPreview;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialAction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialActionAvailability;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.WeaverConnection;
import io.github.temporalrift.workbench.execution.infrastructure.serialization.ObservationJson;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;

class ObservationForecastTest {
    private static PlayerGameStateResponse simultaneousOffers() {
        var state = ProjectionStates.actionRound(1, 2, List.of());
        state.setMyFaction(Faction.PROPHETS);
        state.setMySpecialActions(List.of(SpecialAction.FORESIGHT));
        state.setMySpecialAvailability(List.of(new SpecialActionAvailability(SpecialAction.FORESIGHT, true)
                .foresightModes(Set.of(ForesightMode.RESERVE, ForesightMode.WRITE))));
        var preview = new ForesightPreviewEvent(
                ProjectionStates.EVENT,
                "Storm",
                List.of(
                        new ForesightPreviewOutcome(ProjectionStates.OUTCOME_LOW, "calm", 40),
                        new ForesightPreviewOutcome(ProjectionStates.OUTCOME_HIGH, "storm", 60)));
        state.setMyForesightPreview(new PlayerGameStateResponseMyForesightPreview(2, List.of(preview)));
        return state;
    }

    private static DecisionWindow.ActionRound round(PlayerGameStateResponse state) {
        var view = ObservationMapper.owed(1, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        return (DecisionWindow.ActionRound)
                ObservationJson.parse(ObservationJson.of(view)).window();
    }

    @Test
    void openingPreviewDoesNotOfferAnotherWriteAfterWriting() {
        var state = ProjectionStates.actionRound(1, 1, List.of());
        state.setMyFaction(Faction.PROPHETS);
        state.setMySpecialActions(List.of(SpecialAction.FORESIGHT));
        state.setMySpecialAvailability(List.of(new SpecialActionAvailability(SpecialAction.FORESIGHT, true)
                .foresightModes(
                        Set.of(ForesightMode.PREVIEW_ONLY, ForesightMode.WRITE_AND_PREVIEW, ForesightMode.WRITE))));
        var opening = round(state).specials().getFirst().forecast();
        assertThat(opening.preview()).isTrue();
        assertThat(opening.write()).isTrue();
        assertThat(opening.previewOnly()).isTrue();
        assertThat(opening.reservations()).isEmpty();

        state.setMyWriting(new OutcomeTarget(ProjectionStates.EVENT, ProjectionStates.OUTCOME_HIGH));
        var written = round(state).specials().getFirst().forecast();
        assertThat(written.previewOnly()).isTrue();
        assertThat(written.preview()).isFalse();
        assertThat(written.write()).isFalse();
    }

    @Test
    void preservesWriteAlongsideReserveAndRejectsAbsentOrUnauthorizedPreviews() {
        var state = simultaneousOffers();
        var forecast = round(state).specials().getFirst().forecast();
        assertThat(forecast.write()).isTrue();
        assertThat(forecast.reservations()).hasSize(2);
        state.setMyForesightPreview(null);
        var writing = round(state).specials().getFirst();
        assertThat(writing.forecast()).isNull();
        assertThat(writing.unavailable()).isFalse();
        state = simultaneousOffers();
        state.getMyForesightPreview().setNextEraNumber(3);
        assertThat(round(state).specials().getFirst().forecast()).isNull();
        state = simultaneousOffers();
        state.setMyFaction(Faction.ERASERS);
        assertThat(round(state).specials()).allMatch(special -> special.forecast() == null);
    }

    @Test
    void retainedSingleTargetReplaysWithoutInferringUnrecordedOptions() {
        var view = ObservationMapper.owed(1, ProjectionStates.ME, simultaneousOffers())
                .orElseThrow()
                .observation();
        var json = ObservationJson.of(view);
        int start = json.indexOf("\"forecast\":") + "\"forecast\":".length();
        int end = json.indexOf("}", json.indexOf("]", start)) + 1;
        var stored = json.substring(0, start)
                + "{\"preview\":false,\"catalogEventId\":\"" + ProjectionStates.EVENT
                + "\",\"outcomeIndex\":1}" + json.substring(end);
        var restored =
                (DecisionWindow.ActionRound) ObservationJson.parse(stored).window();
        assertThat(restored.specials().getFirst().forecast().singleTargetRecording())
                .isTrue();
        assertThat(restored.specials().getFirst().forecast().reservations())
                .containsExactly(new ReservationOption(ProjectionStates.EVENT, 1, null));
    }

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
    void privatePreviewRetainsAllOptionsInCatalogOrder() {
        var state = simultaneousOffers();
        state.setMySpecialAvailability(List.of(new SpecialActionAvailability(SpecialAction.FORESIGHT, true)
                .foresightModes(Set.of(ForesightMode.RESERVE))));
        state.setMyWriting(new OutcomeTarget(ProjectionStates.EVENT, ProjectionStates.OUTCOME_HIGH));
        var view = ObservationMapper.owed(1, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        var round = (DecisionWindow.ActionRound) view.window();
        var ability = round.specials().getFirst();
        assertThat(ability.unavailable()).isFalse();
        assertThat(ability.forecast().reservations())
                .containsExactly(
                        new ReservationOption(ProjectionStates.EVENT, 0, 40),
                        new ReservationOption(ProjectionStates.EVENT, 1, 60));
        assertThat(ability.forecast().write()).isFalse();
        assertThat(ObservationJson.parse(ObservationJson.of(view))).isEqualTo(view);
    }
}
