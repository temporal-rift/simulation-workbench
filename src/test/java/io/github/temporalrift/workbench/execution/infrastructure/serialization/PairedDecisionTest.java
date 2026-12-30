package io.github.temporalrift.workbench.execution.infrastructure.serialization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.baseline.BaselinePolicies;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.shared.game.Faction;

class PairedDecisionTest {
    private static final Pattern ID = Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");

    @ParameterizedTest
    @EnumSource(Faction.class)
    void reversingIdentifierOrderPreservesChoicesAndRetries(Faction faction) {
        compare(PolicyFixtures.handSelection(faction));
        compare(PolicyFixtures.actionRound(faction));
        if (faction == Faction.ACTIVISTS) {
            compare(PolicyFixtures.declaration(faction));
        }
    }

    private static void compare(EntitledObservation original) {
        var renamed = ObservationJson.parse(rename(ObservationJson.of(original)));
        for (var bundle : BaselinePolicies.all()) {
            var policy = bundle.policy();
            var first = choose(policy, original, Set.of());
            var second = choose(policy, renamed, Set.of());
            assertThat(second.toString()).as(bundle.id()).isEqualTo(rename(first.toString()));
            if (first.decision() instanceof PolicyDecision.Chosen(var left)
                    && second.decision() instanceof PolicyDecision.Chosen(var right)) {
                var retry = choose(policy, original, Set.of(left));
                var pairedRetry = choose(policy, renamed, Set.of(right));
                assertThat(retry.decision()).isNotEqualTo(first.decision());
                assertThat(pairedRetry.toString()).as(bundle.id()).isEqualTo(rename(retry.toString()));
            }
        }
    }

    private record Choice(PolicyDecision decision, int nextDraw) {}

    private static Choice choose(BotPolicy policy, EntitledObservation view, Set<Candidate> excluded) {
        var entropy = PolicyEntropy.derive(93, view.seatIndex(), view.window().ref(), excluded.size());
        return new Choice(policy.decide(view, excluded, entropy), entropy.nextIndex(Integer.MAX_VALUE));
    }

    private static String rename(String text) {
        return ID.matcher(text).replaceAll(match -> {
            var id = UUID.fromString(match.group());
            return new UUID(~id.getMostSignificantBits(), ~id.getLeastSignificantBits()).toString();
        });
    }
}
