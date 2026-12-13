package dev.rewardlab.syncsoftware.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void parseObjectReturnsAnObject() throws IOException {
        assertThat(Json.parseObject("{\"a\":1}").get("a").asInt()).isEqualTo(1);
    }

    @Test
    void parseObjectRejectsTextThatIsNotJson() {
        assertThatThrownBy(() -> Json.parseObject("{oops")).isInstanceOf(IOException.class);
    }

    @Test
    void parseObjectRejectsValuesThatAreNotObjects() {
        assertThatThrownBy(() -> Json.parseObject("[1,2]")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Json.parseObject("42")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Json.parseObject("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parseReadsAnyValueAndTreatsNullTextAsEmpty() throws IOException {
        assertThat(Json.parse("[1]").isArray()).isTrue();
        assertThat(Json.parse(null).isMissingNode()).isTrue();
    }

    @Test
    void newObjectIsAnEmptyObject() {
        assertThat(Json.newObject().isEmpty()).isTrue();
    }

    @Test
    void utf8EncodesTheCompactText() throws IOException {
        JsonNode node = Json.parse("{\"a\":\"é\"}");
        assertThat(Json.utf8(node)).isEqualTo("{\"a\":\"é\"}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void integerTestAcceptsLongsOnly() throws IOException {
        assertThat(Json.isLongInteger(Json.parse("5"))).isTrue();
        assertThat(Json.isLongInteger(Json.parse("9223372036854775807"))).isTrue();
        assertThat(Json.isLongInteger(Json.parse("9223372036854775808"))).isFalse();
        assertThat(Json.isLongInteger(Json.parse("5.5"))).isFalse();
        assertThat(Json.isLongInteger(Json.parse("\"5\""))).isFalse();
    }

    @Test
    void equalTreatsNumbersOfOtherTypesAsEqualWhenTheirValuesAre() throws IOException {
        assertThat(Json.equal(Json.parse("1"), Json.parse("1.0"))).isTrue();
        assertThat(Json.equal(Json.parse("1"), Json.parse("2"))).isFalse();
        assertThat(Json.equal(Json.parse("1"), Json.parse("\"1\""))).isFalse();
    }

    @Test
    void equalIgnoresTheOrderOfFields() throws IOException {
        assertThat(Json.equal(Json.parse("{\"a\":1,\"b\":[1,{\"c\":2}]}"),
                Json.parse("{\"b\":[1.0,{\"c\":2.0}],\"a\":1}"))).isTrue();
    }

    @Test
    void equalFindsDifferentFieldsAndSizes() throws IOException {
        assertThat(Json.equal(Json.parse("{\"a\":1}"), Json.parse("{\"a\":1,\"b\":1}"))).isFalse();
        assertThat(Json.equal(Json.parse("{\"a\":1}"), Json.parse("{\"b\":1}"))).isFalse();
        assertThat(Json.equal(Json.parse("{\"a\":1}"), Json.parse("{\"a\":2}"))).isFalse();
    }

    @Test
    void equalComparesArraysByItemAndLength() throws IOException {
        assertThat(Json.equal(Json.parse("[1,2]"), Json.parse("[1.0,2]"))).isTrue();
        assertThat(Json.equal(Json.parse("[1,2]"), Json.parse("[1]"))).isFalse();
        assertThat(Json.equal(Json.parse("[1,2]"), Json.parse("[1,3]"))).isFalse();
    }

    @Test
    void equalComparesOtherValuesDirectly() throws IOException {
        assertThat(Json.equal(Json.parse("\"x\""), Json.parse("\"x\""))).isTrue();
        assertThat(Json.equal(Json.parse("{}"), Json.parse("[]"))).isFalse();
    }
}
