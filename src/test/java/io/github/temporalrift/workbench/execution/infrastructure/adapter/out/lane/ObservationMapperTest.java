package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ActiveEvent;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ActivistDeclarationMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ActorRoundPlanDeclaration;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.CardGrade;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.CardType;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ChainState;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.EligibleResolutionCard;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.EventOutcome;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ForesightMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.OutcomeTarget;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Phase;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PhaseContext;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.RevealedIntel;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.RevealedProbabilityOutcome;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialAction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialActionAvailability;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialActionUnavailableReason;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SpecialBudget;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SubmissionWindow;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateGenerator;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.shared.execution.FailureCode;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.window.WindowKind;
import io.github.temporalrift.workbench.shared.window.WindowRef;

class ObservationMapperTest {

    @Test
    void weavingCannotReuseAConfirmedEvent() {
        var state = ProjectionStates.actionRound(1, 2, List.of());
        state.setMySpecialActions(List.of(SpecialAction.THREAD, SpecialAction.REWEAVE));
        var chain = new ChainState(ChainState.StatusEnum.ACTIVE, 1);
        chain.setConfirmedEventIds(Set.of(ProjectionStates.EVENT));
        state.setChain(chain);
        var observed = ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        assertThat(CandidateGenerator.generate(observed)).containsExactly(new Candidate.Pass());
    }

    @Test
    void fulfillmentCanOnlyRankTheActorsActiveWriting() {
        var state = ProjectionStates.actionRound(1, 2, List.of());
        state.setMySpecialActions(List.of(SpecialAction.FULFILLMENT));
        var noWriting = ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        assertThat(CandidateGenerator.generate(noWriting)).containsExactly(new Candidate.Pass());
        state.setMyWriting(new OutcomeTarget(ProjectionStates.EVENT, ProjectionStates.OUTCOME_HIGH));
        var written = ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        assertThat(CandidateGenerator.generate(written))
                .filteredOn(Candidate.PlaySpecial.class::isInstance)
                .singleElement()
                .satisfies(choice -> assertThat(((Candidate.PlaySpecial) choice).target())
                        .isEqualTo(new Target.EventOutcome(ProjectionStates.EVENT, ProjectionStates.OUTCOME_HIGH)));
    }

    private static final int SEAT = 1;

    @Test
    void doesNotWriteWhenOnlyPreviewIsAvailableOrTheDeclarationOwnsTheSlot() {
        var state = ProjectionStates.actionRound(1, 1, List.of());
        state.setMySpecialActions(List.of(SpecialAction.FORESIGHT));
        var foresight = new SpecialActionAvailability(SpecialAction.FORESIGHT, true);
        foresight.setForesightModes(Set.of(ForesightMode.PREVIEW_ONLY));
        state.setMySpecialAvailability(List.of(foresight));
        assertThat(action(state).specials()).singleElement().matches(s -> s.unavailable());
        foresight.setForesightModes(Set.of(ForesightMode.WRITE));
        assertThat(action(state).specials()).singleElement().matches(s -> !s.unavailable());
        state.getMyRoundPlan().setDeclaration(new ActorRoundPlanDeclaration());
        assertThat(action(state).specials()).isEmpty();
    }

    private static DecisionWindow.ActionRound action(PlayerGameStateResponse state) {
        return (DecisionWindow.ActionRound) ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .window();
    }

    @Test
    void refusesRepeatedCardIdentities() {
        var state = ProjectionStates.handSelection(2);
        var cards = state.getPendingHandSelection().getCards();
        cards.set(1, cards.getFirst());
        assertThatThrownBy(() -> ObservationMapper.owed(SEAT, ProjectionStates.ME, state))
                .isInstanceOf(AttemptFailedException.class);
    }

    @ParameterizedTest
    @CsvSource({"5,4,5", "7,5,21", "8,5,56", "9,6,84"})
    void enumeratesTheIssuedSelection(int offered, int keep, int choices) {
        var state = ProjectionStates.handSelection(2, offered, keep);
        var observation = ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation();
        assertThat(CandidateGenerator.generate(observation)).hasSize(choices);
    }

    @ParameterizedTest
    @CsvSource({"5,6", "7,3", "7,7", "4,4", "10,6"})
    void rejectsImpossibleOffers(int offered, int keep) {
        var state = ProjectionStates.handSelection(2, offered, keep);
        assertThatThrownBy(() -> ObservationMapper.owed(SEAT, ProjectionStates.ME, state))
                .isInstanceOf(AttemptFailedException.class);
    }

