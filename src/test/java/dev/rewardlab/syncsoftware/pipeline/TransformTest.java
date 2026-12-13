package dev.rewardlab.syncsoftware.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.json.PathExpr;
import dev.rewardlab.syncsoftware.spec.MapField;
import dev.rewardlab.syncsoftware.spec.RetryPolicy;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TransformTest {

    private static final SourceSpec FROM = new SourceSpec(SystemKind.KAFKA, "in", null, 0);

    private static RouteSpec route(Map<PathExpr, JsonNode> where, PathExpr key, List<MapField> map, PathExpr sum) {
        SinkSpec to = new SinkSpec(SystemKind.POSTGRES, "t", sum != null, sum);
        return new RouteSpec("r", FROM, to, null, where, key, map, RetryPolicy.DEFAULT);
    }

    private static Incoming item(String payload) {
        return new Incoming("a1", "k1", payload, "p0", 7, true);
    }

    private static ObjectNode object(String text) throws IOException {
        return Json.parseObject(text);
    }

    @Test
    void passesTheBodyUnchangedWhenNothingIsConfigured() throws IOException {
        Transform transform = new Transform(route(Map.of(), null, null, null));

        var step = transform.apply(item("{\"a\":1}"));

        assertThat(step.isFiltered()).isFalse();
        assertThat(step.isFailed()).isFalse();
        assertThat(step.event()).isEqualTo(new Event("a1", "k1", object("{\"a\":1}"), "p0", 7, 0));
    }

    @Test
    void filtersAnItemWhoseFieldDiffersFromTheCondition() {
        Map<PathExpr, JsonNode> where = Map.of(PathExpr.parse("$.type"), TextNode.valueOf("order"));
        var step = new Transform(route(where, null, null, null)).apply(item("{\"type\":\"other\"}"));

        assertThat(step.isFiltered()).isTrue();
        assertThat(step.event()).isNull();
    }

    @Test
    void filtersAnItemWhoseConditionFieldIsMissing() {
        Map<PathExpr, JsonNode> where = Map.of(PathExpr.parse("$.type"), TextNode.valueOf("order"));
        assertThat(new Transform(route(where, null, null, null)).apply(item("{}")).isFiltered()).isTrue();
    }

    @Test
    void comparesConditionsByJsonEquality() {
        Map<PathExpr, JsonNode> where = Map.of(PathExpr.parse("$.n"), IntNode.valueOf(1));
        var step = new Transform(route(where, null, null, null)).apply(item("{\"n\":1.0}"));

        assertThat(step.isFiltered()).isFalse();
        assertThat(step.event()).isNotNull();
    }

    @Test
    void failsAPayloadThatIsNotAJsonObject() {
        Transform transform = new Transform(route(Map.of(), null, null, null));

        for (String payload : new String[] {"not json", "[1,2]", "42", "", "null"}) {
            var step = transform.apply(item(payload));
            assertThat(step.error()).as(payload).isEqualTo("parse");
            assertThat(step.key()).isEqualTo("k1");
        }
    }

    @Test
    void failsAnUnusableItemAsParse() {
        var step = new Transform(route(Map.of(), null, null, null))
                .apply(new Incoming("a1", "k1", "{}", "p0", 7, false));

        assertThat(step.error()).isEqualTo("parse");
    }

    @Test
    void takesTheNewKeyFromAStringOrAnIntegerField() throws IOException {
        PathExpr key = PathExpr.parse("$.customer");
        var text = new Transform(route(Map.of(), key, null, null)).apply(item("{\"customer\":\"c9\"}"));
        var number = new Transform(route(Map.of(), key, null, null)).apply(item("{\"customer\":42}"));

        assertThat(text.event().key()).isEqualTo("c9");
        assertThat(number.event().key()).isEqualTo("42");
        assertThat(text.event().body()).isEqualTo(object("{\"customer\":\"c9\"}"));
    }

    @Test
    void failsAKeyThatIsMissingOrHasAnotherType() {
        PathExpr key = PathExpr.parse("$.customer");
        Transform transform = new Transform(route(Map.of(), key, null, null));

        for (String payload : new String[] {"{}", "{\"customer\":true}", "{\"customer\":1.5}", "{\"customer\":null}"}) {
            var step = transform.apply(item(payload));
            assertThat(step.error()).as(payload).isEqualTo("key");
            assertThat(step.key()).isEqualTo("k1");
        }
    }

    @Test
    void projectsOnlyTheMappedFieldsAndSkipsMissingPaths() throws IOException {
        List<MapField> map = List.of(
                new MapField("id", PathExpr.parse("$.id"), null),
                new MapField("fixed", null, TextNode.valueOf("x")),
                new MapField("gone", PathExpr.parse("$.missing"), null));
        var step = new Transform(route(Map.of(), null, map, null)).apply(item("{\"id\":\"o1\",\"extra\":true}"));

        assertThat(step.event().body()).isEqualTo(object("{\"id\":\"o1\",\"fixed\":\"x\"}"));
    }

    @Test
    void theConditionReadsTheOldBodyEvenWhenTheMapDropsTheField() throws IOException {
        Map<PathExpr, JsonNode> where = Map.of(PathExpr.parse("$.type"), TextNode.valueOf("order"));
        List<MapField> map = List.of(new MapField("id", PathExpr.parse("$.id"), null));
        var step = new Transform(route(where, null, map, null)).apply(item("{\"id\":\"o1\",\"type\":\"order\"}"));

        assertThat(step.event().body()).isEqualTo(object("{\"id\":\"o1\"}"));
    }

    @Test
    void readsTheDeltaFromTheSumPathOfTheNewBody() {
        var step = new Transform(route(Map.of(), null, null, PathExpr.parse("$.amount")))
                .apply(item("{\"amount\":5}"));

        assertThat(step.event().delta()).isEqualTo(5);
    }

    @Test
    void failsASumThatIsMissingNotAnIntegerOrTooLarge() {
        Transform transform = new Transform(route(Map.of(), null, null, PathExpr.parse("$.amount")));

        for (String payload : new String[] {
                "{}", "{\"amount\":1.5}", "{\"amount\":\"5\"}", "{\"amount\":9223372036854775808}"}) {
            var step = transform.apply(item(payload));
            assertThat(step.error()).as(payload).isEqualTo("value");
            assertThat(step.key()).isEqualTo("k1");
        }
    }

    @Test
    void theSumReadsTheProjectedBodyNotTheOriginal() {
        List<MapField> map = List.of(new MapField("id", PathExpr.parse("$.id"), null));
        var step = new Transform(route(Map.of(), null, map, PathExpr.parse("$.amount")))
                .apply(item("{\"id\":\"o1\",\"amount\":5}"));

        assertThat(step.error()).isEqualTo("value");
    }
}
