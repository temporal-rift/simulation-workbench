package io.github.temporalrift.workbench.analysis.infrastructure.adapter.out.persistence;

import java.time.Clock;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import io.github.temporalrift.workbench.analysis.domain.fact.CaseFacts;
import io.github.temporalrift.workbench.analysis.domain.fact.GameFacts;
import io.github.temporalrift.workbench.analysis.domain.fact.SeatFacts;
import io.github.temporalrift.workbench.analysis.domain.game.CardKey;
import io.github.temporalrift.workbench.analysis.domain.game.WinPath;
import io.github.temporalrift.workbench.analysis.domain.port.out.CaseFactsRepository;
import io.github.temporalrift.workbench.shared.game.CardGrade;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.out.persistence.InsertOnce;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.out.persistence.StoredJson;

/** Case facts, one JSON document per case and analysis version. */
@Component
public class CaseFactsRepositoryAdapter implements CaseFactsRepository {

    private static final String CARD_SEPARATOR = "/";

    private final AnalysisCaseFactJpaRepository stored;
    private final InsertOnce insertOnce;
    private final StoredJson storedJson;
    private final Clock clock;

    CaseFactsRepositoryAdapter(
            AnalysisCaseFactJpaRepository stored, InsertOnce insertOnce, StoredJson json, Clock clock) {
        this.stored = stored;
        this.insertOnce = insertOnce;
        this.storedJson = json;
        this.clock = clock;
    }

    @Override
    public Map<UUID, CaseFacts> find(Collection<UUID> caseIds, String analysisVersion) {
        if (caseIds.isEmpty()) {
            return Map.of();
        }
        var found = new HashMap<UUID, CaseFacts>();
        stored.findAllByCaseIdInAndAnalysisVersion(caseIds, analysisVersion).forEach(row -> {
            var facts = read(row.facts());
            found.put(facts.caseId(), facts);
        });
        return found;
    }

    @Override
    public void saveAll(Collection<CaseFacts> facts, String analysisVersion) {
        var existing = stored
                .findAllById(facts.stream()
                        .map(caseFacts -> new AnalysisCaseFactJpaEntity.Key(caseFacts.caseId(), analysisVersion))
                        .toList())
                .stream()
                .map(row -> row.getId().caseId())
                .collect(Collectors.toSet());
        var rows = facts.stream()
                .filter(caseFacts -> !existing.contains(caseFacts.caseId()))
                .map(caseFacts -> new AnalysisCaseFactJpaEntity(
                        caseFacts.caseId(), analysisVersion, write(caseFacts), clock.instant()))
                .toList();
        if (!rows.isEmpty() && !insertOnce.insert(() -> stored.saveAllAndFlush(rows))) {
            var missing =
                    rows.stream().filter(row -> !stored.existsById(row.getId())).toList();
            if (!missing.isEmpty()) {
                insertOnce.insert(() -> stored.saveAllAndFlush(missing));
            }
        }
    }

    private String write(CaseFacts facts) {
        return storedJson.write(new CaseDocument(
                facts.caseId(),
                facts.game(),
                facts.seats().stream().map(SeatDocument::of).toList()));
    }

    private CaseFacts read(String json) {
        var document = storedJson.read(json, CaseDocument.class);
        return new CaseFacts(
                document.caseId(),
                document.game(),
                document.seats().stream().map(SeatDocument::facts).toList());
    }

    record CaseDocument(UUID caseId, GameFacts game, List<SeatDocument> seats) {}

    /** Seat facts with card counts keyed by text, since a JSON object key must be a string. */
    record SeatDocument(
            int seat,
            Faction faction,
            boolean won,
            boolean sharedWin,
            int score,
            Map<String, Integer> cardsOffered,
            Map<String, Integer> cardsKept,
            Map<String, Integer> cardsPlayed,
            Map<String, Integer> reactiveCardsOffered,
            Map<String, Integer> reactiveCardsPlayed,
            Map<String, Integer> knownCardRounds,
            Map<String, Integer> playableCardRounds,
            Map<String, Integer> unknownCardRounds,
            Map<SpecialAction, Integer> specialAttempts,
            Map<SpecialAction, Integer> specialSubmissionRejections,
            Map<SpecialAction, Integer> specialAccepts,
            Map<SpecialAction, Integer> specialResolutionRejections,
            int declarationOffers,
            Map<SpecialAction, Integer> declarations,
            Map<String, Integer> scoreByReason,
            WinPath winPath,
            int winEra,
            int betWins,
            int betMisses,
            int betsPlaced,
            int betsScored,
            int betsWon,
            Set<WinPath> winConditions,
            Map<String, Integer> reasonOccurrences,
            int betsVoided,
            Map<String, Integer> suppressedReasons) {

        static SeatDocument of(SeatFacts facts) {
            return new SeatDocument(
                    facts.seat(),
                    facts.faction(),
                    facts.won(),
                    facts.sharedWin(),
                    facts.score(),
                    text(facts.cardsOffered()),
                    text(facts.cardsKept()),
                    text(facts.cardsPlayed()),
                    text(facts.reactiveCardsOffered()),
                    text(facts.reactiveCardsPlayed()),
                    text(facts.knownCardRounds()),
                    text(facts.playableCardRounds()),
                    text(facts.unknownCardRounds()),
                    facts.specialAttempts(),
                    facts.specialSubmissionRejections(),
                    facts.specialAccepts(),
                    facts.specialResolutionRejections(),
                    facts.declarationOffers(),
                    facts.declarations(),
                    facts.scoreByReason(),
                    facts.winPath(),
                    facts.winEra(),
                    facts.betWins(),
                    facts.betMisses(),
                    facts.betsPlaced(),
                    facts.betsScored(),
                    facts.betsWon(),
                    facts.winConditions(),
                    facts.reasonOccurrences(),
                    facts.betsVoided(),
                    facts.suppressedReasons());
        }

        SeatFacts facts() {
            return new SeatFacts(
                    seat,
                    faction,
                    won,
                    sharedWin,
                    score,
                    cards(cardsOffered),
                    cards(cardsKept),
                    cards(cardsPlayed),
                    cards(reactiveCardsOffered),
                    cards(reactiveCardsPlayed),
                    cards(knownCardRounds),
                    cards(playableCardRounds),
                    cards(unknownCardRounds),
                    specialAttempts,
                    specialSubmissionRejections,
                    specialAccepts,
                    specialResolutionRejections,
                    declarationOffers,
                    declarations,
                    scoreByReason,
                    winPath,
                    winEra,
                    betWins,
                    betMisses,
                    betsPlaced,
                    betsScored,
                    betsWon,
                    winConditions,
                    reasonOccurrences,
                    betsVoided,
                    suppressedReasons);
        }

        private static Map<String, Integer> text(Map<CardKey, Integer> counts) {
            return counts.entrySet().stream()
                    .collect(Collectors.toMap(
                            entry -> entry.getKey().type()
                                    + CARD_SEPARATOR
                                    + entry.getKey().grade(),
                            Map.Entry::getValue,
                            Integer::sum,
                            TreeMap::new));
        }

        private static Map<CardKey, Integer> cards(Map<String, Integer> counts) {
            return counts.entrySet().stream()
                    .collect(Collectors.toMap(
                            entry -> key(entry.getKey()), Map.Entry::getValue, Integer::sum, TreeMap::new));
        }

        private static CardKey key(String text) {
            var parts = text.split(CARD_SEPARATOR);
            return new CardKey(CardType.valueOf(parts[0]), CardGrade.valueOf(parts[1]));
        }
    }
}