    @Test
    void pendingHandSelectionBecomesTheSevenToFiveWindow() {
        var owed = ObservationMapper.owed(SEAT, ProjectionStates.ME, ProjectionStates.handSelection(2))
                .orElseThrow();

        assertThat(owed.era()).isEqualTo(2);
        var observation = owed.observation();
        assertThat(observation.seatIndex()).isEqualTo(SEAT);
        assertThat(observation.faction()).isEqualTo(Faction.ERASERS);
        assertThat(observation.window().ref()).isEqualTo(WindowRef.of(WindowKind.HAND_SELECTION, 2));
        var window = (DecisionWindow.HandSelection) observation.window();
        assertThat(window.deal()).hasSize(7);
        assertThat(window.keepCount()).isEqualTo(5);
        assertThat(window.deal().get(0).category().name()).isEqualTo("PROBABILITY_SHIFTER");
        assertThat(window.deal().get(3).category().name()).isEqualTo("INFORMATION");
        assertThat(window.deal().get(4).category().name()).isEqualTo("DISRUPTION");
        assertThat(observation.otherPlayerIds())
                .containsExactlyInAnyOrder(ProjectionStates.OTHER_A, ProjectionStates.OTHER_B);
        assertThat(observation.events()).singleElement().satisfies(event -> {
            assertThat(event.eventId()).isEqualTo(ProjectionStates.EVENT);
            assertThat(event.outcomes()).extracting(OutcomeView::printedWeight).containsExactly(40, 60);
            assertThat(event.outcomes())
                    .allSatisfy(outcome -> assertThat(outcome.scannedWeight()).isNull());
        });
    }

    @Test
    void anAlreadyAcceptedHandSelectionOwesNothing() {
        var state = ProjectionStates.handSelection(1);
        state.getMySubmissions().add(ProjectionStates.accepted(SubmissionWindow.HAND_SELECTION, 1));

        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();
    }

    @Test
    void theDeclarationWindowIsOwedOnlyToAnEligibleSeatThatHasNotDecided() {
        var state = ProjectionStates.base(Phase.ERA_START, 1);
        state.setPhaseContext(new PhaseContext(true, false));
        state.setMyEligibleDeclarationModes(Set.of(ActivistDeclarationMode.RALLY, ActivistDeclarationMode.MOMENTUM));

        var owed = ObservationMapper.owed(SEAT, ProjectionStates.ME, state).orElseThrow();
        var window = (DecisionWindow.Declaration) owed.observation().window();
        assertThat(window.eligibleModes()).extracting(Enum::name).containsExactly("RALLY", "MOMENTUM");

        state.setMyEligibleDeclarationModes(Set.of());
        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();

        state.setMyEligibleDeclarationModes(Set.of(ActivistDeclarationMode.RALLY));
        state.getMySubmissions().add(ProjectionStates.accepted(SubmissionWindow.DECLARATION, 1));
        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();
    }

    @Test
    void aGradeThreeScanNamesEveryEventOfAFiveEventEra() {
        var state = ProjectionStates.actionRound(
                1, 1, List.of(ProjectionStates.card(1, CardType.SCAN, CardGrade.III, true)));
        for (var n = 1; n < 5; n++) {
            state.getActiveEvents()
                    .add(new ActiveEvent(
                            ProjectionStates.id(0xE0 + n),
                            "Event " + n,
                            ActiveEvent.CarryOverStateEnum.FRESH,
                            List.of(
                                    new EventOutcome(ProjectionStates.id(0xB00 + n), "calm", 40),
                                    new EventOutcome(ProjectionStates.id(0xC00 + n), "storm", 60))));
        }

        var owed = ObservationMapper.owed(SEAT, ProjectionStates.ME, state).orElseThrow();

        var window = (DecisionWindow.ActionRound) owed.observation().window();
        assertThat(window.cards()).singleElement().satisfies(card -> {
            assertThat(card.shape()).isEqualTo(TargetShape.EVENT_LIST);
            assertThat(card.targetCount()).isEqualTo(5);
        });
    }

