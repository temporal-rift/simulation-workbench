package io.github.temporalrift.workbench.analysis.infrastructure.adapter.in.scoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import io.github.temporalrift.workbench.analysis.application.port.in.EvaluateScoringModelUseCase;
import io.github.temporalrift.workbench.analysis.application.port.in.RescoreRunUseCase;
import io.github.temporalrift.workbench.analysis.domain.scoring.InvalidScoringModelException;
import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringResult;
import io.github.temporalrift.workbench.shared.game.Faction;

class RescoreSweepBodyAdviceTest {
    private final RescoreSweepBodyAdvice advice = new RescoreSweepBodyAdvice(new ObjectMapper());

    @Test
    void rejectsDuplicateAtOriginalIndexBeforeDeserialization() {
        var body = "{\"sweep\":[\"reasonPoints.A\",\"reasonPoints.A\"]}";
        assertThatThrownBy(() -> advice.beforeBodyRead(input(body), null, null, null))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        ex -> org.assertj.core.api.Assertions.assertThat(ex.field())
                                .isEqualTo("sweep[1]"));
    }

    @Test
    void rejectsMalformedPathAtOriginalIndex() {
        var body = "{\"sweep\":[\"reasonPoints.A\",\"maxEras\"]}";
        assertThatThrownBy(() -> advice.beforeBodyRead(input(body), null, null, null))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        ex -> org.assertj.core.api.Assertions.assertThat(ex.field())
                                .isEqualTo("sweep[1]"));
    }

    @Test
    void duplicateIsReturnedAsAnIndexedHttpProblem() throws Exception {
        var controller =
                new ScoringModelController(mock(EvaluateScoringModelUseCase.class), mock(RescoreRunUseCase.class));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(advice, new ScoringModelExceptionHandler())
                .build();
        mvc.perform(post("/api/v1/runs/00000000-0000-0000-0000-0000000000aa/rescorings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sweep\":[\"reasonPoints.A\",\"reasonPoints.A\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.field").value("sweep[1]"));
    }

    @Test
    void keepsSubmittedOrderWhenMappingTheHttpRequest() throws Exception {
        var rescore = mock(RescoreRunUseCase.class);
        when(rescore.handle(any())).thenAnswer(invocation -> {
            RescoreRunUseCase.Query query = invocation.getArgument(0);
            assertThat(query.sweep()).containsExactly("reasonPoints.A", "reasonPoints.UNKNOWN");
            throw new InvalidScoringModelException("sweep[1]", "unknown parameter");
        });
        var controller = new ScoringModelController(mock(EvaluateScoringModelUseCase.class), rescore);
        var mapper = projectMapper();
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                .setControllerAdvice(new RescoreSweepBodyAdvice(mapper), new ScoringModelExceptionHandler())
                .build();
        mvc.perform(post("/api/v1/runs/00000000-0000-0000-0000-0000000000aa/rescorings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request(",\"sweep\":[\"reasonPoints.A\",\"reasonPoints.UNKNOWN\"]")))
                .andExpect(status().isBadRequest())
                .andExpect(result -> assertThat(((InvalidScoringModelException) result.getResolvedException()).field())
                        .isEqualTo("sweep[1]"));
    }

    @Test
    void omitsSensitivityFromBaseOnlyHttpResponse() throws Exception {
        var rescore = mock(RescoreRunUseCase.class);
        when(rescore.handle(any())).thenReturn(new RescoringResult(true, List.of(), List.of()));
        var mapper = projectMapper();
        var mvc = MockMvcBuilders.standaloneSetup(
                        new ScoringModelController(mock(EvaluateScoringModelUseCase.class), rescore))
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                .setControllerAdvice(new RescoreSweepBodyAdvice(mapper), new ScoringModelExceptionHandler())
                .build();
        mvc.perform(post("/api/v1/runs/00000000-0000-0000-0000-0000000000aa/rescorings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request("")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.sensitivity").doesNotHaveJsonPath());
    }

    @Test
    void aRepeatedReasonInAnExclusiveGroupIsRefusedAtItsSubmittedIndex() {
        var body = "{\"engine\":{\"exclusiveGroups\":[{\"name\":\"a\",\"reasons\":[\"X\",\"Y\"]},"
                + "{\"name\":\"b\",\"reasons\":[\"Z\",\"W\",\"Z\"]}]}}";

        assertThatThrownBy(() -> advice.beforeBodyRead(input(body), null, null, null))
                .isInstanceOfSatisfying(
                        InvalidScoringModelException.class,
                        ex -> assertThat(ex.field()).isEqualTo("engine.exclusiveGroups[1].reasons[2]"));
    }

    @Test
    void aRequestWithoutTheNewFieldsKeepsTheResponseItHadBefore() {
        var cell = new RescoringResult.Cell(3, Faction.WEAVERS, 1.5, 1.0, 2.0);
        var counts = new RescoringResult.Counts(3, 10, 2, 5.0);

        var json = placementMapper()
                .writeValueAsString(
                        ScoringModelApiMapper.rescoring(new RescoringResult(true, List.of(cell), List.of(counts))));

        assertThat(json)
                .isEqualTo("{\"complete\":true,\"cells\":[{\"playerCount\":3,\"faction\":\"WEAVERS\","
                        + "\"ratio\":1.5,\"lower\":1.0,\"upper\":2.0}],\"playerCounts\":[{\"playerCount\":3,"
                        + "\"judgedCases\":10,\"truncatedCases\":2,\"meanEras\":5.0}]}");
    }

    @Test
    void placementWithBootstrapAlwaysReportsItsIntervalsEvenWhenTheyAreNull() {
        var interval = new RescoringResult.Interval(0.5, 1.5);
        var supported = new RescoringResult.Cell(
                3,
                Faction.WEAVERS,
                1.0,
                0.5,
                1.5,
                true,
                interval,
                new RescoringResult.Control(0.8, 0.4, 1.2, interval),
                new RescoringResult.Difference(0.2, interval));
        var unsupported = new RescoringResult.Cell(
                3,
                Faction.ERASERS,
                1.0,
                1.0,
                1.0,
                true,
                null,
                new RescoringResult.Control(0.8, 0.8, 0.8, null),
                new RescoringResult.Difference(0.2, null));

        var json = placementMapper()
                .readTree(placementMapper()
                        .writeValueAsString(ScoringModelApiMapper.rescoring(
                                new RescoringResult(true, List.of(supported, unsupported), List.of()))));

        assertThat(json.at("/cells/0/interval/method").asString()).isEqualTo("BLOCK_BOOTSTRAP");
        assertThat(json.at("/cells/0/difference/interval/level").decimalValue()).isEqualByComparingTo("0.95");
        assertThat(json.at("/cells/1").has("interval")).isTrue();
        assertThat(json.at("/cells/1/interval").isNull()).isTrue();
        assertThat(json.at("/cells/1/control").has("interval")).isTrue();
        assertThat(json.at("/cells/1/control/interval").isNull()).isTrue();
        assertThat(json.at("/cells/1/difference/interval").isNull()).isTrue();
    }

    private JsonMapper placementMapper() {
        return JsonMapper.builder()
                .changeDefaultPropertyInclusion(value -> value.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }

    @Test
    void explicitNullsOfTheFieldsWithADefaultAreRefusedNamingTheField() {
        var cases = List.of(
                java.util.Map.entry("{\"seeds\":null}", "seeds"),
                java.util.Map.entry("{\"blockBootstrap\":{\"seed\":1,\"resamples\":null}}", "blockBootstrap.resamples"),
                java.util.Map.entry("{\"engine\":{\"standings\":{\"format\":null}}}", "engine.standings.format"),
                java.util.Map.entry("{\"engine\":{\"standings\":{\"awards\":null}}}", "engine.standings.awards"),
                java.util.Map.entry(
                        "{\"engine\":{\"standings\":{\"awards\":[2,null]}}}", "engine.standings.awards[1]"));
        for (var refused : cases) {
            assertThatThrownBy(() -> advice.beforeBodyRead(input(refused.getKey()), null, null, null))
                    .isInstanceOfSatisfying(
                            InvalidScoringModelException.class,
                            ex -> assertThat(ex.field()).isEqualTo(refused.getValue()));
        }
    }

    @Test
    void omittedFieldsWithADefaultAreAccepted() throws Exception {
        var rescore = mock(RescoreRunUseCase.class);
        when(rescore.handle(any())).thenAnswer(invocation -> {
            RescoreRunUseCase.Query query = invocation.getArgument(0);
            assertThat(query.seeds()).isEqualTo(RescoreRunUseCase.SeedSelection.ALL);
            assertThat(query.bootstrap()).isNull();
            return new RescoringResult(true, List.of(), List.of());
        });
        var mapper = projectMapper();
        var mvc = MockMvcBuilders.standaloneSetup(
                        new ScoringModelController(mock(EvaluateScoringModelUseCase.class), rescore))
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                .setControllerAdvice(new RescoreSweepBodyAdvice(mapper), new ScoringModelExceptionHandler())
                .build();
        mvc.perform(post("/api/v1/runs/00000000-0000-0000-0000-0000000000aa/rescorings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request("")))
                .andExpect(status().isOk());
    }

    private String request(String extra) {
        return "{\"engine\":{\"maxEras\":5,\"reasonPoints\":[{\"scoreReason\":\"A\",\"points\":1}]},"
                + "\"variantLabel\":\"v\",\"tableId\":\"t\"" + extra + "}";
    }

    private JsonMapper projectMapper() {
        return JsonMapper.builder()
                .addModule(new SimpleModule().addAbstractTypeMapping(Set.class, LinkedHashSet.class))
                .changeDefaultPropertyInclusion(value -> value.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }

    private HttpInputMessage input(String body) {
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public HttpHeaders getHeaders() {
                return new HttpHeaders();
            }
        };
    }
}