    @Test
    void actionRoundOffersOnlyPlayableCardsWithTheShapeEachTypeRequires() {
        var hand = List.of(
                ProjectionStates.card(1, CardType.PUSH, CardGrade.II, true),
                ProjectionStates.card(2, CardType.SWING, CardGrade.I, true),
                ProjectionStates.card(3, CardType.SCAN, CardGrade.III, true),
                ProjectionStates.card(4, CardType.NULLIFY, CardGrade.II, true),
                ProjectionStates.card(5, CardType.DECOY, CardGrade.II, true),
                ProjectionStates.card(6, CardType.JAM, CardGrade.II, true),
                ProjectionStates.card(7, CardType.TRACE, CardGrade.I, false));
        var state = ProjectionStates.actionRound(1, 2, hand);

        var owed = ObservationMapper.owed(SEAT, ProjectionStates.ME, state).orElseThrow();

        assertThat(owed.round()).isEqualTo(2);
        var window = (DecisionWindow.ActionRound) owed.observation().window();
        assertThat(window.ref()).isEqualTo(WindowRef.actionRound(1, 2));
        assertThat(window.cards())
                .extracting(card -> card.card().type().name() + ":" + card.shape() + ":" + card.targetCount())
                .containsExactly(
                        "PUSH:EVENT_OUTCOME:1",
                        "SWING:OUTCOME_PAIR:1",
                        // A grade III Scan names every active event of the era: one in this fixture.
                        "SCAN:EVENT_LIST:1",
                        "NULLIFY:PLAYER_LIST:2",
                        "DECOY:DISGUISE:1",
                        "JAM:PLAYER:1");
        assertThat(window.hand())
                .extracting(card -> card.card().type().name() + ":" + card.playable())
                .containsExactly(
                        "PUSH:true",
                        "SWING:true",
                        "SCAN:true",
                        "NULLIFY:true",
                        "DECOY:true",
                        "JAM:true",
                        "TRACE:false");
    }

    @Test
    void specialsExcludeDeclarationOnlyExhaustedAndJammedOnes() {
        var state = ProjectionStates.actionRound(1, 1, List.of());
        state.setMySpecialActions(
                List.of(SpecialAction.RALLY, SpecialAction.EXPOSE, SpecialAction.MOMENTUM, SpecialAction.ANNIHILATE));
        state.setMySpecialBudgets(List.of(new SpecialBudget(SpecialAction.ANNIHILATE, 0, 2)));

        var window = (DecisionWindow.ActionRound) ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .window();
        assertThat(window.specials())
                .extracting(special -> special.action().name() + ":" + special.shape())
                .containsExactly("EXPOSE:PLAYER");

        state.setMyJammedUntilRound(1);
        var jammed = (DecisionWindow.ActionRound) ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .window();
        assertThat(jammed.specials()).isEmpty();
    }

    @Test
    void anUnavailableSpecialStaysListedWithTheReasonTheTableReports() {
        var state = ProjectionStates.actionRound(1, 1, List.of());
        state.setMySpecialActions(List.of(SpecialAction.ANNIHILATE, SpecialAction.CORRUPT, SpecialAction.CASCADE));
        var annihilate = new SpecialActionAvailability(SpecialAction.ANNIHILATE, false);
        annihilate.setUnavailableReason(SpecialActionUnavailableReason.NOT_ELIGIBLE_THIS_ROUND);
        state.setMySpecialAvailability(List.of(annihilate, new SpecialActionAvailability(SpecialAction.CORRUPT, true)));

        var window = (DecisionWindow.ActionRound) ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .window();

        assertThat(window.specials())
                .extracting(special -> special.action().name() + ":" + special.unavailableReason())
                .containsExactly("ANNIHILATE:NOT_ELIGIBLE_THIS_ROUND", "CORRUPT:null", "CASCADE:null");
    }

    @Test
    void anActorNeedsAnUnlockedPrivatePlanAndCanOnlyChooseAvailableSlots() {
        var state =
                ProjectionStates.actionRound(1, 2, List.of(ProjectionStates.card(1, CardType.PUSH, CardGrade.I, true)));
        state.setMySpecialActions(List.of(SpecialAction.SEAL));
        var receipt = state.getMyRoundPlan();
        receipt.setSpecialAvailable(false);
        var window = (DecisionWindow.ActionRound) ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .window();
        assertThat(window.cards()).hasSize(1);
        assertThat(window.specials()).isEmpty();
        receipt.setCardAvailable(false);
        receipt.setSpecialAvailable(true);
        var specialOnly = (DecisionWindow.ActionRound) ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .window();
        assertThat(specialOnly.cards()).isEmpty();
        assertThat(specialOnly.specials()).hasSize(1);
        receipt.setPlanId(ProjectionStates.GAME);
        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();
        state.setMyRoundPlan(null);
        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();
    }

    @Test
    void aSeatThatAlreadySubmittedTheRoundOrIsNotPendingOwesNothing() {
        var state = ProjectionStates.actionRound(1, 1, List.of());
        state.setReadyPlayerIds(null);
        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();
        state.setReadyPlayerIds(Set.of(ProjectionStates.ME));

        assertThat(ObservationMapper.owed(SEAT, ProjectionStates.ME, state)).isEmpty();
    }

    @Test
    void paradoxResolutionOffersTheDealtCardsAgainstOnlyTheAffectedEvents() {
        var state = ProjectionStates.base(Phase.PARADOX_RESOLUTION, 3);
        state.getActiveEvents()
                .add(new ActiveEvent(
                        ProjectionStates.id(0xE1),
                        "Other",
                        ActiveEvent.CarryOverStateEnum.FRESH,
                        List.of(new EventOutcome(ProjectionStates.id(0xF1), "x", 100))));
        var context = new PhaseContext(false, true);
        context.setAffectedEventIds(List.of(ProjectionStates.EVENT));
        state.setPhaseContext(context);
        state.setMyEligibleResolutionCards(List.of(
                new EligibleResolutionCard(ProjectionStates.id(9), CardType.STABILIZE, CardGrade.II),
                new EligibleResolutionCard(ProjectionStates.id(10), CardType.DETONATE, CardGrade.II)));

        var owed = ObservationMapper.owed(SEAT, ProjectionStates.ME, state).orElseThrow();

        var window = (DecisionWindow.ParadoxResolution) owed.observation().window();
        assertThat(window.ref()).isEqualTo(WindowRef.of(WindowKind.PARADOX_RESOLUTION, 3));
        assertThat(window.offer()).hasSize(2);
        assertThat(owed.observation().events())
                .singleElement()
                .satisfies(event -> assertThat(event.eventId()).isEqualTo(ProjectionStates.EVENT));
    }

    @Test
    void onlyTheCallersOwnProbabilityIntelBecomesAScannedWeight() {
        var state = ProjectionStates.handSelection(1);
        var older = new RevealedIntel(RevealedIntel.KindEnum.PROBABILITY, 1, ProjectionStates.EVENT);
        older.setOutcomes(List.of(
                new RevealedProbabilityOutcome(ProjectionStates.OUTCOME_LOW, 35, false, false),
                new RevealedProbabilityOutcome(ProjectionStates.OUTCOME_HIGH, 65, false, false)));
        var newer = new RevealedIntel(RevealedIntel.KindEnum.PROBABILITY, 2, ProjectionStates.EVENT);
        newer.setOutcomes(List.of(new RevealedProbabilityOutcome(ProjectionStates.OUTCOME_LOW, 30, false, false)));
        var influence = new RevealedIntel(RevealedIntel.KindEnum.INFLUENCE, 3, ProjectionStates.EVENT);
        state.setMyRevealedIntel(new ArrayList<>(List.of(older, newer, influence)));

        var event = ObservationMapper.owed(SEAT, ProjectionStates.ME, state)
                .orElseThrow()
                .observation()
                .events()
                .getFirst();

        assertThat(event.outcomes().get(0).scannedWeight()).isEqualTo(30);
        assertThat(event.outcomes().get(0).knownWeight()).isEqualTo(30);
        assertThat(event.outcomes().get(1).scannedWeight()).isEqualTo(65);
    }

    @Test
    void aGameWithoutAnAssignedFactionIsConfigurationDrift() {
        var state = ProjectionStates.handSelection(1);
        state.setMyFaction(null);

        assertThatThrownBy(() -> ObservationMapper.owed(SEAT, ProjectionStates.ME, state))
                .isInstanceOfSatisfying(
                        AttemptFailedException.class,
                        e -> assertThat(e.failure().code()).isEqualTo(FailureCode.CONFIGURATION_DRIFT));
    }

    @Test
    void anEndedGameIsObservedAsTerminalReadiness() {
        var state = ProjectionStates.base(Phase.GAME_ENDED, 5);

        var observation = ObservationMapper.terminal(SEAT, ProjectionStates.ME, state);

        assertThat(observation.window()).isEqualTo(new DecisionWindow.TerminalReadiness(5));
    }
}
